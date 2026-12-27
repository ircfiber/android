package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

internal data class ServicePage(val read: Inquiry, val params: JsonObject = fields(), val initial: String? = null, val reply: Boolean = false)
internal data class Proposal(val title: String, val change: Change, val params: JsonObject,
                             val check: () -> Boolean = { true }, val readAll: Boolean = false,
                             val memoSender: String? = null)
internal class Panel(
    val api: SiteApi, val view: ServiceView, val network: NetworkInfo, val go: (ServicePage) -> Unit,
    val propose: (Proposal) -> Unit, val open: (IrcBuffer, String) -> Unit,
    val openRecordedAccess: (String) -> Unit,
) {
    val client get() = view.session.client
    val data get() = view.data
    val actor get() = view.session.actor
    val channel get() = view.scope.str("channel")
    @Composable fun link(label: String, page: Inquiry, params: JsonObject = fields()) =
        ServiceButton(label) { go(ServicePage(page, params)) }
    @Composable fun action(label: String, change: Change, params: JsonObject = fields(), enabled: Boolean = true,
                           check: () -> Boolean = { true }) {
        if (!view.allows(change)) return
        ServiceButton(label, enabled) { propose(Proposal(label, change, JsonObject(view.scope + params), check)) }
    }
}

@Composable internal fun ServiceButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(enabled = enabled, onClick = onClick) { Text(label) }
}

