package com.kevinpostal.fiberirc.data.api

import com.kevinpostal.fiberirc.data.push.AgentBotPush
import com.kevinpostal.fiberirc.data.push.PushPayload
import com.kevinpostal.fiberirc.data.push.agentRunId
import com.kevinpostal.fiberirc.data.push.agentStates
import com.kevinpostal.fiberirc.data.push.agentUuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import okio.BufferedSink
import java.util.UUID

internal class AgentBotFailure(val reason: String) : Exception(reason) {
    companion object {
        const val ACCOUNT = "Sign in with the account and site that received this update."
        const val CHANGED = "This request changed or was already answered. Review the latest run."
        const val REAUTH = "Confirm your site password, then review the request again."
        const val WRONG_PASSWORD = "Incorrect password. No answer sent."
        const val UNAVAILABLE = "This run isn't available to this account."
        const val ENCRYPTED = "Could not confirm the encrypted reply. Check the conversation before replying to the original question there."
    }
}

private fun malformed(): Nothing = throw SiteApiError.Malformed
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: malformed()
private fun JsonObject.requiredFlag(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: malformed()
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: malformed()

internal data class AgentQuestion(
    val id: String, val revision: Long, val kind: String, val summary: String, val inputs: JsonObject,
    val canAnswer: Boolean, val private: Boolean, val pending: Boolean, val state: String?,
    val evidence: JsonObject? = null, val turn: Long? = null,
) {
    val amount: Long? get() = if (kind == "budget") inputs.number("amount").takeIf { it > 0 } else null

    companion object {
        fun parse(q: JsonObject) = AgentQuestion(
            q.text("questionId").takeIf(agentUuid::matches) ?: malformed(),
            q.number("revision").takeIf { it > 0 } ?: malformed(), q.text("kind"), q.text("summary"),
            q["inputs"] as? JsonObject ?: malformed(), q.requiredFlag("canAnswer"), q.requiredFlag("private"),
            "pending" in q && q.requiredFlag("pending"), if ("state" in q) q.text("state") else null,
            q["evidence"] as? JsonObject, if ("turn" in q) q.number("turn") else null,
        )
    }
}

internal data class AgentRun(
    val id: String, val network: String, val channel: String, val state: String, val task: String,
    val encrypted: Boolean, val question: AgentQuestion?, val events: JsonArray, val cost: Long,
    val profile: String? = null,
) {
    fun matches(p: PushPayload) = id == p.agent?.runId && network == p.networkId && channel == p.buffer

    val answerable: Boolean get() {
        val q = question ?: return false
        if (state != "waiting" || !q.canAnswer || q.pending || q.summary.isBlank()) return false
        // Ocean approvals must go through the exact evidence review, never notification actions.
        if (profile != null || q.inputs["draftPR"] != null || q.evidence != null) return false
        if (q.state != "pending" && !(q.state == null && q.kind == "post" && q.private)) return false
        return when (q.kind) {
            "budget" -> q.amount != null
            "publish", "command", "draft", "post", "handoff", "schedule" -> true
            else -> false
        }
    }

    fun allowsNotification(p: PushPayload): Boolean {
        val q = question ?: return false
        return answerable && matches(p) && AgentBotPush.canPublish(p) && !encrypted && !q.private &&
            q.kind == "publish" && q.id == p.agent?.questionId && q.revision == p.agent.revision
    }

    companion object {
        fun parse(o: JsonObject): AgentRun {
            val q = if ("question" in o) AgentQuestion.parse(o["question"] as? JsonObject ?: malformed()) else null
            if (q?.kind == "budget" && q.amount == null) malformed()
            return AgentRun(o.text("runId").takeIf(agentRunId::matches) ?: malformed(),
                o.text("networkId").takeIf(agentUuid::matches) ?: malformed(), o.text("channel").ifBlank { malformed() },
                o.text("state").takeIf { it in agentStates } ?: malformed(), o.text("task"), o.requiredFlag("encrypted"), q,
                o["events"] as? JsonArray ?: malformed(), o.number("cost"), if ("profile" in o) o.text("profile") else null)
        }
    }
}

/** One explicit decision. Refreshing the review never resubmits it. */
internal class AgentDecision(
    val choice: String, val reviewed: AgentRun? = null, val confirmedAmount: Long? = null,
) {
    fun permits(run: AgentRun, push: PushPayload?): Boolean {
        if (choice != "yes" && choice != "no") return false
        if (reviewed == null) return push != null && run.allowsNotification(push)
        if (!run.answerable || !reviewed.answerable || run.id != reviewed.id || run.question != reviewed.question ||
            run.network != reviewed.network || run.channel != reviewed.channel || run.encrypted != reviewed.encrypted) return false
        return choice != "yes" || run.question?.amount == confirmedAmount
    }
}

/** Pin the credentials that answered /me. Never follow redirects, adopt another login, or replay an answer. */
internal class AgentBotApi(
    private val client: OkHttpClient,
    private val base: HttpUrl,
    private val userId: String,
    private val origin: String,
    private val isCurrentNotification: (PushPayload) -> Boolean,
    private val isCurrent: () -> Boolean,
) : AgentWorkspaceClient {
    private val transport = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).cache(null)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    private fun checkAccount(push: PushPayload?) {
        if (!isCurrent() || !agentUuid.matches(userId) || !base.isHttps || origin != originOf(base) ||
            (push != null && (push.userId != userId || push.apiOrigin != origin))) throw AgentBotFailure(AgentBotFailure.ACCOUNT)
    }

    private fun cookies(url: HttpUrl) = client.cookieJar.loadForRequest(url).joinToString("; ") { "${it.name}=${it.value}" }

    private suspend fun call(
        url: HttpUrl, cookie: String, body: JsonObject? = null, quickAction: PushPayload? = null,
        patch: Boolean = false,
    ): JsonObject = withContext(Dispatchers.IO) {
        if (!isCurrent() || cookie.isBlank() || cookies(url) != cookie) throw AgentBotFailure(AgentBotFailure.ACCOUNT)
        val builder = Request.Builder().url(url).header("Cookie", cookie).header("Cache-Control", "no-store")
        if (body != null) {
            val bytes = body.toString().encodeToByteArray()
            if (bytes.size > 128 * 1024) throw AgentBotFailure("Message too long. Shorten it and try again.")
            builder.header("Origin", origin).header("Idempotency-Key", UUID.randomUUID().toString())
                .method(if (patch) "PATCH" else "POST", object : RequestBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun isOneShot() = true // includes 503 Retry-After: 0 and HTTP/2 stream recovery
                    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
                })
        }
        // A lock, replacement or terminal push can arrive while /me and the run snapshot are in flight.
        if (quickAction != null && !isCurrentNotification(quickAction)) throw AgentBotFailure(AgentBotFailure.CHANGED)
        transport.newCall(builder.build()).await().use { response ->
            if (!isCurrent() || cookies(url) != cookie) throw AgentBotFailure(AgentBotFailure.ACCOUNT)
            if (!response.isSuccessful) {
                val error = runCatching {
                    SiteJson.parseToJsonElement(response.peekBody(4096).string()) as? JsonObject
                }.getOrNull()
                when (((error?.get("code") ?: error?.get("error")) as? JsonPrimitive)?.content) {
                    "reauth_required" -> throw AgentBotFailure(AgentBotFailure.REAUTH)
                    "current_password_incorrect" -> throw AgentBotFailure(AgentBotFailure.WRONG_PASSWORD)
                    "queue_full" -> throw AgentBotFailure("The queue is full. Cancel a queued message first.")
                    "busy" -> throw AgentBotFailure("Still working on an earlier request. Wait or use Queue.")
                    "outcome_unknown" -> throw AgentBotFailure("The result is uncertain. Check the computer before continuing.")
                }
            }
            when (response.code) {
                401 -> throw AgentBotFailure(AgentBotFailure.ACCOUNT)
                403, 404 -> throw AgentBotFailure(AgentBotFailure.UNAVAILABLE)
                409, 410 -> throw AgentBotFailure(AgentBotFailure.CHANGED)
                !in 200..299 -> throw SiteApiError.Server(response.code)
            }
            val raw = response.body?.string() ?: malformed()
            if (!isCurrent() || cookies(url) != cookie) throw AgentBotFailure(AgentBotFailure.ACCOUNT)
            SiteJson.parseToJsonElement(raw) as? JsonObject ?: malformed()
        }
    }

    private suspend fun authorize(push: PushPayload?): String {
        checkAccount(push)
        val me = base.newBuilder().addPathSegments("api/me").build()
        val cookie = cookies(me)
        if (call(me, cookie).text("id") != userId) throw AgentBotFailure(AgentBotFailure.ACCOUNT)
        return cookie
    }

    override suspend fun workspace(
        path: String, body: JsonObject?, patch: Boolean, push: PushPayload?,
    ): JsonObject {
        val cookie = authorize(push)
        val url = base.newBuilder().addPathSegments("api/agentbot").addPathSegments(path.substringBefore('?'))
        if ('?' in path) url.query(path.substringAfter('?'))
        return call(url.build(), cookie, body, patch = patch)
    }

    override suspend fun reauthenticate(password: String) {
        val cookie = authorize(null)
        val result = call(base.newBuilder().addPathSegments("api/me/reauth").build(), cookie,
            buildJsonObject { put("password", password) })
        if (!result.requiredFlag("ok")) malformed()
    }

    /** The ticket is single use; the socket is cancelled with its foreground collector. */
    override fun live(id: String, after: Long) = callbackFlow<JsonObject> {
        val cookie = authorize(null)
        val url = base.newBuilder().addPathSegments("api/agentbot/socket-ticket").build()
        val token = call(url, cookie, buildJsonObject { put("runId", id) }).text("ticket")
        val request = Request.Builder().url(base.newBuilder().addPathSegments("agentbot/live").build())
            .header("Origin", origin).header("Cookie", cookie).build()
        val socket = transport.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrent() || cookies(url) != cookie) close(AgentBotFailure(AgentBotFailure.ACCOUNT))
                else if (!webSocket.send(buildJsonObject { put("ticket", token); put("after", after) }.toString())) close(IOException())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent() || cookies(url) != cookie) {
                    close(AgentBotFailure(AgentBotFailure.ACCOUNT))
                    return
                }
                val frame = if (text.length <= 192 * 1024) runCatching {
                    SiteJson.parseToJsonElement(text) as? JsonObject
                }.getOrNull() else null
                if (frame == null) close(SiteApiError.Malformed) else trySend(frame)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(if (response?.code in listOf(401, 403)) AgentBotFailure(AgentBotFailure.UNAVAILABLE) else IOException())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                close(if (code == 1008) AgentBotFailure(AgentBotFailure.UNAVAILABLE) else IOException())
            }
        })
        awaitClose { socket.cancel() }
    }.conflate()

    /** Both review and submission reauthorize from scratch, including after device authentication. */
    suspend fun load(
        id: String, push: PushPayload?, decision: AgentDecision? = null,
        sendEncrypted: (suspend (JsonObject) -> Unit)? = null,
    ): AgentRun {
        if (!agentRunId.matches(id) || (push != null && id != push.agent?.runId)) throw AgentBotFailure(AgentBotFailure.UNAVAILABLE)
        val cookie = authorize(push)
        val url = base.newBuilder().addPathSegments("api/agentbot/runs").addPathSegment(id).build()
        val run = AgentRun.parse(call(url, cookie))
        if (run.id != id || (push != null && !run.matches(push))) throw AgentBotFailure(AgentBotFailure.UNAVAILABLE)
        if (decision == null) return run
        if (!decision.permits(run, push)) throw AgentBotFailure(AgentBotFailure.CHANGED)
        val q = run.question ?: throw AgentBotFailure(AgentBotFailure.CHANGED)
        if (run.encrypted && sendEncrypted == null) throw AgentBotFailure(AgentBotFailure.ENCRYPTED)
        val answer = buildJsonObject {
            put("questionId", q.id)
            put("revision", q.revision)
            put("choice", decision.choice)
            if (decision.choice == "yes") decision.confirmedAmount?.let { put("confirmedAmount", it) }
        }
        val result = call(url.newBuilder().addPathSegment("answer").build(), cookie, answer,
            quickAction = push.takeIf { decision.reviewed == null })
        if (run.encrypted || "encryptedReply" in result) {
            val reply = result["encryptedReply"] as? JsonObject ?: throw AgentBotFailure(AgentBotFailure.ENCRYPTED)
            if (!run.encrypted || !result.requiredFlag("pending") || reply.text("networkId") != run.network ||
                reply.text("channel") != run.channel || sendEncrypted == null) throw AgentBotFailure(AgentBotFailure.ENCRYPTED)
            checkAccount(push)
            val args = buildJsonObject {
                put("networkId", run.network)
                put("target", run.channel)
                for (key in listOf("gid", "epoch", "reply", "text")) put(key, reply.text(key).ifBlank { malformed() })
            }
            attempt { sendEncrypted(args) }.getOrElse { throw AgentBotFailure(AgentBotFailure.ENCRYPTED) }
        }
        return run
    }
}
