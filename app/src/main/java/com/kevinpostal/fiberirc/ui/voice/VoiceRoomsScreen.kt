package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceVisibility
import com.kevinpostal.fiberirc.data.voice.listedVoiceRooms
import com.kevinpostal.fiberirc.data.voice.voiceRoomJoinBlockedReason
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.shell.VoiceAdministration
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The voice rooms directory (web `VoicePage` list + `VoiceHubStatus`): title, refresh, ＋ Create
 * room (only when `snapshot.canManage`), gear (audio settings), the status line, and rows showing
 * only `kind != CALL`. A row tap opens the room screen as a preview and never joins; Join/Move
 * joins directly with the existing replace-confirm.
 */
@Composable
fun VoiceRoomsScreen(
    owner: VoiceRoomOwner,
    onOpenRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by owner.state.collectAsState()
    LaunchedEffect(owner) { owner.refresh() }
    var managing by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    if (managing) {
        VoiceAdministration(owner, null, onBack = { managing = false })
        return
    }
    val c = LocalFiberIrcColors.current
    val rooms = listedVoiceRooms(state.snapshot?.rooms.orEmpty())
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.voice_rooms),
                style = MaterialTheme.typography.headlineMedium,
                color = c.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (state.snapshot?.canManage == true) {
                TextButton(onClick = { managing = true }, modifier = Modifier.testTag("voiceRoomsCreate")) {
                    Text(stringResource(R.string.voice_create_room))
                }
            }
            TextButton(onClick = { settingsOpen = true }, modifier = Modifier.testTag("voiceRoomsSettings")) {
                Text(stringResource(R.string.voice_audio_settings))
            }
            TextButton(onClick = owner::refresh, modifier = Modifier.testTag("voiceRoomsRefresh")) {
                Text(stringResource(R.string.voice_refresh))
            }
        }
        VoiceHubStatusLine(owner)
        if (rooms.isEmpty()) {
            Box(
                Modifier.weight(1f).fillMaxWidth().testTag("voiceRoomList"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (state.pending) stringResource(R.string.voice_joining)
                    else stringResource(R.string.voice_no_rooms),
                    color = c.textSecondary,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("voiceRoomList")) {
                items(rooms, key = { it.id }) { room ->
                    VoiceRoomRow(
                        room = room,
                        live = state.session?.takeIf { it.ownedByThisClient }?.roomId == room.id,
                        hasSession = state.session?.ownedByThisClient == true,
                        blocked = voiceRoomJoinBlockedReason(
                            state.snapshot, room.id, state.session, busy = state.pending),
                        pending = state.pending,
                        onOpen = { onOpenRoom(room.id) },
                        onJoin = { owner.perform { owner.join(room.id) } },
                        onMove = { previous -> owner.perform { owner.join(room.id, previous) } },
                        previousSession = state.session?.takeIf { it.ownedByThisClient }?.id,
                    )
                }
            }
        }
        if (state.pending) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.voice_pending),
                color = c.textSecondary,
                modifier = Modifier.padding(horizontal = Grid.margin, vertical = 4.dp),
            )
        }
    }
    if (settingsOpen) {
        AlertDialog(
            onDismissRequest = { settingsOpen = false },
            title = { Text(stringResource(R.string.voice_audio_settings)) },
            text = { VoiceSettingsContent(owner) },
            confirmButton = {
                TextButton(onClick = { settingsOpen = false }) {
                    Text(stringResource(R.string.voice_confirm))
                }
            },
        )
    }
}

/** The status line (web `VoiceHubStatus`): loading, disabled, unavailable, elsewhere, degraded, pending, error. */
@Composable
fun VoiceHubStatusLine(owner: VoiceRoomOwner, modifier: Modifier = Modifier) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val session = state.session
    val lines = ArrayList<Pair<String, Boolean>>()
    if (state.snapshot == null && state.error == null) lines += stringResource(R.string.voice_loading) to false
    if (state.snapshot?.enabled == false) lines += stringResource(R.string.voice_disabled) to false
    if (state.snapshot?.available == false) lines += stringResource(R.string.voice_unavailable) to true
    if (session != null && !session.ownedByThisClient) lines += stringResource(R.string.voice_elsewhere) to false
    if (state.phase == "reconnecting") lines += stringResource(R.string.voice_degraded) to false
    if (state.pending) lines += stringResource(R.string.voice_pending) to false
    state.error?.let { lines += it to true }
    if (lines.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp)) {
        lines.forEach { (text, alert) ->
            Text(text, color = if (alert) c.error else c.textSecondary)
        }
    }
}

