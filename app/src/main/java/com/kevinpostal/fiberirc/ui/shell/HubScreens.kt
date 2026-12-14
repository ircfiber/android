package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub's tab roots. Home is the server strip over the channel list; DMs and Activity are flat unread
 * feeds; Voice lists the rooms (a tap shows the room screen on the Voice tab's back stack). Every row taps
 * through the same preview-then-open flow ([onRowTap] previews, tapping the preview opens the thread).
 */
@Composable
fun HubHomeTab(
    controller: ShellController,
    stores: AccountStores,
    router: HubRouter,
    preview: BufferKey?,
    shown: BufferKey?,
    onRowTap: (IrcClient, IrcBuffer) -> Unit,
    pending: Map<BufferKey, PendingCounts>,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ServerStrip(
            controller = controller,
            stores = stores,
            selectedNetwork = router.selectedNetwork,
            onSelectNetwork = router::selectNetwork,
            pending = pending,
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ChannelList(
                controller = controller,
                stores = stores,
                selectedNetwork = router.selectedNetwork,
                previewKey = preview,
                selectedKey = preview ?: shown,
                onRowTap = onRowTap,
            )
        }
    }
}

/**
 * The People tab (Phase 4 minimal): one row per [DirectoryRow] with a presence dot and the last line.
 * Phase 5 expands it to filters, the person screen and add-friend.
 */
