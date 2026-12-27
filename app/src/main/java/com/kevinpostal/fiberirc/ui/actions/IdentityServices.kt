package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.api.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

@Composable internal fun Panel.IdentityPages(target: String) {
    val atheme = data.str("provider") == "atheme" || network.services?.provider == "atheme"
    val managed = network.systemManaged == true
    when (view.inquiry) {
        Inquiry.accountInfo -> {
            if (data.str("kind") == "registration") {
                val account = data.str("account")
                val native = view.response.obj("capabilities").obj("accountConfirm").obj("registration").str("protocol") == "native"
                Text("Confirm registration · $account")
                val code = serviceInput("Confirmation code", secret = true)
                action("Confirm registration", Change.accountConfirm,
                    fields("code" to code, "account" to account.takeIf { native || atheme }),
                    code.isNotBlank() && (!(native || atheme) || account.isNotBlank()))
                return
            }
            Text("${data.str("nick")} · ${data.str("account")} ${data.str("targetAccount")}")
            if ("registered" in data) Text(if (data.flag("registered")) "Registered ${data.str("accountRegistered")}" else "Not registered")
            if (data.str("lastSeen").isNotBlank()) Text("Last seen ${data.str("lastSeen")}")
            for (f in data.rows("fields")) Text("${f.str("name")}: ${f.str("value")}")
            if (target.isNotEmpty()) {
                NetworkManager(target)
                return
            }
            if (actor.isNotEmpty()) {
                link("Grouped nicknames & deletion", Inquiry.accountGroups)
                link("Sign-in & certificates", Inquiry.accountCertList)
                link("Protection, modes & profile", Inquiry.accountSettings)
                link("Hostname", Inquiry.hostInfo)
                link("Auto-join", Inquiry.accountAjoinList)
                link("My channels", Inquiry.accountAlist)
                link("MemoServ inbox", Inquiry.memoList)
            }
            val account = serviceInput("Account", actor.ifEmpty { client.nick }).trim()
            val password = serviceInput("IRC account password", secret = true)
            action("Identify nickname", Change.accountIdentify, fields("account" to account, "password" to password),
                account.isNotBlank() && password.isNotEmpty())
            if (view.allows(Change.accountRegister)) {
                val policy = view.response.obj("capabilities").obj("accountRegister").obj("registration")
                val email = serviceInput(if (policy.flag("emailRequired")) "Email (required)" else "Email (optional)")
                val bytes = password.toByteArray().size
                val min = (policy["minPasswordBytes"] as? JsonPrimitive)?.intOrNull ?: 1
                val max = (policy["maxPasswordBytes"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
                action("Register nickname", Change.accountRegister, fields("password" to password, "email" to email.ifBlank { null },
                    "account" to account.takeIf { policy.flag("customAccountName") && it.isNotEmpty() }),
                    bytes in min..max && (!policy.flag("emailRequired") || '@' in email))
            }
            if (view.allows(Change.accountConfirm)) {
                val code = serviceInput("Confirmation code", secret = true)
                val native = view.response.obj("capabilities").obj("accountConfirm").obj("registration").str("protocol") == "native"
                action("Confirm registration", Change.accountConfirm, fields("code" to code, "account" to account.takeIf { native || atheme }), code.isNotBlank())
            }
            action("Add current nick to group", Change.accountGroup, fields("account" to if (atheme) actor else account,
                "password" to password.takeIf { !atheme && it.isNotEmpty() }), account.isNotBlank() && (actor.isNotEmpty() || password.isNotEmpty()))
            val nick = serviceInput("Preferred nickname", network.nick.orEmpty())
            action("Reclaim $nick", Change.accountRecover, fields("nick" to nick, "password" to password.ifBlank { null }),
                nick.isNotBlank() && (actor.isNotBlank() || password.isNotEmpty()))
            var nickError by remember { mutableStateOf("") }
            if (nick.isNotBlank() && nick != client.nick) ServiceButton("Switch to $nick") {
                if (!view.current() || !client.switchNickname(nick)) nickError = "Check the connection and nickname."
            }
            if (nickError.isNotEmpty()) Text(nickError)
            if (view.allows(Change.accountPrivacy)) for (field in if (atheme) listOf("email") else listOf("email", "status", "mask", "quit")) {
                for (hide in listOf(true, false)) action("${if (hide) "Hide" else "Show"} $field", Change.accountPrivacy,
                    fields("field" to field, "enabled" to hide))
            }
        }
        Inquiry.accountGroups -> {
            val names = data.strings("nicks")
            if (names.none { it.equals(client.nick, true) }) {
                action("Group ${client.nick} with $actor", Change.accountGroup, fields("account" to actor))
            }
            var display by remember { mutableStateOf("") }
            LaunchedEffect(view) { try { display = view.session.read(Inquiry.accountSettings).data.str("display") } catch (_: ServiceFailure) { display = "" } }
            for (nick in names) {
                Text(if (nick == display) "$nick · display nickname" else nick)
                if (nick != client.nick) ServiceButton("Switch to $nick") { if (view.current()) client.switchNickname(nick) }
                if (names.size > 1 && display.isNotEmpty() && !nick.equals(display, true)) action("Remove $nick from group", Change.accountUngroup, fields("nick" to nick))
                if (!managed && display.isNotEmpty() && view.allows(Change.accountDrop) &&
                    (names.size == 1 && nick.equals(display, true) || !atheme && names.size > 1 && !nick.equals(display, true))) {
                    val password = if (data.flag("dropPasswordRequired")) serviceInput("Password for $nick", secret = true) else ""
                    val typed = serviceInput("Type $nick to delete")
                    action(if (names.size == 1) "Delete IRC account" else "Delete nickname $nick", Change.accountDrop,
                        fields("nick" to nick, "password" to password.ifBlank { null }), typed == nick && (!data.flag("dropPasswordRequired") || password.isNotEmpty()))
                }
            }
        }
        Inquiry.accountSettings -> {
            Text("Display: ${data.str("display")} · ${data.str("email")} · protection: ${data.flag("protect")} ${data.str("protectAfter")}")
            val options = data.strings("availableOptions")
            for (key in options) {
                val values = when (key) {
                    "protect" -> if (!atheme) listOf("off", "20s", "60s", "300s") else if (data.flag("protectDelaySupported")) listOf("off", "on", "20s", "60s") else listOf("off", "on")
                    "autoop", "keepmodes", "unlisted" -> listOf(if (data.flag(key)) "off" else "on")
                    "display", "greet", "language", "email" -> listOf(serviceInput("New $key", data.str(key)))
                    else -> emptyList()
                }
                for (value in values) action("Set $key: $value", Change.accountSet, fields("option" to key, "value" to value),
                    value != data.str(key) && (value.isNotEmpty() || key == "greet"))
                if (key == "email" && managed) {
                    var email by remember { mutableStateOf("") }
                    LaunchedEffect(view) { email = api.me().getOrNull()?.email.orEmpty() }
                    if (email.isNotBlank()) action("Use my IRC Fiber email", Change.accountSet, fields("option" to "email", "value" to email))
                }
            }
            if (data.flag("emailConfirmationPending")) {
                val code = serviceInput("Email confirmation code", secret = true)
                action("Confirm email", Change.accountConfirmEmail, fields("code" to code), code.isNotBlank())
            }
            action("Sign out of this IRC connection", Change.accountLogout)
        }
        Inquiry.accountCertList -> {
            for (cert in data.rows("entries")) {
                val fingerprint = cert.str("fingerprint")
                Text("$fingerprint · ${cert.str("description")}")
                action("Remove login certificate", Change.accountCertDel, fields("fingerprint" to fingerprint))
            }
            if (managed) {
                val fingerprint = serviceInput("Certificate fingerprint")
                val password = serviceInput("Website password", secret = true)
                var status by remember { mutableStateOf("") }
                var confirm by remember(fingerprint, password) { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                if (confirm) Text("Allow this certificate to sign in permanently as $actor?\n$fingerprint")
                ServiceButton(if (confirm) "Confirm permanent access" else "Add permanent login certificate",
                    fingerprint.isNotBlank() && password.isNotEmpty() && status.isEmpty()) {
                    if (!confirm) confirm = true
                    else if (status.isEmpty() && view.current()) {
                        status = "Submitting…"
                        scope.launch {
                            val result = api.postJson(listOf("api", "me", "irc-account", "certs"), fields("fingerprint" to fingerprint, "currentPassword" to password))
                            status = if (result.isSuccess) "Certificate submitted. Refresh to verify." else "Not confirmed. Check before trying again."
                        }
                    }
                }
                Text(status)
            }
        }
        Inquiry.accountAjoinList -> {
            Text("Saved by NickServ, separate from connection auto-join.")
            val existing = data.rows("entries").map { it.str("channel") }
            for (room in existing) action("Remove $room", Change.accountAjoinDel, fields("channel" to room))
            val rooms = serviceInput("Channels, comma-separated")
            val key = serviceInput("Key (one channel only)", secret = true)
            action("Add channels", Change.accountAjoinAdd, fields("channels" to rooms, "key" to key.ifBlank { null }),
                rooms.isNotBlank() && (key.isEmpty() || ',' !in rooms))
            val joined = client.buffers.filter { client.activeChannel(it) && it.name !in existing }.joinToString(",") { it.name }
            if (joined.isNotEmpty()) action("Import joined channels without keys", Change.accountAjoinAdd, fields("channels" to joined))
        }
        Inquiry.accountAlist -> for (entry in data.rows("entries")) {
            val name = entry.str("channel")
            Text("$name · ${entry.str("access")} ${if (entry.flag("noExpire")) "no expiry" else ""}")
            val room = client.buffer(name)
            if (room != null && client.activeChannel(room)) ServiceButton("Manage channel") { open(room, "channel") }
            else {
                link("Manage channel", Inquiry.channelInfo, fields("channel" to name))
                ServiceButton("Join $name") { if (view.current()) client.joinChannel(name) }
            }
        }
        Inquiry.hostInfo -> {
            Text("Current: ${data.str("currentHost")} · assigned: ${data.str("assignedVhost")} · requested: ${data.str("requestedVhost")}")
            val host = serviceInput("Requested hostname")
            action("Request hostname", Change.hostRequest, fields("host" to host), host.isNotBlank())
            action("Turn on", Change.hostOn); action("Turn off", Change.hostOff)
            link("Open MemoServ inbox", Inquiry.memoList)
        }
        else -> Unit
    }
}

@Composable private fun Panel.NetworkManager(nick: String) {
    val scope = rememberCoroutineScope()
    var resolution by remember { mutableStateOf<JsonObject?>(null) }
    var review by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf("") }
    suspend fun resolve(): JsonObject? {
        val result = api.request("GET", listOf("api", "admin", "services-access", "resolve"), mapOf("networkId" to network.id, "nick" to nick),
            headers = mapOf("X-Requested-With" to "fetch")).getOrNull() as? JsonObject ?: return null
        return result.takeIf { it.str("networkId") == network.id && it.str("nick") == nick && it.str("account").isNotBlank() &&
            it.str("account").equals(data.str("targetAccount"), true) && !data.flag("service") &&
            it.str("userId").isNotBlank() && it.str("username").isNotBlank() && it.str("revision").isNotBlank() &&
            it["hasServicesManager"] in listOf(JsonPrimitive(true), JsonPrimitive(false)) && it["isAdmin"] in listOf(JsonPrimitive(true), JsonPrimitive(false)) }
    }
    LaunchedEffect(view) {
        val access = api.getJson("api/me/services-access").getOrNull() as? JsonObject
        if (access?.flag("isAdmin") == true) admin = api.me().getOrNull()?.id.orEmpty()
    }
    if (admin.isEmpty()) return
    Text("Network services · all channels")
    if (status.isNotEmpty()) Text(status)
    val r = resolution
    if (r == null) ServiceButton("Resolve linked website account", status != "Verifying…") {
        if (status != "Verifying…") {
            status = "Verifying…"
            scope.launch {
                resolution = resolve(); status = if (resolution == null) "No verified link." else ""
            }
        }
    } else {
        val action = if (r.flag("hasServicesManager")) "revoke" else "grant"
        Text("${r.str("username")} · ${r.str("account")} · Services manager: ${r.flag("hasServicesManager")}")
        if (r.flag("isAdmin") || r.str("userId").equals(admin, true)) Text("Read only")
        else if (!review) ServiceButton("Review $action") { review = true }
        else ServiceButton("Confirm $action Services manager for ${r.str("username")}") {
            if (!review || !view.current()) return@ServiceButton
            review = false; resolution = null; status = "Verifying…"
            scope.launch {
                if (resolve() != r || !view.current()) { status = "Identity or role changed. Review again."; return@launch }
                val body = JsonObject(r.filterKeys { it in setOf("networkId", "nick", "account", "userId", "username", "revision") } + fields("confirm" to true))
                val result = api.request("POST", listOf("api", "admin", "services-access", action), body = body,
                    headers = mapOf("X-Requested-With" to "fetch"))
                val after = resolve()
                status = if (result.isSuccess && after?.str("userId") == r.str("userId") && after.flag("hasServicesManager") == (action == "grant"))
                    "Confirmed $action." else "Unconfirmed. Check current roles before trying again."
                resolution = after
            }
        }
    }
}

@Composable internal fun Panel.NativeMemo() {
    val group = view.inquiry == Inquiry.groupInfo
    val change = if (group) Change.memoSendGroup else Change.memoSendOps
    val to = if (group) data.str("group") else "$channel operators"
    Text(to)
    if (group) for (key in listOf("founder", "description", "registered", "channel", "url"))
        data.str(key).takeIf { it.isNotBlank() }?.let { Text("$key: $it") }
    if (client.services?.trusted("memoserv") == null) {
        Text("Approve MemoServ in Settings → Services before sending.")
    } else if (!view.allows(change)) {
        Text("Sending to $to is not authorized. Refresh to check again.")
    } else {
        Text("Plaintext memo to $to. Everyone in this audience may read it.")
        val text = serviceInput("Memo")
        val valid = text == text.trim() && text.none(Char::isISOControl)
        if (!valid) Text("Remove leading or trailing spaces and control characters.")
        action("Send memo to $to", change, fields("text" to text), valid && text.isNotBlank())
    }
}

internal data class MemoKey(val number: Int, val sender: String, val sentAt: String)

@Composable internal fun Panel.MemoPages(
    initial: String, bodies: Map<MemoKey, String>, reply: Boolean, thread: String?, selectThread: (String?) -> Unit,
) {
    when (view.inquiry) {
        Inquiry.memoList -> {
            Text("${channel.ifEmpty { "Personal" }} · ${data["unreadCount"]} unread")
            if (channel.isNotEmpty()) link("Personal inbox", Inquiry.memoList)
            for (b in client.buffers) if (client.activeChannel(b) && b.name != channel) link(b.name, Inquiry.memoList, fields("channel" to b.name))
            link("Blocked senders", Inquiry.memoIgnoreList); link("Incoming memos", Inquiry.memoSettings)
            var unread by remember { mutableStateOf(false) }
            var recipient by remember { mutableStateOf(initial) }
            var known by remember { mutableStateOf(reply || initial.startsWith('#') || initial.startsWith('&')) }
            var verified by remember { mutableStateOf("") }
            var verifiedView by remember { mutableStateOf<ServiceView?>(null) }
            val scope = rememberCoroutineScope()
            ServiceButton(if (unread) "Show all" else "Unread only") { unread = !unread }
            val entries = remember(data, thread) {
                data.rows("entries").filter { thread == null || it.str("sender") == thread }
            }
            val filter = if (thread == null) serviceInput("Conversation filter") else ""
            if (thread == null) {
                var grouped by remember { mutableStateOf(false) }
                ServiceButton(if (grouped) "Show memos" else "Conversations") { grouped = !grouped }
                if (grouped) {
                    val groups = remember(entries) { entries.groupBy { it.str("sender") } }
                    for ((sender, group) in groups) {
                        val count = group.count { it.flag("unread") }
                        if ((!unread || count > 0) && sender.contains(filter, true)) {
                            ServiceButton("$sender · $count unread · ${group.size} memos") { selectThread(sender) }
                        }
                    }
                    return
                }
            } else {
                ServiceButton("Back to inbox") { selectThread(null) }
                Text("Conversation with $thread")
            }
            val unreadCount = entries.count { it.flag("unread") }
            if (unreadCount > 0 && view.allows(Change.memoRead)) {
                val label = "Read all $unreadCount unread memos" + (thread?.let { " from $it" } ?: "")
                ServiceButton("$label…") {
                    propose(Proposal(label, Change.memoRead, view.scope, readAll = true, memoSender = thread))
                }
            }
            for (entry in entries.filter { (!unread || it.flag("unread")) && it.str("sender").contains(filter, true) }) {
                val sender = entry.str("sender")
                val number = (entry["number"] as? JsonPrimitive)?.intOrNull ?: continue
                Text("$sender · ${entry.str("sentAt")} ${if (entry.flag("unread")) "unread" else ""}")
                val memo = MemoKey(number, sender, entry.str("sentAt"))
                val cached = bodies[memo]
                if (cached == null || entry.flag("unread")) action("Read memo $number", Change.memoRead, fields("selection" to number.toString()))
                else key(memo) {
                    var expanded by remember { mutableStateOf(true) }
                    ServiceButton(if (expanded) "Collapse memo $number" else "Expand memo $number") { expanded = !expanded }
                    if (expanded) Text(cached)
                }
                ServiceButton("Reply to $sender") {
                    if (channel.isNotEmpty()) go(ServicePage(Inquiry.memoList, initial = sender, reply = true))
                    else { recipient = sender; known = true; verified = "" }
                }
                action("Delete memo $number from $sender", Change.memoDelete, fields("number" to number))
                ServiceButton("Block $sender…") { go(ServicePage(Inquiry.memoIgnoreList, initial = sender)) }
            }
            if (thread == null && filter.isEmpty() && !unread && entries.isNotEmpty()) {
                action("Delete all ${entries.size} memos · numbers will change", Change.memoDelete, fields("all" to true))
            }
            if (channel.isEmpty()) {
                Text("New memo · plaintext, no sent archive")
                androidx.compose.material3.OutlinedTextField(recipient, { recipient = it; known = false; verified = "" }, label = { Text("Nickname, account or channel") }, singleLine = true)
                val room = recipient.startsWith('#') || recipient.startsWith('&')
                if (recipient.startsWith('!')) Text("Open a GroupServ entry in Saved access to send to a group.")
                else if (!room && recipient.isNotBlank()) {
                    ServiceButton(if (known) "Use live nick" else "Use as known account") { known = !known; verified = "" }
                    if (!known) ServiceButton("Verify nickname") {
                        val name = recipient
                        scope.launch {
                            try {
                                val result = view.session.read(Inquiry.accountInfo, fields("targetNick" to name))
                                if (recipient == name) { verifiedView = result; verified = result.data.str("targetAccount") }
                            } catch (_: ServiceFailure) { verified = ""; verifiedView = null }
                        }
                    }
                    if (!known) Text(if (verified.isBlank()) "No verified account" else "Verified: $verified")
                }
                val text = serviceInput("Memo")
                val live = !room && !known
                val to = if (live) verified else recipient
                if (!room && !recipient.startsWith('!') && to.isNotBlank() && view.response.obj("capabilities").obj("memoCheck").str("state") == "allowed") {
                    link("Check last memo to $to", Inquiry.memoCheck, fields("account" to to, "targetNick" to recipient.takeIf { live }))
                }
                action("Send memo to $to", Change.memoSend, fields("recipient" to to, "targetNick" to recipient.takeIf { live }, "text" to text),
                    !recipient.startsWith('!') && to.isNotBlank() && text.isNotBlank() && text == text.trim()) {
                    !live || verifiedView?.current() == true
                }
            }
        }
        Inquiry.memoCheck -> {
            val account = data.str("account")
            Text("Last memo to $account · ${data.str("sentAt")} · ${if (data.flag("unread")) "unread" else "read"}")
            if (data.flag("unread")) action("Cancel last unread memo to $account", Change.memoCancel)
        }
        Inquiry.memoIgnoreList -> {
            for (item in data.rows("entries")) action("Unblock ${item.str("mask")}", Change.memoIgnoreRemove, fields("entry" to item.str("mask")))
            val entry = serviceInput("Sender or mask", initial)
            action("Block sender", Change.memoIgnoreAdd, fields("entry" to entry), entry.isNotBlank())
        }
        Inquiry.memoSettings -> {
            Text("Limit: ${data["limit"]} · maximum: ${data["maxLimit"]}")
            if (data.flag("locked")) Text("Limit locked by the service") else {
                val limit = serviceInput("Incoming limit (0 turns off)").toIntOrNull()
                val max = (data["maxLimit"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
                action("Set limit", Change.memoLimitSet, fields("limit" to limit), limit != null && limit in 0..max)
            }
        }
        else -> Unit
    }
}
