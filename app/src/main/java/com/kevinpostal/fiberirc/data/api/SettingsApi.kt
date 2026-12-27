package com.kevinpostal.fiberirc.data.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

// Account-settings calls of `SiteAPI.swift` (Settings → Account / Login Sessions / Bouncer / This Device).
// Every non-2xx answer is `SiteApiError.failure` (a wrong current password stays a `Message`, not `Unauthorized`).

/** GET /api/me/sessions row: one signed-in browser or app; times are server-clock epoch ms. */
@Serializable
data class LoginSession(
    val ref: String,
    val createdAt: Long,
    val lastAccess: Long,
    val expiresAt: Long,
    val clientIp: String = "",
    val userAgent: String = "",
    val current: Boolean = false,
    val clientCount: Int = 0,
    val newLocation: Boolean = false,
    val geoCity: String = "",
    val geoCountryCode: String = "",
    val clients: List<LoginClient> = emptyList(),
)

@Serializable
data class LoginClient(val ref: String, val connectedAt: Long, val clientIp: String, val userAgent: String, val current: Boolean = false)

@Serializable
data class Revocation(val revoked: Int = 1, val failed: Int = 0, val clientsDropped: Int? = null)

@Serializable
data class SignInMethod(val ref: String, val provider: String, val label: String, val display: String, val linkedAt: Long, val lastUsedAt: Long)

@Serializable
data class SignInMethods(val hasPassword: Boolean, val methods: List<SignInMethod> = emptyList())

suspend fun SiteApi.signInMethods() = getJson("api/me/sign-in-methods").decodeAs(SignInMethods.serializer())

/** GET /api/me/sessions answer; [now] is the server clock (ms). */
@Serializable
data class LoginSessions(val sessions: List<LoginSession>, val now: Long)

/** GET /api/me/bouncer/clients row: a client attached through the bouncer right now. */
@Serializable
data class BouncerClient(
    val sid: String,
    val networkId: String = "",
    val networkName: String = "",
    val clientId: String = "",
    val nick: String = "",
    val peer: String = "",
    val tls: Boolean = false,
    val attachedAt: Long = 0,
    val lastRecvMs: Long = 0,
    val lastSendMs: Long = 0,
    /** "app" (an IRC Fiber app's own connection) or "external"; null on an older row — reads as external. */
    val kind: String? = null,
    /** How this session authenticated: token, password, certificate or app; null on older rows. */
    val accessMethod: String? = null,
)

@Serializable
data class BouncerClients(val clients: List<BouncerClient>, val now: Long)

/** POST /api/me/bouncer/settings answer. */
@Serializable
data class BouncerAccessSettings(val requireTls: Boolean, val maxClients: Int, val maxClientsCeiling: Int)

/** GET /api/me/devices/mine `device`: this install's own row. Times are server-clock epoch ms. */
@Serializable
data class MeDevice(
    val ref: String = "",
    val model: String = "",
    val osVersion: String = "",
    val appVersion: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val lastSeenAt: Long = 0,
    val push: PushStatus = PushStatus(),
    val bouncer: BouncerStatus? = null,
    val kind: String = "app",
    val name: String = "",
    val autoName: String = "",
    val current: Boolean = false,
    val lastIp: String = "",
) {
    /** Push registration; `environment`/`bundleId`/`lastSeenAt` present when [on]. */
    @Serializable
    data class PushStatus(
        val on: Boolean = false,
        val environment: String? = null,
        val bundleId: String? = null,
        val lastSeenAt: Long? = null,
    )

    @Serializable
    data class BouncerStatus(val online: Boolean = false, val networks: List<NetworkStatus> = emptyList())

    @Serializable
    data class NetworkStatus(val networkId: String, val networkName: String = "", val cursor: Long = 0)
}

@Serializable
data class MyDevice(val device: MeDevice? = null, val now: Long)

@Serializable
private class PasswordChanged(val sessionsEnded: Int = 0)

private val ME = listOf("api", "me")

/** GET /api/me/sessions. */
suspend fun SiteApi.loginSessions(): Result<LoginSessions> =
    getJson(ME + "sessions").decodeAs(LoginSessions.serializer())

/** DELETE /api/me/sessions/<ref> — signs that login out (the server refuses the current one). */
suspend fun SiteApi.revokeSession(ref: String): Result<Revocation> {
    require(ref.isNotBlank())
    val result = request("DELETE", ME + listOf("sessions", ref))
    return if (result.getOrNull() == JsonNull) Result.success(Revocation()) else result.decodeAs(Revocation.serializer())
}

