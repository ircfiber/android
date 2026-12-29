package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.push.PushPayload
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.produceIn
import kotlinx.serialization.json.*
import kotlin.random.Random

internal val LocalAgentHome = staticCompositionLocalOf<AgentHomeState?> { null }

/** Memory only. The owner is the actual signed-in session, not just its account id. */
internal class AgentHomeState(val client: AgentWorkspaceClient, val origin: String) {
    var hub by mutableStateOf<AgentHub?>(null)
    var foreground by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var changing by mutableStateOf(false)
    var refresh by mutableIntStateOf(0)
    var selected by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var newTask by mutableStateOf("")
    private var generation = 0
    private val drafts = mutableMapOf<String, AgentDraft>()
    fun draft(id: String) = drafts.getOrPut(id) { AgentDraft() }
    fun clear() {
        generation++
        drafts.clear(); selected = null; query = ""; newTask = ""; hub = null
    }
    suspend fun update(enable: Boolean? = null) {
        if (changing) return
        val ticket = ++generation
        changing = enable != null
        try {
            val request = enable?.let { value -> buildJsonObject {
                put("enabled", value); put("revision", requireNotNull(hub).revision)
            } }
            val result = attempt { AgentHub(client.workspace("hub", request, patch = request != null)) }
            if (ticket != generation) return
            val error = result.exceptionOrNull()
            if (error != null) {
                if (error.accessLost) clear()
                if (enable != null) { problem = error.agentMessage; refresh++ }
                return
            }
            val next = result.getOrThrow()
            if (!next.enabled) clear()
            hub = next
            if (enable != null) { problem = null; refresh++ }
        } finally {
            if (enable != null) changing = false
        }
    }
}

internal data class AgentAnchor(val seq: Long, val path: String)
internal class AgentDraft {
    var text by mutableStateOf("")
    var change by mutableStateOf("")
    var anchor by mutableStateOf<AgentAnchor?>(null)
    var filter by mutableStateOf<AgentFilter?>(null)
    var visibleSeq by mutableLongStateOf(0)
    var offset = 0
}

