package com.kevinpostal.fiberirc.data.api

import android.os.SystemClock
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID

internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
internal fun JsonObject.flag(key: String) = this[key] == JsonPrimitive(true)
internal fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.rows(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun JsonObject.strings(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
internal fun fields(vararg pairs: Pair<String, Any?>) = buildJsonObject {
    for ((k, v) in pairs) when (v) {
        null -> Unit
        is String -> put(k, v)
        is Boolean -> put(k, v)
        is Number -> put(k, v)
        is JsonElement -> put(k, v)
        else -> error("Invalid service field")
    }
}

/** Each write has exactly one read basis, except invite, whose self variant answers a refused JOIN. */
internal enum class Inquiry(val kind: String, val pin: String = "chanserv") {
    discover("", ""), channelInfo("channel"), channelAccessList("channelAccess"), channelModeLockList("modeLocks"),
    channelAkickList("channelAkicks"), channelOptionList("channelOptions"), channelEntryMessageList("channelEntryMessages"),
    channelClonePreview("channelClonePreview"), channelJoinAssist("channelJoinAssist"),
    channelBanSearch("channelBanSearch"), groupInfo("group", "groupserv"), memoOpsInfo("memoOps", "memoserv"),
    botList("bots", "botserv"), botInfo("channelBot", "botserv"), relayStatus("relay", "botserv"),
    accountInfo("account", "nickserv"), accountGroups("groups", "nickserv"), accountSettings("accountSettings", "nickserv"),
    accountCertList("certs", "nickserv"), accountAjoinList("ajoin", "nickserv"), accountAlist("alist", "nickserv"),
    hostInfo("hostname", "hostserv"), memoList("memoInbox", "memoserv"), memoCheck("memoCheck", "memoserv"),
    memoIgnoreList("memoIgnore", "memoserv"),
    memoSettings("memoSettings", "memoserv"), operStats("operStats", "operserv"), akillList("akills", "operserv"),
    akillView("akills", "operserv"), hostWaiting("hostRequests", "hostserv"), globalQueue("globalQueue", "global")
}

internal enum class Change(val basis: Inquiry, val revision: Boolean = true) {
    channelRegister(Inquiry.channelInfo), channelTopicSet(Inquiry.channelInfo), channelTopicLock(Inquiry.channelInfo),
    channelRecover(Inquiry.channelInfo), memoSendGroup(Inquiry.groupInfo), memoSendOps(Inquiry.memoOpsInfo),
    channelKeepTopic(Inquiry.channelInfo), channelSync(Inquiry.channelInfo), channelUp(Inquiry.channelInfo), channelDown(Inquiry.channelInfo),
    channelAccessSet(Inquiry.channelAccessList), channelAccessRemove(Inquiry.channelAccessList),
    channelModeLockChange(Inquiry.channelModeLockList), channelAkickAdd(Inquiry.channelAkickList), channelAkickRemove(Inquiry.channelAkickList),
    channelOptionSet(Inquiry.channelOptionList), channelEntryMessageAdd(Inquiry.channelEntryMessageList),
    channelEntryMessageRemove(Inquiry.channelEntryMessageList), channelClone(Inquiry.channelClonePreview),
    channelInvite(Inquiry.channelInfo), channelUnbanSelf(Inquiry.channelJoinAssist), channelJoinWithKey(Inquiry.channelJoinAssist),
    botAssign(Inquiry.botInfo), botUnassign(Inquiry.botInfo), botAdd(Inquiry.botInfo), botRemove(Inquiry.botInfo),
    botMain(Inquiry.botInfo), botGreet(Inquiry.botInfo), botFantasy(Inquiry.botInfo), botSay(Inquiry.botInfo), botAct(Inquiry.botInfo),
    relayPair(Inquiry.relayStatus), relayApprove(Inquiry.relayStatus), relayDirection(Inquiry.relayStatus),
    relayPause(Inquiry.relayStatus), relayResume(Inquiry.relayStatus), relayDisconnect(Inquiry.relayStatus),
    accountIdentify(Inquiry.accountInfo, false), accountRegister(Inquiry.accountInfo, false), accountConfirm(Inquiry.accountInfo, false),
    accountGroup(Inquiry.accountInfo, false), accountRecover(Inquiry.accountInfo, false), accountPrivacy(Inquiry.accountInfo),
    accountSet(Inquiry.accountSettings), accountConfirmEmail(Inquiry.accountSettings, false), accountLogout(Inquiry.accountSettings, false),
    accountUngroup(Inquiry.accountGroups), accountDrop(Inquiry.accountGroups), accountCertDel(Inquiry.accountCertList),
    accountAjoinAdd(Inquiry.accountAjoinList), accountAjoinDel(Inquiry.accountAjoinList),
    hostRequest(Inquiry.hostInfo), hostOn(Inquiry.hostInfo), hostOff(Inquiry.hostInfo),
    memoRead(Inquiry.memoList), memoDelete(Inquiry.memoList), memoSend(Inquiry.memoList, false), memoCancel(Inquiry.memoCheck),
    memoIgnoreAdd(Inquiry.memoIgnoreList), memoIgnoreRemove(Inquiry.memoIgnoreList), memoLimitSet(Inquiry.memoSettings),
    akillAdd(Inquiry.akillList), akillRemove(Inquiry.akillList), hostActivate(Inquiry.hostWaiting), hostReject(Inquiry.hostWaiting),
    globalSend(Inquiry.globalQueue);

    fun permits(state: String) = state == "allowed" || state == "service_checked" && this != channelRegister && this != channelRecover &&
        (basis.pin == "chanserv" || basis.pin == "botserv")
}

private val groupName = Regex("""![^#&+!@\s*?,:\x00-\x1f\x7f][^!@\s*?,:\x00-\x1f\x7f]*""")
internal fun isServiceGroup(value: String) = groupName.matches(value) && value.encodeToByteArray().size <= 31

internal fun validMemoReceipt(data: JsonObject, destination: String): Boolean {
    val count = data["recipients"] as? JsonPrimitive ?: return false
    return data.str("kind") == "memoSent" && destination.isNotBlank() && data.str("recipient").equals(destination, true) &&
        !count.isString && (count.intOrNull ?: 0) > 0
}

internal class ServiceFailure(message: String) : Exception(message)
internal fun ensureServices(valid: Boolean, message: String = "Review changed or expired. Refresh and review again.") {
    if (!valid) throw ServiceFailure(message)
}

internal class ServiceView(
    val session: ServiceSession, val inquiry: Inquiry, val scope: JsonObject, val response: JsonObject,
    val generation: Long, val expires: Long = SystemClock.elapsedRealtime() + 60_000,
) {
    val data = response.obj("data")
    val revision = response.str("revision")
    var consumed = false
        private set
    fun current() = !consumed && session.current(generation) && SystemClock.elapsedRealtime() < expires
    fun allows(change: Change) = (response.str("action") == inquiry.name ||
        change == Change.accountConfirm && response.str("action") == Change.accountRegister.name && data.str("kind") == "registration") &&
        change.permits(response.obj("capabilities").obj(change.name).str("state")) &&
        (!change.revision || revision.length in 1..128 && revision.all { it in '!'..'~' })
    fun consume() { ensureServices(current()); consumed = true }
}

/** One interactive review session, one in-flight operation. WebSocket callbacks never submit frames. */
internal class ServiceSession(private val api: SiteApi, val client: IrcClient) : AutoCloseable {
    private val network = client.settings.networkId
    private val connectedAt = client.connectionEpoch
    private val config = client.services
    private val ownNick = client.nick
    private val synced = CompletableDeferred<Unit>()
    private var socket: WebSocket? = null
    private var pending: Pair<String, CompletableDeferred<JsonObject>>? = null
    @Volatile private var generation = 0L
    @Volatile private var closed = false
    private var epoch = ""
    var actor = ""
        private set

    fun current(serial: Long) = !closed && serial == generation && client.state == IrcState.CONNECTED &&
        client.upstreamConnected && connectedAt > 0 && client.connectionEpoch == connectedAt && network.isNotBlank() &&
        client.settings.networkId == network && client.services == config && client.nick == ownNick

    @Synchronized private fun accept(frame: JsonObject) {
        if (closed) return
        when (frame.str("type").ifEmpty { frame.str("y") }) {
            "sync" -> {
                val row = frame.rows("networks").singleOrNull { it.str("networkId").ifBlank { it.str("id") } == network }
                val settings = row?.get("services")?.let {
                    runCatching { Json { ignoreUnknownKeys = true }.decodeFromJsonElement(NetworkServices.serializer(), it) }.getOrNull()
                }
                if (row == null || !row.flag("connected") || row["connectedAtMs"] != JsonPrimitive(connectedAt) ||
                    row.str("connectionEpoch").isBlank() || settings != config) return close()
                val account = row.str("servicesAccount")
                if (when (row.str("servicesAccountState")) {
                        "account" -> account.isBlank()
                        "none" -> account.isNotEmpty()
                        else -> true
                    }) return close()
                if (synced.isCompleted && (actor != account || epoch != row.str("connectionEpoch"))) return close()
                actor = account
                epoch = row.str("connectionEpoch")
                synced.complete(Unit)
            }
            "services_result" -> pending?.let { (id, reply) -> if (frame.str("requestId") == id) reply.complete(frame) }
            "irc_event" -> if (synced.isCompleted && (frame.str("nid").ifEmpty { frame.str("network") } in
                listOf(network, client.settings.networkName))) when (frame.str("c").ifEmpty { frame.str("command") }) {
                "SERVICES_STATE" -> {
                    val params = frame.strings("p").ifEmpty { frame.strings("params") }
                    val state = if (actor.isEmpty()) "none" else "account"
                    if (params.getOrNull(0) != state || params.getOrNull(1) != actor || params.getOrNull(2) != epoch) close()
                }
                "DISCONNECT", "CONNECTED", "CONNECT", "001" -> close()
                "SERVICES_INVALIDATED" -> generation++
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > 16_777_216) return close()
            when (val data = runCatching { Json.parseToJsonElement(text) }.getOrNull()) {
                is JsonArray -> data.forEach { if (it is JsonObject) accept(it) }
                is JsonObject -> accept(data)
                else -> close()
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { response?.close(); close() }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = close()
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        synced.completeExceptionally(ServiceFailure("Cannot verify the current services session. Reconnect and refresh."))
        pending?.second?.completeExceptionally(ServiceFailure("Connection lost. Outcome unconfirmed; check before trying again."))
        socket?.cancel()
    }

    suspend fun read(inquiry: Inquiry, params: JsonObject = fields()): ServiceView {
        ensureServices(current(generation), "Connect to the network, then refresh.")
        if (socket == null) socket = api.serviceSocket(listener)
        withTimeoutOrNull(15_000) { synced.await() } ?: throw ServiceFailure("No current network snapshot. Refresh to try again.")
        ensureServices(inquiry.pin.isEmpty() || config?.trusted(inquiry.pin) != null ||
            inquiry == Inquiry.accountInfo && "draft/account-registration" in client.upstreamCaps.orEmpty(),
            "Approve ${inquiry.pin} in Settings → Services first.")
        ensureServices(actor.isNotEmpty() || inquiry in listOf(Inquiry.channelInfo, Inquiry.accountInfo, Inquiry.discover),
            "Identify your IRC account first.")
        if (inquiry == Inquiry.groupInfo) ensureServices(isServiceGroup(params.str("group")), "Invalid GroupServ name.")
        if (inquiry == Inquiry.memoOpsInfo || inquiry == Inquiry.channelBanSearch) {
            ensureServices(config?.trusted("chanserv") != null && params.str("channel").isNotBlank(), "Approve ChanServ first.")
        }
        val serial = generation
        val readParams = if (inquiry == Inquiry.accountInfo && params.isEmpty())
            fields("account" to actor.ifEmpty { ownNick }) else params
        val response = request(inquiry.name, readParams, serial, null)
        val view = ServiceView(this, inquiry, params, response, serial)
        ensureServices(view.current())
        val data = view.data
        ensureServices(inquiry.kind.isEmpty() || data.str("kind") == inquiry.kind, "Service returned an incomplete view.")
        if (inquiry == Inquiry.groupInfo || inquiry == Inquiry.memoOpsInfo || inquiry == Inquiry.channelBanSearch)
            ensureServices(data.str("provider") == "atheme", "No verified Atheme response.")
        for (key in if (inquiry == Inquiry.memoCheck) listOf("account") else listOf("channel", "targetChannel", "section", "targetNick", "group")) {
            if (key in params) ensureServices(params.str(key).equals(data.str(key), true), "Service scope changed.")
        }
        if (inquiry == Inquiry.memoList) ensureServices(data.str("channel").equals(params.str("channel"), true))
        if (inquiry.pin == "memoserv" && inquiry != Inquiry.memoCheck && inquiry != Inquiry.memoOpsInfo ||
            inquiry.pin == "nickserv" && inquiry != Inquiry.accountInfo)
            ensureServices(data.str("account").equals(actor, true), "Account changed. Refresh to continue.")
        return view
    }

    suspend fun submit(view: ServiceView, change: Change, params: JsonObject): JsonObject {
        ensureServices(view.session === this && view.current() && view.allows(change))
        ensureServices(actor.isNotEmpty() || change in listOf(Change.accountIdentify, Change.accountRegister,
            Change.accountGroup, Change.accountConfirm, Change.accountRecover), "Identify your IRC account first.")
        val basis = when {
            change == Change.channelInvite && "targetNick" !in params -> Inquiry.channelJoinAssist
            change == Change.accountGroup && view.inquiry == Inquiry.accountGroups -> Inquiry.accountGroups
            else -> change.basis
        }
        ensureServices(view.inquiry == basis && view.scope.all { (key, value) -> params[key] == value })
        if (basis == Inquiry.memoList) ensureServices(view.scope["channel"] == params["channel"])
        if (change == Change.memoSend) ensureServices(!params.str("recipient").startsWith('!'), "Open the GroupServ entry in Saved access.")
        if (change == Change.channelRecover) ensureServices(view.data.str("provider") == "atheme" && view.data.flag("registered"))
        if (change == Change.memoSendGroup || change == Change.memoSendOps) {
            val text = params.str("text")
            ensureServices(config?.trusted("memoserv") != null && view.data.str("provider") == "atheme" &&
                text.isNotBlank() && text == text.trim() && text.none(Char::isISOControl))
        }
        if (basis == Inquiry.accountInfo) ensureServices(view.scope.isEmpty())
        if (basis.pin == "nickserv" && config?.trusted("nickserv") == null) ensureServices(
            change in listOf(Change.accountRegister, Change.accountConfirm) &&
                "draft/account-registration" in client.upstreamCaps.orEmpty() &&
                view.response.obj("capabilities").obj(change.name).obj("registration").str("protocol") == "native")
        if (view.data.str("kind") == "registration" && "account" in params)
            ensureServices(params.str("account") == view.data.str("account"))
        ensureServices(params.values.none { it is JsonPrimitive && it.isString && it.content.any { c -> c in "\u0000\r\n" } },
            "Remove line breaks and try again.")
        view.consume()
        val result = request(change.name, params, view.generation, view.revision.takeIf { change.revision })
        if (change == Change.memoSendGroup || change == Change.memoSendOps) {
            val destination = if (change == Change.memoSendGroup) params.str("group") else params.str("channel")
            ensureServices(validMemoReceipt(result.obj("data"), destination),
                "Delivery unconfirmed. Check with recipients before sending again.")
        }
        return result
    }

    private suspend fun request(action: String, params: JsonObject, serial: Long, revision: String?): JsonObject {
        val id = UUID.randomUUID().toString()
        val reply = CompletableDeferred<JsonObject>()
        val frame = fields("cmd" to "services", "network" to network, "action" to action, "params" to params,
            "requestId" to id, "expectedConnectionEpoch" to epoch, "expectedActorAccount" to actor, "expectedRevision" to revision)
        try {
            synchronized(this) {
                ensureServices(current(serial) && pending == null && epoch.isNotBlank())
                pending = id to reply
                ensureServices(socket?.send(frame.toString()) == true, "Not sent. Reconnect and review again.")
            }
            val result = withTimeoutOrNull(45_000) { reply.await() }
                ?: throw ServiceFailure("No confirmation. Check the current state before trying again.")
            val status = result.str("status")
            if (status in listOf("stale", "unavailable", "rejected")) {
                val reason = result.str("reasonCode").takeIf { it.matches(Regex("[a-z0-9_]{1,80}")) }?.replace('_', ' ')
                throw ServiceFailure("$status: ${reason ?: "refresh and review permissions"}.")
            }
            ensureServices(status == "confirmed" && result.str("network") == network && result.str("action") == action &&
                result.str("connectionEpoch") == epoch, "Unconfirmed. Check the current state before trying again.")
            return result
        } finally { synchronized(this) { if (pending?.first == id) pending = null } }
    }
}
