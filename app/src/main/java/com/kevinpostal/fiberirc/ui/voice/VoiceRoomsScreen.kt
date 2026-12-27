package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.humanCount
import com.kevinpostal.fiberirc.data.voice.humans
import com.kevinpostal.fiberirc.data.voice.listedVoiceRooms
import com.kevinpostal.fiberirc.data.voice.seatCapacity
import com.kevinpostal.fiberirc.data.voice.voiceRoomJoinBlockedReason
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavButtonGroup
import com.kevinpostal.fiberirc.ui.components.NavGroupButton
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.shell.VoiceAdminPage
import com.kevinpostal.fiberirc.ui.shell.VoiceAdministration
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The voice rooms directory (`HubVoiceViewController`): the status line over a row per room, with audio preferences,
 * Create (for managers) and refresh in the bar. A row opens its room without joining; its button joins or moves here.
 */
@Composable
fun VoiceRoomsScreen(
    owner: VoiceRoomOwner,
    onOpenRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by owner.state.collectAsState()
    LaunchedEffect(owner) { owner.refresh() }
    var creating by remember { mutableStateOf(false) }
    var preferences by remember { mutableStateOf(false) }
    if (creating) return VoiceAdministration(owner, VoiceAdminPage.Editor(null), onBack = { creating = false })
    if (preferences) return VoiceAudioPreferencesScreen(owner, onBack = { preferences = false })
    val c = LocalFiberIrcColors.current
    val rooms = listedVoiceRooms(state.snapshot?.rooms.orEmpty())
    Column(modifier.fillMaxSize().background(c.background)) {
        NavBar(
            title = stringResource(R.string.voice_rooms),
            trailing = {
                NavButtonGroup {
                    NavGroupButton(
                        Icons.Outlined.Settings,
                        stringResource(R.string.voice_audio_settings),
                        onClick = { preferences = true },
                        modifier = Modifier.testTag("voiceRoomsSettings"),
                    )
                    if (state.snapshot?.canManage == true) {
                        NavGroupButton(
                            Icons.Outlined.Add,
                            stringResource(R.string.voice_create_room),
                            onClick = { creating = true },
                            modifier = Modifier.testTag("voiceRoomsCreate"),
                        )
                    }
                    NavGroupButton(
                        Icons.Outlined.Refresh,
                        stringResource(R.string.voice_refresh),
                        onClick = owner::refresh,
                        modifier = Modifier.testTag("voiceRoomsRefresh"),
                    )
                }
            },
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("voiceRoomList"),
            contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
        ) {
            item(key = "status") { VoiceHubStatusLine(owner, Modifier.padding(horizontal = Grid.margin, vertical = Grid.gutter)) }
            if (rooms.isEmpty() && state.snapshot?.available == true) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.voice_no_rooms),
                        color = c.textPrimary,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = Grid.margin, vertical = 10.dp),
                    )
                }
            }
            items(rooms, key = { it.id }) { room ->
                VoiceRoomRow(owner, room, onOpen = { onOpenRoom(room.id) })
                Separator(start = 20.dp, end = Grid.margin)
            }
        }
    }
}

/** What voice is up to (`statusText`): loading, off, unavailable, active elsewhere, degraded, busy, or its last error. */
@Composable
fun VoiceHubStatusLine(owner: VoiceRoomOwner, modifier: Modifier = Modifier) {
    val state by owner.state.collectAsState()
    val snapshot = state.snapshot
    val lines = buildList {
        when {
            snapshot == null -> if (state.error == null) add(stringResource(R.string.voice_loading))
            !snapshot.enabled -> add(stringResource(R.string.voice_disabled))
            !snapshot.available -> add(stringResource(R.string.voice_unavailable))
        }
        if (state.session?.ownedByThisClient == false) add(stringResource(R.string.voice_elsewhere))
        if (state.phase == "reconnecting") add(stringResource(R.string.voice_degraded))
        if (state.pending || state.moderationPending) add(stringResource(R.string.voice_pending))
        state.error?.let(::add)
    }
    if (lines.isEmpty()) return
    Text(
        lines.joinToString("\n"),
        color = LocalFiberIrcColors.current.textSecondary,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

internal fun voiceBlockedText(code: String?): Int? = when (code) {
    "disabled" -> R.string.voice_disabled
    "unavailable" -> R.string.voice_unavailable
    "missingRoom" -> R.string.voice_missing_room
    "closed" -> R.string.voice_blocked_closed
    "locked" -> R.string.voice_blocked_restricted
    "full" -> R.string.voice_blocked_full
    "pending" -> R.string.voice_pending
    else -> null
}

/** One room (`HubVoiceRoomCell`): its name, `description · people/capacity`, up to five faces, and Join, Move or Connected. */
@Composable
private fun VoiceRoomRow(owner: VoiceRoomOwner, room: VoiceRoom, onOpen: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val state by owner.state.collectAsState()
    val count = room.humanCount()
    val seats = room.seatCapacity()
    val detail = listOfNotNull(
        if (room.closed) stringResource(R.string.voice_closed) else null,
        if (count != null && count >= seats) stringResource(R.string.voice_full) else null,
        room.description.ifEmpty { null },
        if (count == null) stringResource(R.string.voice_restricted) else "$count/$seats",
    ).joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.groupedCell)
            .clickable(onClick = onOpen)
            .padding(start = Grid.margin, end = Grid.gutter, top = 10.dp, bottom = 10.dp)
            .testTag("hubVoiceRoom.${room.id}")
            .semantics { contentDescription = "${room.name} $detail" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Grid.unit)) {
            Text((if (room.canJoin) "" else "🔒 ") + room.name, color = c.textPrimary, style = MaterialTheme.typography.bodyLarge)
            Text(detail, color = c.textSecondary, style = MaterialTheme.typography.bodyMedium)
            room.participants.orEmpty().forEach { person ->
                val status = listOfNotNull(person.username, if (person.bot) "Bot" else person.role.name.lowercase(),
                    when {
                        person.serverMuted -> "Server muted"
                        person.deafened -> "Deafened"
                        person.muted -> "Muted"
                        person.sessionId in state.speakers -> "Speaking"
                        else -> "Listening"
                    }, state.quality[person.sessionId], "Camera".takeIf { person.camera }, "LIVE".takeIf { person.screenShare })
                Text(status.joinToString(" · "), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
            val faces = room.humans()
            if (faces.isNotEmpty()) {
                Box(Modifier.height(28.dp), contentAlignment = Alignment.CenterStart) {
                    faces.take(5).forEachIndexed { i, p -> LetterAvatar(p.username, 28.dp, Modifier.offset(x = (i * 20).dp), shape = CircleShape) }
                    if (faces.size > 5) {
                        Text("+${faces.size - 5}", color = c.textSecondary, style = MaterialTheme.typography.labelMedium, modifier = Modifier.offset(x = 112.dp))
                    }
                }
            }
        }
        val session = state.session
        if (session?.ownedByThisClient == true && session.roomId == room.id) {
            TextButton(onClick = onOpen, modifier = Modifier.testTag("voiceRoomLive")) { Text(stringResource(R.string.voice_connected)) }
        } else {
            val blocked = voiceRoomJoinBlockedReason(state.snapshot, room.id, session, busy = state.pending)
            VoiceJoin(owner, room.id) { join ->
                TextButton(onClick = join, enabled = blocked == null, modifier = Modifier.testTag("voiceJoinButton")) {
                    Text(stringResource(if (session == null) R.string.voice_join_short else R.string.voice_move))
                }
            }
        }
    }
}