/** Only [watch] owns a subscription. A write always fences a concurrent read, then requests a new snapshot. */
internal class AgentSession(
    val client: AgentWorkspaceClient, val id: String, val draft: AgentDraft, private val push: PushPayload? = null,
) {
    var tail by mutableStateOf<AgentTail?>(null)
        private set
    val events = mutableStateListOf<AgentEvent>()
    var online by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var denied by mutableStateOf(false)
        private set
    var legacy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var reload by mutableIntStateOf(0)
    var readSeq by mutableLongStateOf(0)
    var paging by mutableStateOf(false)
    var confirmed by mutableStateOf<AgentTail?>(null)
        private set
    val writable get() = online && !busy && tail?.control == true
    private var generation = 0
    private var epoch = 0

    fun error(cause: Throwable) {
        message = cause.agentMessage
        if (cause.accessLost) {
            generation++; epoch++
            denied = true; online = false; confirmed = null; tail = null; events.clear()
            draft.text = ""; draft.anchor = null; draft.change = ""; draft.filter = null; draft.visibleSeq = 0
        }
    }

    private suspend fun receive(next: AgentTail, token: Int) {
        val prior = tail
        if (prior != null) {
            require(prior.runId == next.runId && prior.network == next.network && prior.channel == next.channel && next.seq >= prior.seq)
        }
        val extra = prior?.let { client.catchUp(it.seq, next) }
        if (token != generation) return
        if (extra == null) {
            if (draft.visibleSeq in 1 until next.first && draft.filter == null) {
                // A large disconnect or tab switch: seek directly to the old reading position.
                draft.filter = AgentFilter("events", start = draft.visibleSeq)
            }
            epoch++; events.clear(); events.addAll(next.events)
        } else {
            events.addAll(extra)
            // Retain an old reading anchor; at the live edge, older rows can be paged back in.
            if (draft.visibleSeq == 0L && events.size > 240) events.subList(0, events.size - 120).clear()
        }
        if (confirmed?.sameReview(next) != true) confirmed = null
        tail = next
        readSeq = maxOf(readSeq, next.read)
    }

    /** Coalesce fast producers. The tail supplies all projections; holes use a bounded, frozen history cursor. */
    suspend fun watch() {
        var delayMs = 600L
        val token = ++generation
        try {
            while (token == generation && currentCoroutineContext().isActive && !denied) {
                try {
                    val snapshot = client.tail(id, push)
                    if (token != generation) return
                    if (!snapshot.ocean) { legacy = true; return }
                    receive(snapshot, token)
                    coroutineScope {
                        val frames = client.live(id, snapshot.seq).produceIn(this)
                        while (token == generation) {
                            val frame = withTimeoutOrNull(15000) { frames.receive() } ?: throw java.io.IOException()
                            if (token != generation) break
                            if (tail?.needsRefresh(frame) == true) {
                                online = false
                                receive(client.tail(id, push), token)
                            }
                            if (token == generation) { online = true; delayMs = 600L }
                        }
                        frames.cancel()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (token != generation) return
                    online = false
                    if (e.accessLost) { error(e); return }
                    if (e is SiteApiError.Server && e.code == 400 && tail == null) { legacy = true; return }
                    if (e is SiteApiError.Malformed || e is IllegalArgumentException) {
                        error(AgentBotFailure(AgentBotFailure.UNAVAILABLE)); return
                    }
                    delay(Random.nextLong(delayMs / 2, delayMs + 1))
                    delayMs = minOf(15000, delayMs * 2)
                }
            }
        } finally { if (token == generation) online = false }
    }

    suspend fun earlier() {
        if (paging || !online) return
        val before = events.firstOrNull()?.seq ?: return
        if (before <= 1) return
        val high = tail?.seq ?: return
        val token = epoch
        paging = true
        try {
            attempt {
                val older = client.history(id, high, before = before).events
                require(older.isNotEmpty() && older.indices.all { older[it].seq == before - older.size + it })
                if (epoch == token) events.addAll(0, older)
            }.exceptionOrNull()?.let(::error)
        } finally { paging = false }
    }

    suspend fun markRead(rendered: Long) {
        if (!online || rendered <= readSeq || rendered > (tail?.seq ?: return)) return
        attempt {
            val result = client.workspace("runs/$id/read", buildJsonObject { put("seq", rendered) })
            readSeq = maxOf(readSeq, minOf(rendered, result.counter("seq")))
        }.exceptionOrNull()?.takeIf { it.accessLost }?.let(::error)
    }

    private suspend fun mutate(snapshot: AgentTail, block: suspend () -> Unit) {
        if (!writable || tail !== snapshot) { message = AgentBotFailure.CHANGED; return }
        generation++; busy = true; online = false; message = null
        try {
            attempt { block() }.exceptionOrNull()?.let(::error)
        } finally { busy = false; reload++ }
    }

    suspend fun control(snapshot: AgentTail, action: String, instruction: String? = null) = mutate(snapshot) {
        require(action in setOf("pause", "resume", "stop", "unqueue"))
        val result = client.workspace("runs/$id/$action", buildJsonObject {
            put("revision", snapshot.revision); instruction?.let { put("instructionId", it) }
        })
        require(result.runId() == id && result.counter("seq") >= snapshot.seq)
    }

    suspend fun send(snapshot: AgentTail, mode: String, text: String, anchor: AgentAnchor?) = mutate(snapshot) {
        require(when (mode) { "queue" -> snapshot.queue; "steer" -> snapshot.steer; "followup" -> snapshot.follow; else -> false })
        val result = client.workspace("runs/$id/turns", buildJsonObject {
            put("revision", snapshot.revision); put("mode", mode); put("text", text)
            anchor?.let { put("diffSeq", it.seq); put("path", it.path) }
        })
        require(result.runId() == id && result.counter("seq") > snapshot.seq)
        if (draft.text == text && draft.anchor == anchor) { draft.text = ""; draft.anchor = null }
    }

    suspend fun reauth(snapshot: AgentTail, password: String) = mutate(snapshot) {
        confirmed = null
        client.reauthenticate(password)
        val current = client.tail(id, push)
        if (!snapshot.sameReview(current)) throw AgentBotFailure(AgentBotFailure.CHANGED)
        confirmed = current
        message = "Confirmed. Review the exact request again before deciding."
    }

    suspend fun decide(snapshot: AgentTail, choice: String, changes: String) {
        val shown = tail
        if (shown == null || !snapshot.sameReview(shown)) { message = AgentBotFailure.CHANGED; return }
        mutate(shown) {
            val question = requireNotNull(snapshot.question)
            require(choice == "yes" || choice == "no" || (choice == "change" && changes.isNotBlank()))
            val fresh = question.kind == "command" || confirmed?.sameReview(snapshot) == true
            confirmed = null
            if (!fresh) throw AgentBotFailure(AgentBotFailure.REAUTH)
            val current = client.tail(id, push)
            if (!snapshot.sameReview(current) || (choice == "yes" && !current.exact)) throw AgentBotFailure(AgentBotFailure.CHANGED)
            client.workspace("runs/$id/answer", buildJsonObject {
                put("questionId", question.id); put("revision", question.revision); put("choice", choice)
                if (choice == "change") put("text", changes)
            })
            if (draft.change == changes) draft.change = ""
            message = "Decision sent. Check the session for the confirmed outcome."
        }
    }
}
