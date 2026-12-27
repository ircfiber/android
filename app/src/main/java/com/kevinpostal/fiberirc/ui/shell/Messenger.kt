package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.irc.*
import androidx.activity.compose.BackHandler
import com.kevinpostal.fiberirc.data.people.*
import com.kevinpostal.fiberirc.data.prefs.*
import com.kevinpostal.fiberirc.ui.people.friendForMember
import com.kevinpostal.fiberirc.ui.people.rememberDirectoryRows
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import kotlinx.coroutines.delay

internal class HubPeople(val shell: ShellController, val people: PeopleStore, val calls: com.kevinpostal.fiberirc.data.calls.CallCenter,
    val router: HubRouter, val stores: AccountStores, val toasts: HubToasts)
internal val LocalHubPeople = staticCompositionLocalOf<HubPeople?> { null }

@Composable
internal fun ChatExtras(controller: ShellController, shown: ShownBuffer) {
    val hub = LocalHubPeople.current ?: return
    val (client, buffer) = shown.client to shown.buffer
    val scope = rememberCoroutineScope()
    val block = hub.stores.blockList
    val masks by block.masks.collectAsState()
    val friends by hub.people.friends.collectAsState()
    controller.manager.revision.collectAsState().value
    if (buffer.kind == IrcBufferKind.QUERY && masks.isNotEmpty() && block.isBlocked(buffer.name)) {
        var confirm by remember(buffer, masks) { mutableStateOf(false) }
        val removed = remember(buffer, masks) {
            masks.filter { BlockListStore.nickPattern(it)?.let { pattern -> BlockListStore.glob(pattern, buffer.name) } == true }
        }
        fun restore() {
            confirm = false
            scope.launch {
                try {
                    block.updateMasks(removed, emptyList())
                    hub.toasts.showUndo(scope, "Unignored ${buffer.name}", "Undo") {
                        runCatching { block.updateMasks(emptyList(), removed) }.onFailure { controller.showError("Couldn't undo change", it) }
                    }
                } catch (e: Exception) { controller.showError("Couldn't update ignores", e) }
            }
        }
        TextButton(onClick = {
            if (removed.any { !BlockListStore.nickPattern(it).equals(buffer.name, true) }) confirm = true else restore()
        }) { Text("Ignoring ${buffer.name} · Unignore") }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Remove shared ignore masks?") },
            text = { Text("Other people may also be unignored: ${removed.joinToString()}") },
            confirmButton = { TextButton(onClick = ::restore) { Text("Remove masks") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
    }
    if (controller.messenger == null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        val online = friends.count { f -> controller.manager.client(f.networkId)?.presence(f.nick) == true && !block.isBlocked(f.nick) }
        TextButton(onClick = { controller.friendsOpen = true }) { Text("Friends · $online online") }
        val chips = controller.hub.chips
        val arriving = controller.arrival?.string
        (if (arriving == null || arriving in chips) chips else listOf(arriving) + chips).forEach { raw ->
            val key = BufferKey.parse(raw) ?: return@forEach
            val cl = routeClient(controller.clients, key.network) ?: return@forEach
            if (block.isBlocked(key.buffer) || raw.lowercase() in controller.hub.hidden) return@forEach
            TextButton(onClick = { controller.openMessenger(cl, cl.queryBuffer(key.buffer)) }) {
                val count = cl.buffer(key.buffer)?.unreadCount ?: 0
                Text("${key.buffer} · ${cl.settings.networkName}" + if (count > 0) " · $count" else "")
            }
        }
    }
}

@Composable
internal fun FriendsSheet(hub: HubPeople) {
    val shell = hub.shell
    val revision by shell.manager.revision.collectAsState()
    val clients by shell.manager.clients.collectAsState()
    val rows = rememberDirectoryRows(hub.people, hub.calls, clients, revision, emptyMap())
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(shell.current?.client) }
    var offset by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    val client = selected?.takeIf { it in clients } ?: clients.firstOrNull()
    val nick = query.trim()
    fun allowed(c: IrcClient, name: String) = IrcClient.isValidNick(name) && !name.equals("MemoServ", true) &&
        !name.equals(c.nick, true) && !hub.stores.blockList.isBlocked(name) && BufferKey(stripKey(c), name).string.lowercase() !in shell.hub.hidden
    fun launchChat(c: IrcClient, name: String) { shell.openMessenger(c, c.queryBuffer(name)) }
    HubDialog("Friends & DMs", { shell.friendsOpen = false }) {
        OutlinedTextField(query, { query = it; error = ""; offset = 0 }, singleLine = true, label = { Text("Find or message any nick") })
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            clients.forEach { c -> FilterChip(c == client, { selected = c }, { Text(c.settings.networkName) }) }
        }
        if (nick.isNotEmpty() && client != null) {
            fun valid(): Boolean {
                error = when {
                    client.state != IrcState.CONNECTED -> "Connect this network first."
                    !allowed(client, nick) -> "Choose a valid, visible nickname that isn't ignored."
                    else -> ""
                }
                return error.isEmpty()
            }
            Row {
                TextButton(onClick = { if (valid()) launchChat(client, nick) }) { Text("Message") }
                TextButton(onClick = { if (valid()) scope.launch {
                    hub.people.add(client.settings.networkId, nick).fold({ query = "" }, { error = it.message ?: "Couldn't add friend" })
                } }) { Text("Add friend") }
            }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        val hits = rows.filter { row -> row.members.any { it.nick.contains(nick, true) } }
        @Composable fun person(row: DirectoryRow) {
            val member = row.primary
            val cl = routeClient(clients, member.net.networkId) ?: return
            if (!allowed(cl, member.nick)) return
            Row {
                TextButton(onClick = { launchChat(cl, member.nick) }, Modifier.weight(1f)) { Text("${member.nick} · ${member.net.name}") }
                TextButton(onClick = { shell.profile = BufferKey(stripKey(cl), member.nick); shell.friendsOpen = false }) { Text("About") }
            }
        }
        val recent = hits.filter { it.last != null }.sortedByDescending { it.last?.time }
        if (recent.isNotEmpty()) {
            Text("Recent chats", style = MaterialTheme.typography.titleMedium)
            recent.drop(offset).take(5).forEach { person(it) }
            Row {
                TextButton(enabled = offset > 0, onClick = { offset = (offset - 5).coerceAtLeast(0) }) { Text("Newer") }
                TextButton(enabled = offset + 5 < recent.size, onClick = { offset += 5 }) { Text("Older") }
            }
        }
        hits.filter { it.isFriend }.groupBy { it.status?.kind ?: PresenceKind.OFFLINE }.toSortedMap().forEach { (kind, group) ->
            Text(kind.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
            group.forEach { person(it) }
        }
        shell.navigation.messengerSettings?.let { settings -> TextButton(onClick = { shell.friendsOpen = false; settings() }) { Text("Messenger settings") } }
        TextButton(onClick = { shell.friendsOpen = false; hub.router.select(HubTab.PEOPLE); hub.router.popToRoot() }) { Text("All people") }
    }
}

@Composable
internal fun MessengerPane(hub: HubPeople, key: BufferKey, content: @Composable (List<ContactRef>) -> Unit) {
    val shell = hub.shell
    val cl = routeClient(shell.clients, key.network)
    val b = cl?.buffer(key.buffer)
    if (cl == null || b == null || b.kind != IrcBufferKind.QUERY) {
        LaunchedEffect(key) { shell.messenger = null }; return
    }
    val contacts by hub.people.contacts.collectAsState()
    val person = contacts.firstOrNull { it.networkId == key.network && it.nick.equals(key.buffer, true) }?.personId
    val linked = if (person.isNullOrBlank()) emptyList() else contacts.filter { it.personId == person }.map { ContactRef(it.networkId, it.nick) }
    BackHandler { if (shell.thread != null) shell.closeThread() else shell.messenger = null }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { shell.profile = key }) { Text("${b.name} · About") }
            TextButton(onClick = { shell.messenger = null }) { Text("Minimize") }
            TextButton(onClick = { shell.messenger = null; shell.show(b, cl) }) { Text("Expand") }
            TextButton(onClick = { shell.hub.retain(shell.hub.chips - key.string); shell.messenger = null }) { Text("Close") }
        }
        if (linked.size > 1) Row(Modifier.horizontalScroll(rememberScrollState())) {
            linked.forEach { member -> shell.manager.client(member.networkId)?.let { other ->
                FilterChip(other == cl && member.nick.equals(b.name, true), { shell.openMessenger(other, other.queryBuffer(member.nick)) },
                    { Text("${member.nick} · ${other.settings.networkName}") })
            } }
        }
        if (shell.current?.buffer === b) content(linked)
    }
}

@Composable
internal fun NoticeCard(shell: ShellController) {
    val notice = shell.notice ?: return
    val (client, buffer, id) = notice
    LaunchedEffect(id) { delay(15000); if (shell.notice == notice) shell.notice = null }
    shell.manager.revision.collectAsState().value
    val line = buffer.lines.lastOrNull { it.id == id } ?: return
    if (line.redacted || line.text.isBlank() || client !in shell.clients || client.buffer(buffer.name) !== buffer) return
    Surface(shadowElevation = 8.dp, modifier = Modifier.statusBarsPadding().padding(12.dp).fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Notice from ${buffer.name}", style = MaterialTheme.typography.titleSmall)
            Text(IrcFormatting.strip(line.text), maxLines = 4)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { shell.notice = null; shell.show(buffer, client) }) { Text("Open chat") }
                Regex("[#&][^ ,:;\\s]+").findAll(line.text).map { it.value }.distinct().take(5).forEach { channel ->
                    TextButton(onClick = { shell.notice = null; shell.open(BufferLink.Join(client.settings.networkId, channel)) }) { Text(channel) }
                }
                TextButton(onClick = { shell.notice = null }) { Text("Dismiss") }
            }
        }
    }
}
