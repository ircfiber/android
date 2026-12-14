package com.kevinpostal.fiberirc.ui.shell

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

val LocalVoiceOverlay = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** The permission bridge. Join and room selection never invoke these launchers. */
@Composable
fun VoicePermissionHost(owner: VoiceRoomOwner) {
    var pendingMic by remember(owner) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var pendingCamera by remember(owner) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        pendingMic?.complete(allowed); pendingMic = null
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        pendingCamera?.complete(allowed); pendingCamera = null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        owner.requestMicrophone = {
            val answer = CompletableDeferred<Boolean>(); pendingMic = answer
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            try {
                val allowed = answer.await()
                // The OS result can precede ON_RESUME. Never qualify a microphone while still backgrounded.
                if (allowed) withTimeoutOrNull(2_000) {
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                }
                allowed
            } finally { if (pendingMic === answer) pendingMic = null }
        }
        owner.requestCamera = {
            val answer = CompletableDeferred<Boolean>(); pendingCamera = answer
            cameraLauncher.launch(Manifest.permission.CAMERA)
            try {
                answer.await()
            } finally { if (pendingCamera === answer) pendingCamera = null }
        }
        owner.setVisible(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) owner.setVisible(true)
            if (event == Lifecycle.Event.ON_PAUSE) owner.setVisible(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            owner.setVisible(false)
            owner.requestMicrophone = null
            owner.requestCamera = null
            pendingMic?.cancel(); pendingMic = null
            pendingCamera?.cancel(); pendingCamera = null
        }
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
 * Voice tab. Call rooms retitle it and swap Leave for End call.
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