@Composable internal fun serviceInput(label: String, initial: String = "", secret: Boolean = false): String {
    var value by remember(label) { mutableStateOf(initial) }
    OutlinedTextField(value, { if (it.none { c -> c in "\r\n\u0000" }) value = it }, label = { Text(label) },
        singleLine = true, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
    return value
}

@Composable internal fun ServiceDialog(
    api: SiteApi, client: IrcClient, section: String, channel: IrcBuffer? = null, target: String = "", onDismiss: () -> Unit,
    shortcut: ServiceShortcut? = null,
) {
    val name = remember { channel?.name.orEmpty() }
    var initialReview by remember { mutableStateOf(shortcut?.review) }
    val root = remember {
        if (shortcut != null) return@remember shortcut.page
        val room = fields("channel" to name)
        when (section) {
            "channel", "invite" -> ServicePage(Inquiry.channelInfo, room)
            "assist" -> ServicePage(Inquiry.channelJoinAssist, room)
            "group" -> ServicePage(Inquiry.groupInfo, fields("group" to target))
            "bot" -> ServicePage(Inquiry.botInfo, room)
            "memos", "channelMemo" -> ServicePage(Inquiry.memoList, initial = target.takeIf { it.isNotBlank() })
            "host" -> ServicePage(Inquiry.hostInfo)
            "operator" -> ServicePage(Inquiry.operStats)
            else -> ServicePage(Inquiry.accountInfo, fields("targetNick" to target.ifBlank { null }))
        }
    }
    var page by remember { mutableStateOf(root) }
    var refresh by remember { mutableIntStateOf(0) }
    val session = remember(refresh) { ServiceSession(api, client) }
    DisposableEffect(session) { onDispose { session.close() } }
    val scope = rememberCoroutineScope()
    var network by remember { mutableStateOf<NetworkInfo?>(null) }
    var proposal by remember(page, session) { mutableStateOf<Proposal?>(null) }
    var view by remember(page, session) { mutableStateOf<ServiceView?>(null) }
    var error by remember(page, session) { mutableStateOf("") }
    var receipt by remember { mutableStateOf("") }
    val bodies = remember(page, client, client.connectionEpoch) { mutableStateMapOf<MemoKey, String>() }
    var memoActor by remember(page) { mutableStateOf("") }
    var memoThread by remember(page, session, memoActor) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var nested by remember { mutableStateOf<Pair<IrcBuffer, String>?>(null) }
    val refusal = remember { channel?.let(client::lastJoinRefusal) }
    val go: (ServicePage) -> Unit = { receipt = ""; if (page == it) refresh++ else page = it }
    var recordedAccess by remember { mutableStateOf<String?>(null) }
    recordedAccess?.let { name ->
        RecordedAccess(api, client, name) { recordedAccess = null; refresh++ }
        return
    }
    val nestedPage = nested
    if (nestedPage != null) {
        val close = { nested = null; refresh++; Unit }
        if (nestedPage.second == "access") SavedAccess(api, client, nestedPage.first, emptyList(), "access", false, close)
        else ServiceDialog(api, client, nestedPage.second, nestedPage.first, onDismiss = close)
        return
    }
    fun valid() = when {
        section == "assist" -> channel != null && refusal != null && client.lastJoinRefusal(channel) == refusal
        section == "invite" -> channel != null && client.activeChannel(channel) && channel.namesComplete &&
            channel.member(target) == null && target.isNotBlank() && !client.serviceIdentity(target, "")
        section in listOf("channel", "bot", "channelMemo") -> channel != null && client.activeChannel(channel) && channel.name == name
        else -> true
    }
    LaunchedEffect(page, session) {
        busy = true
        try {
            ensureServices(valid(), "Membership or join refusal changed. Close and check the channel.")
            val info = api.networks().getOrNull()?.singleOrNull { it.id == client.settings.networkId }
                ?: throw ServiceFailure("Cannot verify this network. Refresh to try again.")
            ensureServices(info.services == client.services && info.connectedAtMs == client.connectionEpoch,
                "Connection or services changed. Refresh network settings first.")
            network = info
            var fresh = session.read(page.read, page.params)
            if (page.read == Inquiry.channelJoinAssist && fresh.current() && valid() &&
                listOf(Change.channelInvite, Change.channelUnbanSelf, Change.channelJoinWithKey).none(fresh::allows) &&
                fresh.response.obj("capabilities").obj("channelBanSearch").str("state") == "allowed") {
                fresh = session.read(Inquiry.channelBanSearch, page.params)
                ensureServices(valid(), "Join refusal changed. Check the channel again.")
            }
            if (page.read == Inquiry.memoList && memoActor != session.actor) {
                bodies.clear()
                memoActor = session.actor
            }
            val prepare = initialReview
            initialReview = null
            if (prepare != null) {
                val draft = prepare(fresh)
                ensureServices(valid() && fresh.current() && fresh.allows(draft.change),
                    "This action isn't authorized for the current account. Refresh to review available controls.")
                proposal = draft
            }
            view = fresh
        } catch (e: ServiceFailure) { error = e.message.orEmpty() } finally { busy = false }
    }
    LaunchedEffect(view) {
        val visible = view ?: return@LaunchedEffect
        while (visible.current() && valid()) delay(500)
        if (!busy && view === visible) {
            view = null; proposal = null; bodies.clear()
            error = "Review expired or connection changed. Refresh to continue."
        }
    }
    fun submit(basis: ServiceView, draft: Proposal) {
        if (busy || proposal !== draft) return
        proposal = null; busy = true; view = null; receipt = ""
        scope.launch {
            try {
                ensureServices(valid() && draft.check() && basis.current())
                if (draft.change == Change.memoRead) {
                    val entries = basis.data.rows("entries").filter {
                        if (draft.readAll) it.flag("unread") && (draft.memoSender == null || it.str("sender") == draft.memoSender)
                        else it["number"].toString() == draft.params.str("selection")
                    }
                    ensureServices(entries.isNotEmpty())
                    for ((index, entry) in entries.withIndex()) {
                        val current = if (index == 0) basis else session.read(Inquiry.memoList, basis.scope)
                        ensureServices(valid() && android.os.SystemClock.elapsedRealtime() < basis.expires &&
                            entry in current.data.rows("entries"), "Inbox changed. Refresh to review remaining memos.")
                        val number = (entry["number"] as? JsonPrimitive)?.intOrNull ?: throw ServiceFailure("Missing memo number.")
                        val params = JsonObject(current.scope + fields("selection" to number.toString()))
                        val memo = session.submit(current, Change.memoRead, params).obj("data")
                        ensureServices(memo.str("kind") == "memo" && memo.str("account").equals(session.actor, true) &&
                            memo.str("channel").equals(current.scope.str("channel"), true) &&
                            listOf("number", "sender", "sentAt").all { memo[it] == entry[it] }, "Memo changed. Refresh the inbox.")
                        bodies[MemoKey(number, memo.str("sender"), memo.str("sentAt"))] = memo.str("text")
                        receipt = "Confirmed: ${index + 1} of ${entries.size} memos read."
                    }
                    refresh++
                    return@launch
                }
                val result = session.submit(basis, draft.change, draft.params)
                val data = result.obj("data")
                if (draft.change == Change.memoDelete) bodies.clear()
                receipt = "Confirmed: ${draft.title}." + when (draft.change) {
                    Change.accountRecover -> if (data.flag("nickHeld")) " Nick still held; check again before switching." else " You can switch nick now."
                    Change.accountRegister -> " ${data.str("state")}. ${data.str("instructions")}"
                    Change.channelInvite, Change.channelUnbanSelf -> if (section == "assist") " Retry joining the channel." else ""
                    Change.accountPrivacy -> if (data.str("verification") == "acceptedOnly") " Accepted; not independently verified." else " ${data.str("readback")}"
                    Change.accountSet -> " ${data.str("effect")}"
                    Change.memoSendOps, Change.memoSendGroup -> " ${data["recipients"]} recipients."
                    else -> ""
                }
                if (draft.change == Change.accountRegister && data.str("kind") == "registration") {
                    val registration = ServiceView(session, Inquiry.accountInfo, fields(), result, basis.generation)
                    if (registration.current() && registration.allows(Change.accountConfirm)) {
                        view = registration
                        return@launch
                    }
                }
                refresh++
            } catch (e: ServiceFailure) { error = e.message.orEmpty() } finally { busy = false }
        }
    }
    val basis = view
    val draft = proposal
    val info = network
    val label = when (section) {
        "channel" -> "Channel Central"; "bot" -> "Channel bot"; "assist" -> "Ask ChanServ to let me in"
        "invite" -> "Invite to a channel"; "memos", "channelMemo" -> "MemoServ inbox"; "operator" -> "Operator tools"
        "group" -> "GroupServ"
        else -> if (target.isEmpty()) "IRC account" else "Registered account info"
    }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("$label · ${name.ifEmpty { client.settings.networkName }}") }, text = {
        key(page, session, draft != null) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (receipt.isNotBlank()) Text(receipt)
                if (busy) Text("Waiting for services…")
                if (error.isNotBlank()) Text(error)
                if (basis != null && info != null) {
                    Text("${client.nick} · ${session.actor.ifBlank { "not identified" }}")
                    if (draft != null) {
                        Text("Review: ${draft.title}")
                        for ((k, v) in draft.params) {
                            val secret = k in setOf("password", "code", "key", "modes")
                            Text("$k: ${if (secret) "hidden" else (v as? JsonPrimitive)?.content.orEmpty()}")
                        }
                        if (draft.change in listOf(Change.memoSend, Change.memoSendGroup, Change.memoSendOps))
                            Text("Plaintext memo. No sent archive. Send only once.")
                        if (draft.change == Change.memoSendGroup) Text("This sends to members of the entire group.")
                        if (draft.change == Change.memoSendOps) Text("This sends to channel operators, not the channel inbox.")
                        if (draft.change == Change.channelRecover) Text("Recovering control can remove other operators’ privileges and change channel modes.")
                        if (draft.change == Change.globalSend) Text("Broadcast to the network now. Existing queued items will not be sent.")
                        if (draft.change == Change.accountDrop) Text("Permanent IRC deletion. Your website account is separate.")
                        if (basis.response.obj("capabilities").obj(draft.change.name).str("state") == "service_checked")
                            Text("The service checks your permission when you submit.")
                    } else {
                        val panel = Panel(api, basis, info, go, { proposal = it }, { b, s -> nested = b to s }, { recordedAccess = it })
                        when {
                            basis.inquiry == Inquiry.channelBanSearch -> {
                                Text("Join assistance unavailable. Current channel restrictions:")
                                val data = basis.data
                                for ((key, label) in mapOf("banCount" to "Matching bans", "quietCount" to "Quiets")) {
                                    (data[key] as? JsonPrimitive)?.intOrNull?.let { Text("$label: $it") }
                                }
                                for ((key, label) in mapOf("inviteOnly" to "Invite only", "hasKey" to "Key required",
                                    "full" to "Channel full", "moderated" to "Moderated", "requiresIdentification" to "Identification required"))
                                    if (data.flag(key)) Text(label)
                            }
                            basis.inquiry == Inquiry.groupInfo || basis.inquiry == Inquiry.memoOpsInfo -> panel.NativeMemo()
                            section == "assist" -> {
                                val choices = listOf(Change.channelInvite, Change.channelUnbanSelf, Change.channelJoinWithKey).filter(basis::allows)
                                val expected = when (refusal) { "473" -> Change.channelInvite; "474" -> Change.channelUnbanSelf; "475" -> Change.channelJoinWithKey; else -> null }
                                if (expected != null && choices.singleOrNull() == expected) panel.action("Ask ChanServ to let me in", expected)
                                else Text("No matching permission for this refusal.")
                            }
                            section == "invite" -> {
                                panel.action("Invite $target to $name", Change.channelInvite, fields("targetNick" to target))
                                if (!basis.allows(Change.channelInvite)) Text("ChanServ did not authorize this invitation.")
                            }
                            page.read.pin in setOf("chanserv", "botserv") -> panel.ChannelPages(channel)
                            page.read.pin == "memoserv" -> panel.MemoPages(
                                page.initial ?: if (section == "channelMemo") name else target,
                                bodies, page.reply, memoThread,
                            ) { memoThread = it }
                            section == "operator" -> panel.StaffPages()
                            else -> panel.IdentityPages(target)
                        }
                    }
                }
                if (section == "operator" && basis == null && !busy) StaffLinks { go(ServicePage(it)) }
                if (!busy && draft == null && page != root) ServiceButton("Back to $label") { go(root) }
            }
        }
    }, confirmButton = {
        if (!busy && draft != null && basis != null) ServiceButton("Confirm") { submit(basis, draft) }
        else if (!busy) ServiceButton("Refresh") { refresh++ }
    }, dismissButton = { ServiceButton(if (draft != null) "Cancel" else "Close", !busy) {
        if (draft != null) proposal = null else onDismiss()
    } })
}
