package com.kevinpostal.fiberirc.data.api

import com.kevinpostal.fiberirc.data.push.PushPayload
import com.kevinpostal.fiberirc.data.push.agentRunId
import com.kevinpostal.fiberirc.data.push.agentStates

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8
import java.util.Base64

internal interface AgentWorkspaceClient {
    suspend fun workspace(path: String, body: JsonObject? = null, patch: Boolean = false, push: PushPayload? = null): JsonObject
    suspend fun reauthenticate(password: String)
    fun live(id: String, after: Long): Flow<JsonObject>
}

internal fun JsonObject.agentString(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.num(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
internal fun JsonObject.yes(key: String) = get(key) == JsonPrimitive(true)
internal fun JsonObject.record(key: String) = get(key) as? JsonObject
internal fun JsonObject.agentRows(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject }.orEmpty()
internal fun JsonObject.required(key: String) = agentString(key)?.takeIf { it.isNotBlank() } ?: throw SiteApiError.Malformed
internal fun JsonObject.counter(key: String) = num(key)?.takeIf { it >= 0 } ?: throw SiteApiError.Malformed
internal fun JsonObject.runId() = required("runId").takeIf(agentRunId::matches) ?: throw SiteApiError.Malformed
internal val Throwable.accessLost get() = this is AgentBotFailure && (reason == AgentBotFailure.UNAVAILABLE || reason == AgentBotFailure.ACCOUNT)
internal val Throwable.agentMessage get() = (this as? AgentBotFailure)?.reason ?: "Couldn’t confirm the result. Check the session before trying again."

internal data class AgentTarget(val network: String, val channel: String, val epoch: String, val device: String, val connected: Boolean, val model: String?) {
    fun start(text: String) = buildJsonObject {
        put("networkId", network); put("channel", channel); put("expectedEpoch", epoch); put("text", text)
    }
}

internal class AgentHub(o: JsonObject) {
    val enabled = o.yes("enabled")
    val available = o.yes("available")
    val revision = o.counter("revision")
    val attention = if (enabled) o.counter("attentionCount") else 0
    val targets = if (!enabled || !available) emptyList() else o.agentRows("targets").filter { it.agentString("profile") == "ocean-codex" }.map {
        AgentTarget(it.required("networkId"), it.required("channel"), it.required("epoch"), it.required("device"), it.yes("connected"), it.agentString("model"))
    }
}

internal class AgentEvent(o: JsonObject, id: String) {
    val seq = o.counter("seq")
    val turn = o.num("turn") ?: 1L
    val kind = o.required("kind")
    val at = o.counter("at")
    val data = o.record("data") ?: throw SiteApiError.Malformed
    val call = data.agentString("callId")
    init { require(o.runId() == id && seq > 0 && turn > 0) }
}

internal data class AgentFilter(
    val view: String, val query: String = "", val worker: String? = null, val call: String? = null,
    val turn: Long? = null, val status: String? = null, val start: Long? = null,
)

internal class AgentPage(o: JsonObject, id: String, through: Long) {
    val events = o.agentRows("events").map { AgentEvent(it, id) }
    val before = o.num("before")
    val after = o.num("after")
    init {
        require(o.num("through") == through && events.all { it.seq <= through })
        for (i in 1 until events.size) require(events[i].seq > events[i - 1].seq)
    }
}

internal suspend fun AgentWorkspaceClient.history(
    id: String, through: Long, filter: AgentFilter = AgentFilter("events"), before: Long? = null, after: Long? = null,
): AgentPage {
    val request = buildJsonObject {
        put("view", filter.view); put("through", through); put("limit", if (filter.view == "events") 40 else 24)
        before?.let { put("before", it) }; after?.let { put("after", it) }
        if (filter.query.isNotBlank()) put("query", filter.query.trim())
        filter.turn?.let { put("turn", it) }; filter.worker?.let { put("workerId", it) }
        filter.call?.let { put("callId", it) }; filter.status?.let { put("status", it) }
    }
    return AgentPage(workspace("runs/$id/history", request), id, through).also { page ->
        page.before?.let { require(it in 1 until (before ?: through + 1)) }
        page.after?.let { require(it in ((after ?: 0) + 1)..through) }
    }
}

internal class AgentTail(val raw: JsonObject, id: String, push: PushPayload? = null) {
    val network = raw.required("networkId")
    val channel = raw.required("channel")
    val runId = raw.runId()
    val seq = raw.counter("seq")
    val first = raw.counter("firstSeq")
    val read = raw.counter("readSeq")
    val turn = raw.counter("turn")
    val revision = raw.counter("revision")
    val events = raw.agentRows("events").map { AgentEvent(it, id) }
    val state = raw.required("state")
    val question = raw.record("question")?.let(AgentQuestion::parse)
    val ocean = raw.agentString("profile") == "ocean-codex"
    val control = ocean && raw.yes("canControl") && raw.yes("owner")
    val steer = state in setOf("queued", "starting", "running", "paused") && !raw.yes("steerPending") && question == null
    val settled = state in setOf("failed", "stopped", "done", "held")
    val follow = settled && question == null && (state != "done" || raw.num("pendingCount") == 0L)
    val queue = !settled && state != "stopping" && raw.counter("pendingCount") < 32
    val reviewable = control && state == "waiting" && question != null && question.revision == revision &&
        question.private && question.canAnswer && question.state == "pending" && !question.pending &&
        question.kind in setOf("apply", "command", "publish") && question.summary.isNotBlank()
    val exact by lazy { reviewable && question!!.complete(turn) }
    init {
        require(runId == id && state in agentStates && turn > 0 && revision > 0 && read <= seq)
        require(first == seq - events.size + 1 && events.indices.all { events[it].seq == first + it })
        if (push != null && (push.agent?.runId != runId || push.networkId != network || push.buffer != channel)) {
            throw AgentBotFailure(AgentBotFailure.UNAVAILABLE)
        }
    }

    fun sameReview(other: AgentTail) = reviewable && other.reviewable && runId == other.runId && network == other.network &&
        channel == other.channel && revision == other.revision && turn == other.turn && question == other.question &&
        raw.agentString("device") == other.raw.agentString("device") && raw["encrypted"] == other.raw["encrypted"]

    fun needsRefresh(frame: JsonObject): Boolean {
        if (frame.agentString("runId")?.let { it != runId } == true) throw SiteApiError.Malformed
        val high = frame.counter("seq")
        if (high != seq) return high > seq
        return listOf("question", "state", "revision", "turn", "connected", "reason", "canControl",
            "pendingCount", "steerPending", "channelClosed", "resetAt", "uncertainCommand").any { it in frame && frame[it] != raw[it] }
    }
}

private val gitId = Regex("[a-f0-9]{40}(?:[a-f0-9]{24})?")
private fun String.digest() = encodeUtf8().sha256().hex()

/** Hash the exact untruncated diff and ordered test records, not their presentation strings. */
internal fun AgentQuestion.complete(currentTurn: Long): Boolean {
    if (inputs.agentString("kind") != kind || (turn != null && currentTurn != turn)) return false
    fun field(key: String) = !inputs.agentString(key).isNullOrBlank()
    if (kind == "command") return field("command") && field("cwd") && Regex("[A-Za-z0-9_-]{1,128}").matches(inputs.agentString("toolId").orEmpty())
    if (kind !in setOf("apply", "publish") || turn == null || !gitId.matches(inputs.agentString("base").orEmpty()) ||
        !gitId.matches(inputs.agentString("tree").orEmpty())) return false
    val proof = evidence ?: return false
    val patch = proof.agentString("patch") ?: return false
    val tests = proof["tests"] as? JsonArray ?: return false
    if (patch.isBlank() || patch.encodeToByteArray().size > 65536 || patch.digest() != inputs.agentString("patch") ||
        tests.toString().digest() != inputs.agentString("tests")) return false
    for (entry in tests) {
        val test = entry as? JsonObject ?: return false
        if (test.agentString("command").isNullOrBlank() || test.agentString("cwd").isNullOrBlank() || test.num("code") == null ||
            (test.num("passed") ?: -1) < 0 || (test.num("failed") ?: -1) < 0) return false
    }
    if (kind == "apply") return true
    val repo = proof.record("repo") ?: return false
    return inputs.yes("draftPR") && field("repoId") && repo.agentString("id") == inputs.agentString("repoId") &&
        repo.agentString("base") == inputs.agentString("base") && !repo.agentString("fullName").isNullOrBlank() && !repo.agentString("branch").isNullOrBlank() &&
        field("branch") && field("title") && inputs.agentString("body") != null
}

internal suspend fun AgentWorkspaceClient.tail(id: String, push: PushPayload? = null): AgentTail {
    require(agentRunId.matches(id))
    return AgentTail(workspace("runs/$id?view=tail", push = push), id, push)
}

/** Return only contiguous new rows. Never walk a long disconnect from sequence zero. */
internal suspend fun AgentWorkspaceClient.catchUp(previous: Long, next: AgentTail): List<AgentEvent>? {
    if (next.seq < previous || next.first - previous > 121) return null
    if (next.first <= previous + 1) return next.events.dropWhile { it.seq <= previous }
    val gap = mutableListOf<AgentEvent>()
    var cursor = previous
    val high = next.first - 1
    while (cursor < high) {
        val page = history(next.runId, high, after = cursor)
        if (page.events.isEmpty()) return null
        for (row in page.events) {
            if (row.seq != ++cursor) return null
            gap.add(row)
        }
    }
    return gap + next.events
}

internal data class AgentArtifact(val mime: String, val bytes: ByteArray)
internal suspend fun AgentWorkspaceClient.artifact(id: String, name: String): AgentArtifact {
    require(agentRunId.matches(id) && Regex("[A-Za-z0-9_-]{1,128}").matches(name))
    var result: AgentArtifact? = null
    var offset = 0
    while (true) {
        val part = workspace("runs/$id/artifacts/$name?offset=$offset")
        val size = part.counter("size")
        val mime = part.required("mime")
        require(size in 1..8L * 1024 * 1024 && (mime == "text/plain" || mime == "image/png"))
        val file = result ?: AgentArtifact(mime, ByteArray(size.toInt())).also { result = it }
        require(file.mime == mime && file.bytes.size.toLong() == size)
        val chunk = Base64.getDecoder().decode(part.required("data"))
        require(chunk.isNotEmpty() && chunk.size <= file.bytes.size - offset)
        chunk.copyInto(file.bytes, offset)
        offset += chunk.size
        if (part["next"] == JsonNull) {
            require(offset == file.bytes.size)
            return file
        }
        require(part.num("next") == offset.toLong() && offset < file.bytes.size)
    }
}
