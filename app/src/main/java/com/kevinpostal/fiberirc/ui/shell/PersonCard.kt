package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.people.*
import com.kevinpostal.fiberirc.ui.actions.ServiceDialog
import com.kevinpostal.fiberirc.ui.actions.copyText
import com.kevinpostal.fiberirc.ui.people.friendForMember
import com.kevinpostal.fiberirc.ui.settings.EditProfile
import androidx.compose.ui.input.key.*
import kotlinx.serialization.json.*

internal fun ShellController.fiberServer(client: IrcClient): Boolean =
    (manager.networkInfos.value.firstOrNull { it.id == client.settings.networkId }?.host ?: client.settings.host)
        .equals("irc.ircfiber.com", true)

@Composable
internal fun PersonCard(hub: HubPeople, cl: IrcClient, channel: IrcBuffer, nick: String) {
    val shell = hub.shell
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val network = cl.settings.networkId
    val self = nick.equals(cl.nick, true)
    val member = channel.member(nick)
    val friends by hub.people.friends.collectAsState()
    val friend = friendForMember(friends, network, nick)
    val block = hub.stores.blockList
    block.masks.collectAsState().value
    var draft by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var memo by remember { mutableStateOf(false) }
    var mask by remember { mutableStateOf("$nick!*@*") }
    var profile by remember { mutableStateOf<com.kevinpostal.fiberirc.data.api.Me?>(null) }
    fun close() { shell.card = null }
    fun request(body: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { body() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                message = e.message ?: "Couldn't complete request"
            } finally { busy = false }
        }
    }
    if (memo) { ServiceDialog(shell.api, cl, "memos", target = friend?.account.orEmpty(), onDismiss = ::close); return }
    val editing = profile
    if (editing != null) {
        EditProfile(shell.api, editing, ::close) { close() }
        return
    }
    fun send(full: Boolean) {
        if (!IrcClient.isValidNick(nick) || cl !in shell.clients || cl.state != IrcState.CONNECTED || block.isBlocked(nick)) {
            message = "Check the nickname, connection and ignore list."; return
        }
        val target = cl.queryBuffer(nick)
        if (draft.isNotBlank()) {
            if (draft.any { it.isISOControl() }) { message = "Enter one line of text."; return }
            cl.sendMessage(draft, target, false)
            message = "Message queued for $nick · Open conversation to check delivery"
            draft = ""
        }
        if (full) { close(); shell.show(target, cl) }
    }
    HubDialog(nick, ::close) {
        PersonCardClientLabel(shell.manager, cl, channel, nick)
        if (channel.kind == IrcBufferKind.CHANNEL) Text("${channel.name} · ${cl.settings.networkName}")
        if (!member?.realname.isNullOrBlank()) Text(member?.realname.orEmpty())
        if (message.isNotEmpty()) Text(message)
        if (self) {
            TextButton(enabled = !busy, onClick = { request { profile = shell.api.me().getOrThrow() } }) { Text("Edit profile & status") }
            TextButton(onClick = { close(); shell.openSettings() }) { Text("Account & avatar") }
            OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Away message or new nickname") })
            if (cl.state == IrcState.CONNECTED) {
                TextButton(onClick = { cl.sendInput("/back", channel); close() }) { Text("Set available") }
                TextButton(enabled = draft.isNotBlank() && draft.none { it.isISOControl() }, onClick = { cl.sendInput("/away $draft", channel); close() }) { Text("Away") }
                TextButton(enabled = IrcClient.isValidNick(draft), onClick = { cl.switchNickname(draft); close() }) { Text("Change nickname") }
            }
        } else {
            val service = cl.serviceIdentity(nick, member?.host.orEmpty())
            if (!service) {
                OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Message $nick") },
                    modifier = Modifier.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { send(e.isCtrlPressed); true } else false
                    }, keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { send(false) }))
                Row {
                    TextButton(enabled = draft.isNotBlank(), onClick = { send(false) }) { Text("Send") }
                    TextButton(onClick = { close(); shell.openMessenger(cl, cl.queryBuffer(nick)) }) { Text("Messenger") }
                }
                TextButton(onClick = { close(); shell.show(cl.queryBuffer(nick), cl) }) { Text("Open conversation") }
                if (network.isNotBlank()) TextButton(enabled = !busy, onClick = { request {
                    if (friend != null) hub.people.remove(friend).getOrThrow() else hub.people.add(network, nick).getOrThrow()
                } }) { Text(if (friend == null) "Add friend" else "Remove friend") }
                if (!friend?.account.isNullOrBlank() && cl.presence(nick) == false && cl.services?.trusted("memoserv") != null &&
                    cl.lockDecision(nick) == IrcLockDecision.OFF) TextButton(onClick = { memo = true }) { Text("Offline · Write a plaintext memo…") }
                if (cl.canContact(channel, nick)) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        for (kind in listOf("PING", "TIME", "VERSION")) TextButton(onClick = { cl.requestCtcp(channel, nick, kind); close() }) { Text(kind) }
                        if (channel.kind == IrcBufferKind.CHANNEL) TextButton(onClick = {
                            if (cl.canContact(channel, nick)) cl.sendInput("/slap $nick", channel); close()
                        }) { Text("Slap!") }
                    }
                }
                if (channel.kind == IrcBufferKind.CHANNEL) TextButton(onClick = {
                    close(); shell.requestComposer(ComposerRequest.Mention(nick))
                }) { Text("Mention") }
                ReaderControl(shell, cl, channel, nick)
            }
            OutlinedTextField(mask, { mask = it }, label = { Text("Ignore mask") }, singleLine = true)
            TextButton(onClick = { request {
                val before = block.masks.value
                block.changeMask(mask, remove = false)
                val added = block.masks.value - before.toSet()
                message = "Ignored ${added.joinToString()}"
            } }, enabled = !busy) { Text("Ignore") }
            if (mask in block.masks.value) TextButton(enabled = !busy, onClick = { request {
                block.changeMask(mask, remove = true); message = "Unignored $mask"
            } }) { Text("Undo ignore") }
        }
        TextButton(onClick = { close(); shell.navigation.whois(cl, nick) }) { Text("Whois") }
        TextButton(onClick = { close(); shell.navigation.findSender?.invoke(cl, channel, nick) }) { Text("Find messages from this person") }
        TextButton(onClick = { copyText(context, "Nickname", nick) }) { Text("Copy nick") }
        if (shell.fiberServer(cl)) FiberEye(shell, cl, nick)
    }
}