suspend fun SiteApi.revokeOthers(): Result<Revocation> =
    request("DELETE", ME + "sessions").decodeAs(Revocation.serializer())

/** POST /api/me/password `{oldPassword,newPassword}` — the number of other sessions signed out. */
suspend fun SiteApi.changePassword(current: String, new: String): Result<Int> =
    postJson(ME + "password", buildJsonObject { put("oldPassword", current); put("newPassword", new) })
        .decodeAs(PasswordChanged.serializer()).map { it.sessionsEnded }

/** POST /api/me/reauth — the account password counts as a fresh sign-in for the next 15 minutes. */
suspend fun SiteApi.confirmPassword(password: String): Result<Unit> =
    postJson(ME + "reauth", buildJsonObject { put("password", password) }).map { }

/** GET /api/me/bouncer, typed. */
suspend fun SiteApi.bouncer(): Result<Bouncer> = bouncerSettings().decodeAs(Bouncer.serializer())

/** GET /api/me/bouncer/clients — attached clients, newest first. */
suspend fun SiteApi.bouncerClients(): Result<BouncerClients> =
    getJson(ME + listOf("bouncer", "clients")).decodeAs(BouncerClients.serializer())

/** POST /api/me/bouncer/clients/<sid>/disconnect — drops one attached client; it may reconnect. */
suspend fun SiteApi.disconnectBouncerClient(sid: String): Result<Unit> =
    request("POST", ME + listOf("bouncer", "clients", sid, "disconnect")).map { }

/** Forget the device's replay cursors and private views. Replay alone uses the separate /replay endpoint. */
suspend fun SiteApi.resetBouncerDevice(clientId: String): Result<Unit> =
    deletePath(ME + listOf("bouncer", "devices", clientId))

/** POST /api/me/bouncer — (re)generates the account-wide bouncer password; other clients using it disconnect. */
suspend fun SiteApi.createBouncerToken(): Result<Bouncer> =
    request("POST", ME + "bouncer").decodeAs(Bouncer.serializer())

/** DELETE /api/me/bouncer (204) — revokes the account-wide password (the app's own token is unaffected). */
suspend fun SiteApi.revokeBouncerPassword(): Result<Unit> = deletePath(ME + "bouncer")

/**
 * POST /api/me/bouncer/settings — partial patch of `{playbackLines, requireTls, allowPasswordAuth,
 * allowedCidrs, maxClients, awayMessage}`. Every present key is validated before it is stored; only the given
 * keys change, so callers send just what the user edited.
 */
suspend fun SiteApi.updateBouncerAccess(
    requireTls: Boolean? = null,
    maxClients: Int? = null,
    playbackLines: Int? = null,
    allowPasswordAuth: Boolean? = null,
    allowedCidrs: List<String>? = null,
    awayMessage: String? = null,
): Result<BouncerAccessSettings> =
    postJson(
        ME + listOf("bouncer", "settings"),
        buildJsonObject {
            playbackLines?.let { put("playbackLines", it) }
            requireTls?.let { put("requireTls", it) }
            allowPasswordAuth?.let { put("allowPasswordAuth", it) }
            allowedCidrs?.let { cidrs ->
                put("allowedCidrs", buildJsonArray { cidrs.forEach { c -> add(JsonPrimitive(c)) } })
            }
            maxClients?.let { put("maxClients", it) }
            awayMessage?.let { put("awayMessage", it) }
        },
    ).decodeAs(BouncerAccessSettings.serializer())

/**
 * GET /api/me/bouncer/config — the typed per-scope settings contract. Fetched lazily for the selected scope
 * only (`networkId` for network/channel/device, `channel` also for channel, `clientId` also for device,
 * `module` for one installed module's rules). A server predating the contract has no `configVersion` and the
 * UI never calls this.
 */
suspend fun SiteApi.bouncerConfig(
    scope: String,
    networkId: String? = null,
    channel: String? = null,
    clientId: String? = null,
    module: String? = null,
): Result<BouncerConfig> {
    val query = LinkedHashMap<String, String>()
    query["scope"] = scope
    networkId?.let { query["networkId"] = it }
    channel?.let { query["channel"] = it }
    clientId?.let { query["clientId"] = it }
    module?.let { query["module"] = it }
    return getJson(ME + listOf("bouncer", "config"), query).decodeAs(BouncerConfig.serializer())
}

/**
 * POST /api/me/bouncer/config — saves the typed contract. Only [fields]' changed entries are sent (an explicit
 * null restores an inherited default); a 409 [SiteApiError.Conflict] means someone else saved first. Answers
 * the canonical GET shape.
 */
