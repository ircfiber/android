package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub's tab roots. Home is the server strip over the channel list; Voice lists the rooms (a tap
 * shows the room screen on the Voice tab's back stack). Every row taps through the same
 * preview-then-open flow ([onRowTap] previews, tapping the preview opens the thread).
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