internal fun voiceBlockedText(code: String?): Int? = when (code) {
    "disabled" -> R.string.voice_disabled
    "unavailable" -> R.string.voice_unavailable
    "missingRoom" -> R.string.voice_missing_room
    "closed" -> R.string.voice_closed
    "locked" -> R.string.voice_locked
    "full" -> R.string.voice_full
    "pending" -> R.string.voice_pending
    else -> null
}

@Composable
private fun VoiceRoomRow(
    room: VoiceRoom,
    live: Boolean,
    hasSession: Boolean,
    blocked: String?,
    pending: Boolean,
    onOpen: () -> Unit,
    onJoin: () -> Unit,
    onMove: (String) -> Unit,
    previousSession: String?,
) {
    val c = LocalFiberIrcColors.current
    var confirm by remember(room.id) { mutableStateOf(false) }
    val count = room.participantCount ?: room.participants?.size
    val subtitle = when {
        room.closed -> stringResource(R.string.voice_closed)
        count != null -> "$count/${room.capacity}"
        else -> stringResource(R.string.voice_locked)
    }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp)
            .testTag("hubVoiceRoom.${room.id}")
            .semantics { contentDescription = "${room.name} $subtitle" }
            .clickable(onClick = onOpen),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (room.visibility == VoiceVisibility.PRIVATE || room.joinPolicy.name == "RESTRICTED") "🔒 " else "") + room.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (room.closed) Text(stringResource(R.string.voice_closed), color = c.textSecondary)
                else if (count != null && count >= room.capacity) Text(
                    stringResource(R.string.voice_full), color = c.textSecondary)
                if (live) Text(
                    stringResource(R.string.voice_connected),
                    color = c.online,
                    modifier = Modifier.padding(start = 8.dp).testTag("voiceRoomLive"),
                )
            }
            if (room.description.isNotEmpty()) Text(room.description, color = c.textSecondary)
            val faces = room.participants.orEmpty()
            if (faces.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    faces.take(5).forEach { p ->
                        LetterAvatar(
                            nick = p.username,
                            size = 28.dp,
                            modifier = Modifier.clip(CircleShape),
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    if (faces.size > 5) Text(
                        "+${faces.size - 5}",
                        color = c.textSecondary,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    count?.let { Text("$it/${room.capacity}", color = c.textSecondary) }
                }
            } else {
                count?.let { Text("$it/${room.capacity}", color = c.textSecondary) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val blockedRes = voiceBlockedText(if (live) null else blocked)
                blockedRes?.let {
                    Text(
                        stringResource(it),
                        color = c.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                } ?: Spacer(Modifier.weight(1f))
                when {
                    live -> TextButton(onClick = onOpen) {
                        Text(stringResource(R.string.voice_connected))
                    }
                    blocked == null && !pending -> if (hasSession) {
                        TextButton(onClick = {
                            if (previousSession != null) confirm = true else onJoin()
                        }, modifier = Modifier.testTag("voiceJoinButton")) { Text(stringResource(R.string.voice_move)) }
                    } else {
                        TextButton(onClick = onJoin, modifier = Modifier.testTag("voiceJoinButton")) { Text(stringResource(R.string.voice_join)) }
                    }
                    else -> TextButton(onClick = onJoin, enabled = false, modifier = Modifier.testTag("voiceJoinButton")) {
                        Text(stringResource(if (hasSession) R.string.voice_move else R.string.voice_join))
                    }
                }
            }
        }
    }
    if (confirm) {
        val previous = previousSession ?: return
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.voice_replace)) },
            text = { Text(stringResource(R.string.voice_replace_warning)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; onMove(previous) }) {
                    Text(stringResource(R.string.voice_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text(stringResource(R.string.voice_cancel))
                }
            },
        )
    }
}
