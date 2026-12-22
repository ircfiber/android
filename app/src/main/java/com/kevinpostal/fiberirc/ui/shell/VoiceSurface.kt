package com.kevinpostal.fiberirc.ui.shell

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.voice.VoiceRoomKind
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.actions.ActionSheet
import com.kevinpostal.fiberirc.ui.actions.SheetAction
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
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

/**
 * The dock of the owned voice session (`VoiceDockView`): a strip with the status line (room, state, notice, route),
 * which opens the room, then Mute, Deafen, Camera, Leave or End call and the output route, and the receive volume. The
 * hub shows it above the tab bar ([VoiceLivePill]), dialogs over [LocalVoiceOverlay] ([VoiceDock]).
 */
@Composable
private fun VoiceDockStrip(
    owner: VoiceRoomOwner,
    onOpen: () -> Unit,
    calls: CallCenter?,
    onCameraToggle: () -> Unit,
    modifier: Modifier = Modifier,
    muteTag: String = "voiceDockMute",
    leaveTag: String = "voiceDockLeave",
    cameraTag: String = "voiceDockCamera",
) {
    val state by owner.state.collectAsState()
    val session = state.session?.takeIf { it.ownedByThisClient }
    if (!voicePillVisible(session != null, state.pending)) return
    val room = state.snapshot?.rooms?.firstOrNull { it.id == session?.roomId }
    val inCall = room?.kind == VoiceRoomKind.CALL
    val nick = if (inCall) calls?.active?.collectAsState()?.value?.takeIf { it.roomId == session?.roomId }?.nick else null
    val c = LocalFiberIrcColors.current
    val connected = state.phase == "connected"
    val status = listOfNotNull(
        nick?.let { stringResource(R.string.voice_on_call_with, it) } ?: room?.name ?: stringResource(R.string.voice_audio),
        stringResource(
            when {
                session == null -> R.string.voice_pending
                state.phase == "connecting" -> R.string.voice_joining
                state.phase == "reconnecting" -> R.string.voice_reconnecting
                !connected -> R.string.voice_disconnected
                session.serverMuted -> R.string.voice_server_muted
                state.muted -> R.string.voice_listening
                else -> R.string.voice_speaking_short
            },
        ),
        state.error,
        state.route,
    ).joinToString(" · ")
    var routing by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.inputArea)
            .padding(start = 12.dp, end = 12.dp, top = Grid.gutter, bottom = Grid.unit),
        verticalArrangement = Arrangement.spacedBy(Grid.unit),
    ) {
        Text(
            status,
            color = c.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.unit), verticalAlignment = Alignment.CenterVertically) {
            DockButton(
                stringResource(if (state.muted) R.string.voice_control_unmute else R.string.voice_control_mute),
                muteTag,
                enabled = session != null &&
                    voiceUnmuteAllowed(state.muted, connected, state.deafened, session.serverMuted, session.canSpeak),
                description = stringResource(if (state.muted) R.string.voice_unmute else R.string.voice_mute),
            ) { owner.perform { owner.setMuted(!state.muted) } }
            DockButton(
                stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen),
                "voiceDeafen",
                enabled = connected || state.phase == "reconnecting",
            ) { owner.perform { owner.setDeafened(!state.deafened) } }
            if (session != null && room?.cameraAllowed == true) {
                DockButton(
                    stringResource(if (session.camera) R.string.voice_control_stop_video else R.string.voice_control_camera),
                    cameraTag,
                    enabled = connected,
                    description = stringResource(if (session.camera) R.string.voice_camera_turn_off else R.string.voice_camera_turn_on),
                    onClick = onCameraToggle,
                )
            }
            DockButton(stringResource(if (inCall) R.string.voice_end_call else R.string.voice_control_leave), leaveTag, enabled = session != null) {
                if (inCall) calls?.hangUp() else owner.perform { owner.leave() }
            }
            Box(
                Modifier
                    .weight(1f)
                    .height(Grid.tapTarget)
                    .clip(Corners.capsule)
                    .clickable(enabled = connected, role = Role.Button) { routing = true }
                    .testTag("voiceRoute"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Speaker,
                    contentDescription = stringResource(R.string.voice_output),
                    tint = if (connected) c.link else c.textTertiary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Slider(state.volume, owner::setVolume, Modifier.fillMaxWidth())
    }
    if (routing) {
        ActionSheet(
            title = stringResource(R.string.voice_output),
            subtitle = null,
            actions = state.devices.map { name -> SheetAction((if (name == state.route) "✓ " else "") + name) { owner.selectOutput(name) } } +
                SheetAction(stringResource(R.string.voice_refresh)) { owner.refreshAudioRoutes() },
            onDismiss = { routing = false },
        )
    }
}

/** One of the dock's text buttons, all as wide. The text shrinks before it clips. */
@Composable
private fun RowScope.DockButton(label: String, tag: String, enabled: Boolean, description: String = label, onClick: () -> Unit) {
    val c = LocalFiberIrcColors.current
    Box(
        Modifier
            .weight(1f)
            .height(Grid.tapTarget)
            .clip(Corners.capsule)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) c.link else c.textTertiary,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 17.sp),
        )
    }
}

@Composable
fun VoiceDock(owner: VoiceRoomOwner, open: () -> Unit, onCameraToggle: () -> Unit, calls: CallCenter? = null) =
    VoiceDockStrip(owner, open, calls, onCameraToggle)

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

/** The dock above the tab bar, on every tab while the session lives: leaving there ends it everywhere. */
@Composable
fun VoiceLivePill(owner: VoiceRoomOwner, onOpen: () -> Unit, modifier: Modifier = Modifier, calls: CallCenter? = null) = VoiceDockStrip(
    owner, onOpen, calls,
    onCameraToggle = { owner.perform { owner.setCameraEnabled(owner.state.value.session?.camera != true) } },
    modifier = modifier.testTag("voiceLivePill"),
    muteTag = "voicePillMute",
    leaveTag = "voicePillLeave",
    cameraTag = "voicePillCamera",
)
