package com.kevinpostal.fiberirc.data.calls

import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.SiteJson
import com.kevinpostal.fiberirc.data.people.ContactRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** Which side placed the call (the viewer's side). */
enum class CallDirection { INCOMING, OUTGOING }

/** `ringing` → live; `active` → joined; `ended` → terminal with an [CallView.endReason]. */
enum class CallState { RINGING, ACTIVE, ENDED }

/**
 * One call (`CallView`): `networkId` is the viewer's network, `nick` the other party. Unknown
 * `state`/`direction` values decode as null via [parseCallView] — dropped, never crashing.
 */
data class CallView(
    val id: String,
    val direction: CallDirection,
    val networkId: String,
    val nick: String,
    val state: CallState,
    val endReason: String = "",
    val roomId: String? = null,
    val createdAt: Long = 0L,
    val answeredAt: Long? = null,
    val endedAt: Long? = null,
    val seen: Boolean = false,
    /** Ring deadline (unix ms) from `call_ringing` pushes; absent on socket frames. */
    val expiresAt: Long? = null,
)

/** Parses a `CallView` frame; null when `state`/`direction` is unknown or the shape is wrong. */
fun parseCallView(value: kotlinx.serialization.json.JsonElement): CallView? {
    val raw = value as? JsonObject ?: return null
    fun text(key: String): String? = (raw[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun time(key: String): Long? = (raw[key] as? JsonPrimitive)?.longOrNull
    val direction = when (text("direction")) {
        "incoming" -> CallDirection.INCOMING
        "outgoing" -> CallDirection.OUTGOING
        else -> return null
    }
    val state = when (text("state")) {
        "ringing" -> CallState.RINGING
        "active" -> CallState.ACTIVE
        "ended" -> CallState.ENDED
        else -> return null
    }
    val id = text("id") ?: return null
    val networkId = text("networkId") ?: return null
    val nick = text("nick") ?: return null
    return CallView(
        id = id, direction = direction, networkId = networkId, nick = nick, state = state,
        endReason = text("endReason").orEmpty(),
        roomId = text("roomId"),
        createdAt = time("createdAt") ?: 0L,
        answeredAt = time("answeredAt"),
        endedAt = time("endedAt"),
        seen = (raw["seen"] as? JsonPrimitive)?.booleanOrNull ?: false,
        expiresAt = time("expiresAt"),
    )
}

/** Per-contact dial reachability (`POST /api/calls/availability`). */
@Serializable
data class CallAvailability(
    val available: List<ContactRef> = emptyList(),
    val offline: List<ContactRef> = emptyList(),
    val needsFriend: List<ContactRef> = emptyList(),
)

/** Server `{"error":code}` values of the calls API. */
enum class CallError { UNAVAILABLE, BUSY, IN_PROGRESS, RATE_LIMITED, NOT_RINGING, FAILED }

/** A calls request the server refused, with its stable [error] code. */
class CallException(val error: CallError, message: String) : Exception(message)

/** The calls surface [CallCenter] drives; implemented by [CallsApi], faked in tests. */
interface CallBackend {
    suspend fun callAvailability(contacts: List<ContactRef>): CallAvailability
    suspend fun startCall(networkId: String, nick: String): CallView
    suspend fun answerCall(id: String): CallView
    suspend fun declineCall(id: String): CallView
    suspend fun cancelCall(id: String): CallView
    suspend fun endCall(id: String): CallView
    suspend fun calls(limit: Int = 20): List<CallView>
    suspend fun markCallsSeen(networkId: String, nick: String)
}

/** Best dial reachability for one contact (ports `CallReach`; `NONE` = not in the last answer). */
enum class CallReach { AVAILABLE, OFFLINE, NEEDS_FRIEND, NONE }

/**
 * 1:1 calls over [SiteApi] (contracts live on production today). Unknown `CallView.state`/`direction`
 * frames are dropped, never thrown. Server error codes map to [CallError]; anything else (401 session
 * loss, transport failures) propagates as-is.
 */
class CallsApi(private val site: SiteApi) : CallBackend {
    override suspend fun callAvailability(contacts: List<ContactRef>): CallAvailability {
        val body = site.postJson("api/calls/availability", SiteJson.encodeToJsonElement(
            AvailabilityBody.serializer(), AvailabilityBody(contacts))).getOrThrow().jsonObject
        return SiteJson.decodeFromJsonElement(CallAvailability.serializer(), body)
    }

    override suspend fun startCall(networkId: String, nick: String): CallView =
        callResult(site.postJson("api/calls", SiteJson.encodeToJsonElement(
            ContactRef.serializer(), ContactRef(networkId, nick))).getOrThrow())

    override suspend fun answerCall(id: String): CallView =
        callResult(site.postJson("api/calls/$id/answer", kotlinx.serialization.json.JsonObject(emptyMap())).getOrThrow())

    override suspend fun declineCall(id: String): CallView =
        callResult(site.postJson("api/calls/$id/decline", kotlinx.serialization.json.JsonObject(emptyMap())).getOrThrow())

    override suspend fun cancelCall(id: String): CallView =
        callResult(site.postJson("api/calls/$id/cancel", kotlinx.serialization.json.JsonObject(emptyMap())).getOrThrow())

    override suspend fun endCall(id: String): CallView =
        callResult(site.postJson("api/calls/$id/end", kotlinx.serialization.json.JsonObject(emptyMap())).getOrThrow())

    override suspend fun calls(limit: Int): List<CallView> {
        val body = site.getJson("api/calls", mapOf("limit" to limit.coerceIn(1, 100).toString())).getOrThrow()
        val array = body.jsonObject["calls"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return array.mapNotNull { runCatching { parseCallView(it) }.getOrNull() }
    }

    override suspend fun markCallsSeen(networkId: String, nick: String) {
        site.postJson("api/calls/seen", SiteJson.encodeToJsonElement(
            ContactRef.serializer(), ContactRef(networkId, nick))).getOrThrow()
    }

    /** The VoIP device route is iOS-only (`bundleId` must equal the APNs topic); kept for API parity. */
    suspend fun registerVoipDevice(token: String, environment: String) {
        site.postJson("api/me/voip-devices", kotlinx.serialization.json.buildJsonObject {
            put("token", JsonPrimitive(token)); put("environment", JsonPrimitive(environment)); put("bundleId", JsonPrimitive("com.ircfiber.ios"))
        }).getOrThrow()
    }

    suspend fun unregisterVoipDevice(token: String) {
        site.deletePath(listOf("api", "me", "voip-devices", token)).getOrThrow()
    }

    companion object {
        @Serializable
        private data class AvailabilityBody(val contacts: List<ContactRef> = emptyList())

        private fun callResult(body: kotlinx.serialization.json.JsonElement): CallView =
            parseCallView(body.jsonObject.getValue("call"))
                ?: throw SiteApiError.Malformed

        /** Maps a thrown [SiteApiError] to its stable [CallError] code. */
        fun errorOf(e: Throwable): CallError {
            val code: String? = when (e) {
                is SiteApiError.Conflict -> (e.body as? JsonObject)?.get("error")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                is SiteApiError.Message -> e.text
                else -> null
            }
            return when (code) {
                "call_unavailable" -> CallError.UNAVAILABLE
                "call_busy" -> CallError.BUSY
                "call_in_progress" -> CallError.IN_PROGRESS
                "rate_limited" -> CallError.RATE_LIMITED
                "call_not_ringing" -> CallError.NOT_RINGING
                else -> CallError.FAILED
            }
        }
    }
}

/** Runs `block`, mapping a server refusal to [CallException]; session/transport failures pass through. */
suspend fun <T> CallsApi.guarded(block: suspend CallsApi.() -> T): T {
    try {
        return block()
    } catch (e: SiteApiError) {
        throw CallException(CallsApi.errorOf(e), e.message ?: "Call failed")
    }
}
