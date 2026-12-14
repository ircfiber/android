package com.kevinpostal.fiberirc.ui.shell

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.*
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

val LocalVoiceOverlay = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** The only permission bridge. Join and room selection never invoke this launcher. */
@Composable
fun VoicePermissionHost(owner: VoiceRoomOwner) {
    var pending by remember(owner) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        pending?.complete(allowed); pending = null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        owner.requestMicrophone = {
            val answer = CompletableDeferred<Boolean>(); pending = answer
            launcher.launch(Manifest.permission.RECORD_AUDIO)
            try {
                val allowed = answer.await()
                // The OS result can precede ON_RESUME. Never qualify a microphone while still backgrounded.
                if (allowed) withTimeoutOrNull(2_000) {
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                }
                allowed
            } finally { if (pending === answer) pending = null }
        }
        owner.setVisible(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) owner.setVisible(true)
            if (event == Lifecycle.Event.ON_PAUSE) owner.setVisible(false)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); owner.setVisible(false); owner.requestMicrophone = null; pending?.cancel(); pending = null }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceDock(
    owner: VoiceRoomOwner,
    open: () -> Unit,
    calls: com.kevinpostal.fiberirc.data.calls.CallCenter? = null,
    /** Phase 7 wires publishing; the button hides when the room forbids camera. */
    onCameraToggle: (() -> Unit)? = null,
) {
    val state by owner.state.collectAsState()
    val session = state.session?.takeIf { it.ownedByThisClient }
    if (session == null && !state.pending) return
    val room = state.snapshot?.rooms?.firstOrNull { it.id == session?.roomId }
    val inCallRoom = room?.kind == VoiceRoomKind.CALL
    val callNick = if (inCallRoom) calls?.active?.value?.takeIf { it.roomId == session?.roomId }?.nick else null
    val c = LocalFiberIrcColors.current
    Surface(color = c.groupedCell, tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
            TextButton(onClick = open, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(if (session == null) stringResource(R.string.voice_pending) else "${callNick?.let { stringResource(R.string.voice_on_call_with, it) } ?: (room?.name ?: stringResource(R.string.voice_audio))} · ${state.phase} · ${stringResource(if (state.muted) R.string.voice_muted else R.string.voice_speaking)}")
            }
            if (session?.serverMuted == true) Text(stringResource(R.string.voice_server_muted), color = c.textSecondary)
            state.error?.let { Text(it, color = c.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            if (session != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { owner.perform { owner.setMuted(!state.muted) } }, enabled = voiceUnmuteAllowed(state.muted, state.phase == "connected", state.deafened, session.serverMuted, session.canSpeak)) {
                    Text(stringResource(if (state.muted) R.string.voice_unmute else R.string.voice_mute))
                }
                if (room?.cameraAllowed == true) {
                    TextButton(onClick = { onCameraToggle?.invoke() }, modifier = Modifier.testTag("voiceDockCamera")) {
                        Text(stringResource(if (session.camera) R.string.voice_camera_off else R.string.voice_camera))
                    }
                }
                TextButton(onClick = { owner.perform { owner.setDeafened(!state.deafened) } }) { Text(stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen)) }
                TextButton(onClick = { if (inCallRoom) calls?.hangUp() else owner.perform { owner.leave() } }) {
                    Text(stringResource(if (inCallRoom) R.string.voice_end_call else R.string.voice_leave), color = c.error)
                }
            }
            if (state.pending && session != null) Text(stringResource(R.string.voice_pending), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

/**
 * Whether the hub shows the persistent Live pill (the pitch's `voicepill`): an owned session or an
 * in-flight join. The pill survives across tabs so the room is never lost; leaving from any tab kills
 * the one session everywhere ([VoiceRoomOwner.leave]).
 */
fun voicePillVisible(ownedSession: Boolean, pending: Boolean): Boolean = ownedSession || pending

/**
 * Whether Unmute may start capture from the pill or dock: muting is always local and safe, while
 * unmuting needs a connected, undeafened, unsilenced, permitted session (the server gate in
 * [VoiceRoomOwner.setMuted]).
 */
fun voiceUnmuteAllowed(muted: Boolean, connected: Boolean, deafened: Boolean, serverMuted: Boolean, canSpeak: Boolean): Boolean =
    !muted || (connected && !deafened && !serverMuted && canSpeak)

/**
 * The pitch's persistent Live pill, rendered above the hub tab bar on every tab while connected: the
 * theme success dot ([com.kevinpostal.fiberirc.ui.theme.FiberIrcColors.online]), the room name plus mute
 * state, and Mute/Unmute plus Leave from any tab. Tapping the pill (outside the buttons) opens the
 * Voice tab.
 */
@Composable
fun VoiceLivePill(
    owner: VoiceRoomOwner,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    calls: com.kevinpostal.fiberirc.data.calls.CallCenter? = null,
) {
    val state by owner.state.collectAsState()
    val session = state.session?.takeIf { it.ownedByThisClient }
    if (!voicePillVisible(session != null, state.pending)) return
    val c = LocalFiberIrcColors.current
    val room = state.snapshot?.rooms?.firstOrNull { it.id == session?.roomId }
    val inCallRoom = room?.kind == VoiceRoomKind.CALL
    val callNick = if (inCallRoom) calls?.active?.value?.takeIf { it.roomId == session?.roomId }?.nick else null
    Surface(color = c.groupedCell, tonalElevation = 4.dp, modifier = modifier.fillMaxWidth().testTag("voiceLivePill")) {
        Row(
            Modifier.clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).background(c.online, CircleShape))
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    callNick?.let { stringResource(R.string.voice_on_call_with, it) }
                        ?: (room?.name ?: stringResource(R.string.voice_audio)),
                    style = MaterialTheme.typography.titleSmall,
                    color = c.textPrimary,
                )
                Text(
                    when {
                        state.pending -> stringResource(R.string.voice_pending)
                        session?.serverMuted == true -> stringResource(R.string.voice_server_muted)
                        else -> "${state.phase} · ${stringResource(if (state.muted) R.string.voice_muted else R.string.voice_speaking)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (session != null) {
                TextButton(
                    onClick = { owner.perform { owner.setMuted(!state.muted) } },
                    enabled = voiceUnmuteAllowed(state.muted, state.phase == "connected", state.deafened, session.serverMuted, session.canSpeak),
                    modifier = Modifier.testTag("voicePillMute"),
                ) { Text(stringResource(if (state.muted) R.string.voice_unmute else R.string.voice_mute)) }
                TextButton(
                    onClick = { if (inCallRoom) calls?.hangUp() else owner.perform { owner.leave() } },
                    modifier = Modifier.testTag("voicePillLeave"),
                ) { Text(stringResource(if (inCallRoom) R.string.voice_end_call else R.string.voice_leave), color = c.error) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceAudioScreen(owner: VoiceRoomOwner, baseUrl: String, initialRoom: String? = null, onBack: () -> Unit) {
    val state by owner.state.collectAsState()
    var selected by remember(initialRoom) { mutableStateOf(initialRoom) }
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    var manage by remember { mutableStateOf(false) }
    var volumeParticipant by remember(state.session?.id) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val c = LocalFiberIrcColors.current
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) owner.refreshAudioRoutes() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(owner) { owner.refresh() }
    if (manage) {
        VoiceAdministration(owner, selected, onBack = { manage = false })
        return
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow {
            TextButton(onClick = onBack) { Text(stringResource(R.string.voice_back)) }
            TextButton(onClick = owner::refresh) { Text(stringResource(R.string.voice_refresh)) }
            if (state.snapshot?.canManage == true) TextButton(onClick = { manage = true }) { Text(stringResource(R.string.voice_manage)) }
        }
        Text(stringResource(R.string.voice_audio), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.voice_privacy), color = c.textSecondary)
        Text(stringResource(R.string.voice_join_privacy), color = c.textSecondary)
        if (state.snapshot?.available == false) Text(stringResource(R.string.voice_unavailable), color = c.error)
        if (state.snapshot?.enabled == false) Text(stringResource(R.string.voice_disabled))
        state.error?.let { error ->
            Text(error, color = c.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
            if (error.contains("permission", true)) TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }) { Text(stringResource(R.string.voice_allow_microphone)) }
        }
        if (state.pending) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(stringResource(R.string.voice_pending)) }
    for (room in listedVoiceRooms(state.snapshot?.rooms.orEmpty())) {
            Card(Modifier.fillMaxWidth().clickable { selected = room.id }) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(room.name + (room.participantCount?.let { " · $it/${room.capacity}" } ?: " · ${stringResource(R.string.voice_locked)}"), style = MaterialTheme.typography.titleMedium)
                    Text(room.description)
                    if (room.closed) Text(stringResource(R.string.voice_closed))
                    if (selected == room.id) {
                        room.participants?.forEach { p ->
                            val speaking = p.sessionId in state.speakers && state.session?.roomId == room.id
                            val mayAdjust = state.session?.ownedByThisClient == true && state.session?.roomId == room.id &&
                                state.phase == "connected" && p.sessionId != state.session?.id
                            Text("${p.username} · ${if (p.serverMuted) stringResource(R.string.voice_server_muted) else if (speaking) stringResource(R.string.voice_speaking) else if (p.deafened) stringResource(R.string.voice_deafen) else if (p.muted) stringResource(R.string.voice_muted) else ""}",
                                modifier = if (mayAdjust) Modifier.clickable { volumeParticipant = if (volumeParticipant == p.accountId) null else p.accountId } else Modifier)
                            if (mayAdjust && volumeParticipant == p.accountId) {
                                val gain = state.participantVolumes[p.accountId] ?: 1f
                                Text(stringResource(R.string.voice_participant_volume, p.username, (gain * 100).toInt()))
                                Slider(value = gain, onValueChange = { owner.setParticipantVolume(p.accountId, it) }, valueRange = 0f..2f)
                                TextButton(onClick = { owner.resetParticipantVolume(p.accountId) }) { Text(stringResource(R.string.voice_reset_volume)) }
                            }
                            if (room.canModerate) VoiceModeration(owner, room.id, p.accountId)
                        }
                        if (state.session?.roomId != room.id || state.session?.ownedByThisClient != true || state.phase == "disconnected") {
                            Button(enabled = room.canJoin && !room.closed && state.snapshot?.available == true && !state.pending, onClick = {
                                val old = state.session
                                if (old != null) confirm = room.id to old.id else owner.perform { owner.join(room.id) }
                            }) { Text(stringResource(if (state.session != null) R.string.voice_move else R.string.voice_join)) }
                        }
                        if (room.canManage) TextButton(onClick = { manage = true }) { Text(stringResource(R.string.voice_edit_room)) }
                    }
                }
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.voice_settings), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.voice_volume))
        Slider(value = state.volume, onValueChange = owner::setVolume)
        Text(stringResource(R.string.voice_profile))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceAudioProfile.entries.forEach { profile ->
                FilterChip(selected = state.profile == profile, onClick = { owner.perform { owner.setProfile(profile) } },
                    label = { Text(stringResource(when (profile) {
                        VoiceAudioProfile.SPEECH -> R.string.voice_profile_speech
                        VoiceAudioProfile.NATURAL -> R.string.voice_profile_natural
                        VoiceAudioProfile.MUSIC -> R.string.voice_profile_music
                    })) })
            }
        }
        Text(stringResource(R.string.voice_profile_explanation), color = c.textSecondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.voice_membership_sounds), modifier = Modifier.weight(1f))
            Switch(checked = state.membershipSounds, onCheckedChange = owner::setMembershipSounds)
        }
        Text(stringResource(R.string.voice_route, state.route ?: "Android default"))
        FlowRow { state.devices.forEach { name -> TextButton(onClick = { owner.selectOutput(name) }) { Text(name) } } }
        Text(stringResource(R.string.voice_microphone_route, state.route ?: stringResource(R.string.voice_android_default)))
        Text(stringResource(R.string.voice_microphone_follows_route), color = c.textSecondary)
        val micReason = when {
            state.session?.ownedByThisClient != true || state.phase != "connected" -> R.string.voice_test_join
            !state.muted -> R.string.voice_test_mute
            state.deafened -> R.string.voice_test_undeafen
            !owner.hasMicrophonePermission -> R.string.voice_test_permission
            else -> null
        }
        if (state.micLevel != null) {
            LinearProgressIndicator(progress = { state.micLevel ?: 0f }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.voice_test_duration))
            TextButton(onClick = owner::stopMicrophoneTest) { Text(stringResource(R.string.voice_test_stop)) }
        } else Button(onClick = owner::testMicrophone, enabled = micReason == null && owner.canTestMicrophone) {
            Text(stringResource(R.string.voice_test_microphone))
        }
        micReason?.let { Text(stringResource(it), color = c.textSecondary) }
        if (!owner.hasMicrophonePermission) TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }) { Text(stringResource(R.string.voice_allow_microphone)) }
        if (Build.VERSION.SDK_INT >= 31) TextButton(onClick = { bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) }) { Text(stringResource(R.string.voice_bluetooth)) }
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(stringResource(R.string.voice_notifications)) }
        Text(stringResource(R.string.voice_notification_privacy), color = c.textSecondary)
        TextButton(onClick = { LinkOpener.open(context, "${baseUrl.trimEnd('/')}/support", true) }) { Text(stringResource(R.string.voice_report)) }
    }
    confirm?.let { (room, previous) -> AlertDialog(onDismissRequest = { confirm = null },
        title = { Text(stringResource(R.string.voice_replace)) }, text = { Text(stringResource(R.string.voice_replace_warning)) },
        confirmButton = { TextButton(onClick = { confirm = null; owner.perform { owner.join(room, previous) } }) { Text(stringResource(R.string.voice_confirm)) } },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.voice_cancel)) } }) }
}
