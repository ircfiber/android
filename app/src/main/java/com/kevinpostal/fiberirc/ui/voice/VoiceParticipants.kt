package com.kevinpostal.fiberirc.ui.voice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceParticipant
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.humans
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.settings.Chevron
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.shell.VoiceModeration
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

/** `VoiceParticipantsListViewController`: who is in the room and what their microphone is doing. */
@Composable
internal fun VoiceParticipantsScreen(owner: VoiceRoomOwner, roomId: String, onOpen: (VoiceParticipant) -> Unit, onBack: () -> Unit,
                                     client: com.kevinpostal.fiberirc.data.irc.IrcClient?, baseUrl: String) {
    BackHandler(onBack = onBack)
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val room = state.snapshot?.rooms?.firstOrNull { it.id == roomId }
    val people = room?.participants.orEmpty()
    val messages = voiceMessaging(owner, roomId, client)
    Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
        NavBar(stringResource(R.string.voice_participants), leading = { NavBackButton(onBack) })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = LocalBottomBarInset.current)) {
            messages?.error?.let { error -> item { Text(error, color = c.error) } }
            if (people.isEmpty()) {
                item { SettingsRow(stringResource(R.string.voice_no_participants), Modifier.background(c.groupedCell)) }
            }
            items(people, key = { it.sessionId }) { person ->
                val speaking = person.sessionId in state.speakers
                val nick = messages?.nicks?.get(person.sessionId)
                val opens = person.accountId != owner.accountId && (!person.bot || room?.canModerate == true)
                Column(Modifier.background(c.groupedCell)) {
                    SettingsRow(
                        title = nick ?: (person.username + if (person.bot) " · Bot" else ""),
                        modifier = Modifier.testTag("voiceParticipant.${person.accountId}"),
                        subtitle = stringResource(
                            when {
                                person.serverMuted -> R.string.voice_server_muted
                                person.deafened -> R.string.voice_deafened
                                person.muted -> R.string.voice_muted_short
                                speaking -> R.string.voice_speaking_short
                                else -> R.string.voice_listening
                            },
                        ),
                        leading = {
                            Icon(
                                when {
                                    person.serverMuted || person.muted -> Icons.Outlined.MicOff
                                    speaking -> Icons.Outlined.GraphicEq
                                    else -> Icons.Outlined.Person
                                },
                                contentDescription = null,
                                tint = if (speaking) c.online else c.textSecondary,
                            )
                        },
                        onClick = if (opens) ({ onOpen(person) }) else null,
                        trailing = if (opens) ({ Chevron() }) else null,
                    )
                    if (nick != null && messages != null) {
                        LinkButton("Message $nick", enabled = messages.pending != person.sessionId) { messages.open?.invoke(person) }
                    }
                    Separator(start = Grid.margin)
                }
            }
            if (room != null && client != null) item { ChannelInvites(room, client, baseUrl, owner, messages?.nicks.orEmpty()) }
        }
    }
}

/** `VoiceParticipantVolumeViewController`: how loud one participant plays here, and moderating them. */
@Composable
internal fun VoiceParticipantScreen(owner: VoiceRoomOwner, roomId: String, person: VoiceParticipant, onBack: () -> Unit,
                                    client: com.kevinpostal.fiberirc.data.irc.IrcClient?) {
    val state by owner.state.collectAsState()
    val session = state.session
    val current = state.snapshot?.rooms?.firstOrNull { it.id == roomId }?.participants?.firstOrNull {
        it.sessionId == person.sessionId && it.accountId == person.accountId && it.bot == person.bot
    }
    if (current == null || current.accountId == owner.accountId) {
        VoicePage(person.username, onBack) { Text("No longer in this room.") }
        return
    }
    val messages = voiceMessaging(owner, roomId, client)
    val nick = messages?.nicks?.get(person.sessionId)
    var moderating by remember { mutableStateOf(false) }
    VoicePage(nick ?: person.username, onBack) {
        messages?.error?.let { Text(it, color = LocalFiberIrcColors.current.error) }
        if (nick != null && messages != null) LinkButton("Message $nick", enabled = messages.pending != person.sessionId) {
            messages.open?.invoke(person)
        }
        if (!person.bot && session?.ownedByThisClient == true && session.roomId == roomId && state.phase == "connected" && person.sessionId != session.id) {
            val muted = person.accountId in state.media.mutedAccounts
            LinkButton(if (muted) "Unmute for me" else "Mute for me") {
                val set = state.media.mutedAccounts
                owner.updateMedia(state.media.copy(mutedAccounts = if (muted) set - person.accountId else set + person.accountId))
            }
            val gain = state.participantVolumes[person.accountId] ?: 1f
            val description = stringResource(R.string.voice_participant_volume)
            Text("${(gain * 100).roundToInt()}%", color = LocalFiberIrcColors.current.textPrimary, style = MaterialTheme.typography.bodyLarge)
            Slider(
                value = gain,
                onValueChange = { owner.setParticipantVolume(person.accountId, it) },
                valueRange = 0f..2f,
                modifier = Modifier.fillMaxWidth().testTag("voiceParticipantVolume").semantics { contentDescription = description },
            )
            LinkButton(stringResource(R.string.voice_reset_volume)) { owner.resetParticipantVolume(person.accountId) }
        }
        if (state.snapshot?.rooms?.firstOrNull { it.id == roomId }?.canModerate == true) {
            LinkButton(stringResource(R.string.voice_moderate)) { moderating = true }
        }
    }
    if (moderating) VoiceModeration(owner, roomId, person.accountId, person.username, onDismiss = { moderating = false })
}