@Composable
fun HubPeopleTab(
    people: com.kevinpostal.fiberirc.data.people.PeopleStore,
    calls: com.kevinpostal.fiberirc.data.calls.CallCenter,
    clients: List<IrcClient>,
    queryBadges: Map<String, Int>,
    onOpenQuery: (IrcClient, IrcBuffer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val friends by people.friends.collectAsState()
    val recentCalls by calls.recent.collectAsState()

    val rows = remember(friends, recentCalls, clients, queryBadges) {
        com.kevinpostal.fiberirc.data.people.buildDirectory(
            people.directoryInput(calls = recentCalls, queryBadges = queryBadges),
        )
    }
    // Reachability for every directory member: on appear, every 60 s while visible, and the store
    // debounces member-set churn to 1 s.
    LaunchedEffect(rows) {
        people.refreshAvailability(rows.flatMap { row ->
            row.members.map {
                com.kevinpostal.fiberirc.data.people.ContactRef(it.net.networkId, it.nick)
            }
        })
    }
    LaunchedEffect(people) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            people.refreshAvailability(rows.flatMap { row ->
                row.members.map {
                    com.kevinpostal.fiberirc.data.people.ContactRef(it.net.networkId, it.nick)
                }
            })
        }
    }
    if (rows.isEmpty()) {
        Box(modifier.fillMaxSize().testTag("peopleList"), contentAlignment = Alignment.Center) {
            Text(stringResource(com.kevinpostal.fiberirc.R.string.people_empty), color = c.textSecondary)
        }
        return
    }
    LazyColumn(modifier.fillMaxSize().testTag("peopleList")) {
        items(rows, key = { it.key }) { row ->
            val status = row.status
            Row(
                Modifier.fillMaxWidth().height(Grid.tapTarget)
                    .clickable {
                        val net = row.primary.net
                        clients.firstOrNull { it.settings.networkId == net.networkId }?.let { client ->
                            onOpenQuery(client, client.queryBuffer(row.primary.nick))
                        }
                    }
                    .padding(horizontal = Grid.margin)
                    .semantics { contentDescription = "${row.displayName} ${row.last?.let { last -> (last as? com.kevinpostal.fiberirc.data.people.DirectoryLast.Message)?.text.orEmpty() }.orEmpty()}" }
                    .testTag("person.${row.primary.net.networkId}.${row.primary.nick}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status != null) {
                    val dot = when (status.kind) {
                        com.kevinpostal.fiberirc.data.people.PresenceKind.ONLINE -> c.online
                        com.kevinpostal.fiberirc.data.people.PresenceKind.AWAY -> c.accent
                        com.kevinpostal.fiberirc.data.people.PresenceKind.OFFLINE -> c.textSecondary
                    }
                    Box(Modifier.padding(end = 8.dp).size(10.dp).background(dot, CircleShape))
                }
                Text(
                    row.displayName,
                    color = c.textPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                if (row.badge > 0) {
                    Text(
                        if (row.badge > 99) "99+" else row.badge.toString(),
                        color = c.error,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun HubActivityTab(
    controller: ShellController,
    stores: AccountStores,
    preview: BufferKey?,
    shown: BufferKey?,
    onRowTap: (IrcClient, IrcBuffer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = rememberActivity(controller, stores)
    HubBufferRows(
        controller = controller,
        stores = stores,
        rows = entries,
        preview = preview,
        shown = shown,
        onRowTap = onRowTap,
        emptyLabel = "You're all caught up",
        modifier = modifier,
    )
}

@Composable
fun HubVoiceTab(
    owner: VoiceRoomOwner,
    router: HubRouter,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val state by owner.state.collectAsState()
    // Rooms are account-scoped (the wire carries no per-server affinity), so every entry refreshes.
    LaunchedEffect(owner) { owner.refresh() }
    val rooms = com.kevinpostal.fiberirc.data.voice.listedVoiceRooms(state.snapshot?.rooms.orEmpty())
    val liveRoomId = state.session?.takeIf { it.ownedByThisClient }?.roomId
    Column(modifier.fillMaxSize()) {
        if (state.snapshot?.available == false) {
            Text("Voice is unavailable", color = c.error, modifier = Modifier.padding(horizontal = Grid.margin, vertical = 4.dp))
        } else {
            state.error?.let { Text(it, color = c.error, modifier = Modifier.padding(horizontal = Grid.margin, vertical = 4.dp)) }
        }
        if (rooms.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().testTag("voiceRoomList"), contentAlignment = Alignment.Center) {
                Text(if (state.pending) "Joining…" else "No voice rooms", color = c.textSecondary)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("voiceRoomList")) {
                items(rooms, key = { it.id }) { room ->
                    val subtitle = if (room.closed) {
                        "Closed"
                    } else {
                        room.participantCount?.let { "$it/${room.capacity}" } ?: "Locked"
                    }
                    val live = room.id == liveRoomId
                    Row(
                        Modifier.fillMaxWidth().height(Grid.tapTarget)
                            .clickable { router.push(HubRoute.Room(room.id)) }
                            .padding(horizontal = Grid.margin)
                            .semantics { contentDescription = "${room.name} $subtitle${if (live) " live" else ""}" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (live) {
                            Text("LIVE", color = c.online, modifier = Modifier.padding(end = 8.dp).testTag("voiceRoomLive"))
                        }
                        Text(room.name, color = c.textPrimary, modifier = Modifier.weight(1f))
                        Text(subtitle, color = c.textSecondary)
                    }
                }
            }
        }
    }
}

/** One flat-list entry: the buffer and, for Activity rows, the network that owns it. */
private data class HubListRow(val clientIndex: Int, val buffer: IrcBuffer, val networkName: String?)

/** Every visible conversation (query buffer), in network order. */
@Composable
private fun rememberConversations(controller: ShellController, stores: AccountStores): List<HubListRow> {
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    stores.bufferPrefs.values.collectAsState().value
    val archived by stores.archiveList.keys.collectAsState()
    return remember(controller, clients, archived) {
        clients.flatMapIndexed { i, cl ->
            cl.buffers.filter { it.kind == IrcBufferKind.QUERY && !stores.archiveList.isArchived(cl.settings.networkId, it.name) }
                .map { HubListRow(i, it, null) }
        }
    }
}

/**
 * The Activity feed (ports `unreadEntries`): channels with mentions, then conversations with badges,
 * mentions first. Archived rows stay quiet.
 */
@Composable
private fun rememberActivity(controller: ShellController, stores: AccountStores): List<HubListRow> {
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    stores.bufferPrefs.values.collectAsState().value
    val archived by stores.archiveList.keys.collectAsState()
    return remember(controller, clients, archived) {
        val mentions = ArrayList<HubListRow>()
        val dms = ArrayList<HubListRow>()
        clients.forEachIndexed { i, cl ->
            for (b in cl.buffers) {
                if (b.kind == IrcBufferKind.SERVER) continue
                if (stores.archiveList.isArchived(cl.settings.networkId, b.name)) continue
                // Web `showsUnreadCount`: the pref is on and the buffer is not muted.
                val showsUnread = controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, cl, b) &&
                    !controller.effective(BufferPrefsStore.Key.MUTE, cl, b)
                if (b.kind == IrcBufferKind.QUERY) {
                    if (HubBadges.bufferBadge(b.unreadCount, b.highlightCount, showsUnread) > 0) {
                        dms += HubListRow(i, b, cl.settings.networkName)
                    }
                } else if (b.highlightCount > 0) {
                    mentions += HubListRow(i, b, cl.settings.networkName)
                }
            }
        }
        mentions + dms
    }
}

@Composable
private fun HubBufferRows(
    controller: ShellController,
    stores: AccountStores,
    rows: List<HubListRow>,
    preview: BufferKey?,
    shown: BufferKey?,
    onRowTap: (IrcClient, IrcBuffer) -> Unit,
    emptyLabel: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val clients by controller.manager.clients.collectAsState()
    stores.bufferPrefs.values.collectAsState().value
    if (rows.isEmpty()) {
        Box(modifier.fillMaxSize().testTag("bufferList"), contentAlignment = Alignment.Center) {
            Text(emptyLabel, color = c.textSecondary)
        }
        return
    }
    LazyColumn(modifier.fillMaxSize().testTag("bufferList")) {
        items(rows, key = { row -> "${row.clientIndex}:${row.buffer.name}" }) { row ->
            val cl = clients.getOrNull(row.clientIndex) ?: return@items
            val b = row.buffer
            val key = BufferKey.of(cl, b)
            val unread = b.unreadCount > 0 && controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, cl, b)
            var menuOpen by remember { mutableStateOf(false) }
            Box {
                BufferCell(
                    content = RowContent(
                        text = if (row.networkName != null) "${b.name} · ${row.networkName}" else b.name,
                        icon = null,
                        minHeight = Grid.tapTarget,
                        textColor = if (unread) c.bufferUnreadText else c.bufferText,
                        bold = unread,
                        unreadBar = unread,
                        highlights = b.highlightCount,
                        selected = key == (preview ?: shown),
                        stateDescription = if (b.highlightCount > 0) "${b.highlightCount} mentions" else if (unread) "Unread" else null,
                    ),
                    onClick = { onRowTap(cl, b) },
                    onLongClick = { menuOpen = true },
                    onDisclosure = null,
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (menuOpen) {
                        RowMenu(controller, stores, clients, BufferRow.Buffer(row.clientIndex, b), info = { _ -> null }, dismiss = { menuOpen = false })
                    }
                }
            }
        }
    }
}