suspend fun SiteApi.saveBouncerConfig(
    scope: String,
    expectedRevision: String,
    fields: Map<String, JsonElement?>,
    networkId: String? = null,
    channel: String? = null,
    clientId: String? = null,
    module: String? = null,
): Result<BouncerConfig> =
    postJson(
        ME + listOf("bouncer", "config"),
        buildJsonObject {
            put("scope", scope)
            networkId?.let { put("networkId", it) }
            channel?.let { put("channel", it) }
            clientId?.let { put("clientId", it) }
            module?.let { put("module", it) }
            put("expectedRevision", expectedRevision)
            putJsonObject("fields") { for ((k, v) in fields) put(k, v ?: JsonNull) }
        },
    ).decodeAs(BouncerConfig.serializer())

/**
 * POST /api/me/bouncer/config — runs one server-offered [action] (load/unload, rule edits, notes, Add channel…).
 * [argument] fills the action's labeled entry; [confirmed] must be true when the action is destructive or
 * reconnects. The caller's draft is never discarded on failure.
 */
suspend fun SiteApi.runBouncerAction(
    scope: String,
    expectedRevision: String,
    action: String,
    module: String? = null,
    argument: String? = null,
    confirmed: Boolean? = null,
    networkId: String? = null,
    channel: String? = null,
    clientId: String? = null,
): Result<BouncerConfig> =
    postJson(
        ME + listOf("bouncer", "config"),
        buildJsonObject {
            put("scope", scope)
            networkId?.let { put("networkId", it) }
            channel?.let { put("channel", it) }
            clientId?.let { put("clientId", it) }
            module?.let { put("module", it) }
            put("expectedRevision", expectedRevision)
            put("action", action)
            argument?.let { put("argument", it) }
            if (confirmed == true) put("confirmed", true)
        },
    ).decodeAs(BouncerConfig.serializer())

/**
 * GET /api/me/bouncer/certificates — enrolled client certificates, plus the outbound identity when
 * [networkId] selects a network. A server predating the contract omits `certificateVersion` and the UI hides
 * this panel instead of calling.
 */
suspend fun SiteApi.bouncerCertificates(networkId: String? = null): Result<BouncerCertificates> {
    val query = LinkedHashMap<String, String>()
    networkId?.let { query["networkId"] = it }
    return getJson(ME + listOf("bouncer", "certificates"), query).decodeAs(BouncerCertificates.serializer())
}

/** POST /api/me/bouncer/certificates — confirms a pending inbound enrollment (TLS `*certauth Add` first). */
suspend fun SiteApi.confirmInboundCert(id: String): Result<BouncerCertificates> =
    postJson(
        ME + listOf("bouncer", "certificates"),
        buildJsonObject {
            put("operation", "confirm")
            put("id", id)
            put("confirmed", true)
        },
    ).decodeAs(BouncerCertificates.serializer())

/** POST /api/me/bouncer/certificates — removes an inbound enrollment (its sessions drop, other logins keep). */
suspend fun SiteApi.removeInboundCert(id: String): Result<BouncerCertificates> =
    postJson(
        ME + listOf("bouncer", "certificates"),
        buildJsonObject {
            put("operation", "remove")
            put("id", id)
            put("confirmed", true)
        },
    ).decodeAs(BouncerCertificates.serializer())

/**
 * POST /api/me/bouncer/certificates — the outbound lifecycle on one network: `generate` stages a replacement
 * (the active identity keeps working until `activate` reconnects — register the new fingerprint with network
 * services first), `discard` drops the staged one, `revoke` removes the active identity, `rewrap` re-seals the
 * key (only while issuance is available). Revoking locally never removes a service-side registration.
 */
suspend fun SiteApi.bouncerOutboundCert(
    operation: String,
    networkId: String,
    expectedRevision: Int,
    generation: String? = null,
): Result<BouncerCertificates> =
    postJson(
        ME + listOf("bouncer", "certificates"),
        buildJsonObject {
            put("operation", operation)
            put("networkId", networkId)
            put("expectedRevision", expectedRevision)
            generation?.let { put("generation", it) }
            put("confirmed", true)
        },
    ).decodeAs(BouncerCertificates.serializer())

/** GET /api/me/devices/mine — this install's own row (null until the server has seen it). */
suspend fun SiteApi.myDevice(): Result<MyDevice> =
    getJson(ME + listOf("devices", "mine")).decodeAs(MyDevice.serializer())