private fun hasPersonCardScope(client: IrcClient, channel: IrcBuffer, member: IrcMember): Boolean =
    client.settings.viaBouncer && client.settings.networkId.isNotBlank() && client.connectionEpoch > 0 &&
        client.activeChannel(channel) && channel.namesComplete && channel.whoComplete &&
        !member.nick.equals(client.nick, ignoreCase = true) && channel.member(client.nick) != null &&
        member.user.isNotBlank() && member.host.isNotBlank()

internal class PersonCardPeerScope(
    private val client: IrcClient,
    private val channel: IrcBuffer,
    private val member: IrcMember,
) {
    private val epoch = client.connectionEpoch

    // A PART/rejoin with byte-identical member fields still replaces the member object.
    fun isCurrent(): Boolean = client.connectionEpoch == epoch && hasPersonCardScope(client, channel, member) &&
        channel.member(member.nick) === member
}

private class PersonCardPeerEvidence(val scope: PersonCardPeerScope, val expiry: Long)

@Composable
private fun PersonCardClientLabel(manager: IrcSessionManager, client: IrcClient, channel: IrcBuffer, nick: String) {
    val service = manager.e2ee ?: return
    val state by service.state.collectAsState()
    val running = state as? E2eeServiceState.Running ?: return
    manager.revision.collectAsState().value
    val member = channel.member(nick) ?: return
    if (client !in manager.clients.value || !hasPersonCardScope(client, channel, member)) return

    val epoch = client.connectionEpoch
    key(service, running.generation, client, epoch, channel, nick) {
        var evidence by remember { mutableStateOf<PersonCardPeerEvidence?>(null) }
        LaunchedEffect(running, member) {
            val scope = PersonCardPeerScope(client, channel, member)
            fun current() = client.connectionEpoch == epoch && client in manager.clients.value && scope.isCurrent() &&
                (service.state.value as? E2eeServiceState.Running)?.generation == running.generation
            val expiry = if (current()) service.peerClientExpiry(running.generation, client.settings.networkId, channel.name, member) else null
            evidence = if (expiry != null && expiry > System.currentTimeMillis() && current()) {
                PersonCardPeerEvidence(scope, expiry)
            } else null
        }

        val proof = evidence
        if (proof != null && proof.scope.isCurrent() && proof.expiry > System.currentTimeMillis()) {
            LaunchedEffect(proof.expiry) {
                delay(proof.expiry - System.currentTimeMillis())
                if (evidence?.expiry == proof.expiry) evidence = null
            }
            Text("Using IRC Fiber", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

internal fun JsonObject.valueText(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.flagged(name: String) = get(name) == JsonPrimitive(true)
internal fun JsonObject.children(name: String) = (get(name) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

@Composable
private fun FiberEye(shell: ShellController, client: IrcClient, nick: String) {
    val api = shell.api
    val context = LocalContext.current
    var admin by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var request by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    suspend fun authorized() = shell.fiberServer(client) && client in shell.clients &&
        (api.getJson("api/me/services-access").getOrNull() as? JsonObject)?.flagged("isAdmin") == true
    LaunchedEffect(nick) { admin = authorized() }
    if (!admin) return
    TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide FiberEye" else "FiberEye · Intel") }
    if (!visible) return
    LaunchedEffect(request) {
        data = null; error = ""
        if (!authorized()) { admin = false; return@LaunchedEffect }
        data = (api.getJson("api/admin/fibereye/who", mapOf("nick" to nick)).getOrNull() as? JsonObject)?.get("data") as? JsonObject
        if (data == null) error = "No current session, or lookup failed."
    }
    if (error.isNotEmpty()) { Text(error); TextButton(onClick = { request++ }) { Text("Retry") } }
    val who = data
    if (who == null) {
        if (error.isEmpty()) Text("Loading…")
        return
    }
    val ip = (who["address"] as? JsonObject)?.valueText("ip").orEmpty()
    val intel = who["intel"] as? JsonObject
    val org = (intel?.get("network") as? JsonObject)?.valueText("org").orEmpty()
    Text("$ip · $org · ${intel?.valueText("hostname").orEmpty()}")
    intel?.children("flags")?.forEach { Text(it.valueText("label") + if (it.flagged("confirmed")) "" else "?") }
    if (ip.isNotBlank()) {
        TextButton(onClick = { copyText(context, "IP", ip) }) { Text("Copy IP") }
        TextButton(onClick = { LinkOpener.open(context, "${api.baseUrl.trimEnd('/')}/admin#/fibereye/ip/${android.net.Uri.encode(ip)}", true) }) { Text("Open in FiberEye") }
    }
    val ban = (who["enforcement"] as? JsonObject)?.get("ban") as? JsonObject ?: return
    val id = ban.valueText("id")
    if (id.isBlank() || ban.valueText("state") != "active") return
    TextButton(enabled = !pending, onClick = { confirm = true }) { Text("Release ban…") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Release ban for $nick?") },
        text = { Text("${ban.valueText("mask")} · ${ban.valueText("rule")}") }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = {
            confirm = false; pending = true
            scope.launch {
                if (!authorized()) admin = false else api.request("POST", listOf("api", "admin", "fibereye", "bans", "release"),
                    body = buildJsonObject { put("banId", id) }, headers = mapOf("X-Requested-With" to "fetch"))
                    .fold({ request++ }, { error = "Release unconfirmed. Refresh to review the ban." })
                pending = false
            }
        }) { Text("Release") } })
}
