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
import com.kevinpostal.fiberirc.data.voice.mayPublish
import com.kevinpostal.fiberirc.data.voice.maySpeakNow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    val context = androidx.compose.ui.platform.LocalContext.current
    var projection by remember(owner) { mutableStateOf<CompletableDeferred<android.content.Intent?>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        projection?.complete(result.data.takeIf { result.resultCode == android.app.Activity.RESULT_OK }); projection = null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        owner.requestMicrophone = {
            check(pendingMic == null) { "Finish the current microphone request first." }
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
            check(pendingCamera == null) { "Finish the current camera request first." }
            val answer = CompletableDeferred<Boolean>(); pendingCamera = answer
            cameraLauncher.launch(Manifest.permission.CAMERA)
            try {
                answer.await() && withTimeoutOrNull(2_000) {
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                } != null
            } finally { if (pendingCamera === answer && answer.isCompleted) pendingCamera = null }
        }
        owner.requestScreen = {
            check(projection == null) { "Finish the Android sharing prompt first." }
            val manager = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
                ?: error("Screen sharing is not available on this device.")
            val answer = CompletableDeferred<android.content.Intent?>(); projection = answer
            try { picker.launch(manager.createScreenCaptureIntent()) }
            catch (e: Exception) { projection = null; throw e }
            val grant = answer.await()
            withTimeoutOrNull(2_000) {
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                grant
            }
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
            owner.requestScreen = null
            projection?.cancel(); projection = null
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
    if (!voicePillVisible(session != null, state.pending) && state.recovery == null) return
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
    var expanded by remember(session?.id) { mutableStateOf(false) }
    var now by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.connectedAt, state.recovery) {
        while (state.connectedAt > 0 || state.recovery != null) {
            now = android.os.SystemClock.elapsedRealtime(); kotlinx.coroutines.delay(1000)
        }
    }
    val elapsed = ((now - state.connectedAt) / 1000).coerceAtLeast(0)
    if (state.media.hidden && state.error == null && state.recovery == null && connected && !state.pending) {
        var options by remember(session?.id) { mutableStateOf(false) }
        Row(modifier.fillMaxWidth().background(c.inputArea)) {
            TextButton(onClick = { owner.updateMedia(state.media.copy(hidden = false)) }, modifier = Modifier.weight(1f)) {
                Text("Show voice controls · " + room?.name.orEmpty(), maxLines = 1)
            }
            if (session != null && !state.muted) TextButton(onClick = { owner.perform { owner.setMuted(true) } }) { Text("Mute") }
            if (session != null) TextButton(onClick = { options = true }) { Text("More") }
        }
        if (options && session != null) {
            ActionSheet(
                title = room?.name ?: stringResource(R.string.voice_audio), subtitle = null,
                actions = buildList {
                    if (state.micBusy || voiceUnmuteAllowed(state.muted, state.maySpeakNow(), state.deafened, session.serverMuted, session.canSpeak)) {
                        val label = when {
                            state.micBusy -> "Cancel microphone request"
                            !state.muted -> stringResource(R.string.voice_mute)
                            state.media.pushToTalk -> "Arm microphone"
                            else -> stringResource(R.string.voice_unmute)
                        }
                        add(SheetAction(label) { owner.perform { owner.setMuted(state.micBusy || !state.muted) } })
                    }
                    add(SheetAction(stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen)) {
                        owner.perform { owner.setDeafened(!state.deafened) }
                    })
                    add(SheetAction(stringResource(if (inCall) R.string.voice_end_call else R.string.voice_control_leave), destructive = true) {
                        if (inCall && calls != null && calls.active.value?.roomId == session.roomId) calls.hangUp() else owner.perform { owner.leave() }
                    })
                },
                onDismiss = { options = false },
            )
        }
        return
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.inputArea)
            .padding(start = 12.dp, end = 12.dp, top = Grid.gutter, bottom = Grid.unit),
        verticalArrangement = Arrangement.spacedBy(Grid.unit),
    ) {
        Text(
            status + if (connected) " · %d:%02d".format(elapsed / 60, elapsed % 60) else "",
            color = c.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (state.recovery != null || state.pending) {
            Row {
                if (state.recovery != null || state.error != null) TextButton(onClick = owner::retryVoice,
                    enabled = now >= (state.recovery?.retryAfter ?: 0L)) { Text(if (state.recovery != null) "Rejoin muted" else "Retry") }
                TextButton(onClick = owner::cancelPending) { Text("Cancel") }
            }
            return@Column
        }
        if (state.error != null) TextButton(onClick = owner::clearError) { Text("Close notice") }
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.unit), verticalAlignment = Alignment.CenterVertically) {
            DockButton(
                if (state.micBusy) "Cancel" else if (state.media.pushToTalk && state.muted) "Arm" else stringResource(if (state.muted) R.string.voice_control_unmute else R.string.voice_control_mute),
                muteTag,
                enabled = session != null && (state.micBusy ||
                    voiceUnmuteAllowed(state.muted, state.maySpeakNow(), state.deafened, session.serverMuted, session.canSpeak)),
                description = if (state.micBusy) "Cancel microphone request" else stringResource(if (state.muted) R.string.voice_unmute else R.string.voice_mute),
            ) { owner.perform { owner.setMuted(state.micBusy || !state.muted) } }
            DockButton(
                stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen),
                "voiceDeafen",
                enabled = connected || state.phase == "reconnecting",
            ) { owner.perform { owner.setDeafened(!state.deafened) } }
            if (session != null && room?.cameraAllowed == true) {
                DockButton(
                    if (state.cameraBusy) "Cancel" else stringResource(if (session.camera) R.string.voice_control_stop_video else R.string.voice_control_camera),
                    cameraTag,
                    enabled = session.camera || state.cameraBusy || state.mayPublish(false),
                    description = stringResource(if (session.camera) R.string.voice_camera_turn_off else R.string.voice_camera_turn_on),
                    onClick = { if (state.cameraBusy) owner.perform { owner.setCameraEnabled(false) } else onCameraToggle() },
                )
            }
            DockButton(stringResource(if (inCall) R.string.voice_end_call else R.string.voice_control_leave), leaveTag, enabled = session != null) {
                if (inCall && calls != null && calls.active.value?.roomId == room?.id) calls.hangUp() else owner.perform { owner.leave() }
            }
            DockButton(if (expanded) "Less" else "More", "voiceExpand", true) { expanded = !expanded }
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
        VoiceTalkButton(owner)
        if (expanded) Column(Modifier.heightIn(max = 176.dp).verticalScroll(rememberScrollState())) {
            Text(room?.participants.orEmpty().joinToString(" · ") { it.username }, color = c.textPrimary)
            Row {
                if (state.mayPublish(true) || session?.screenShare == true || state.screenBusy) TextButton(onClick = owner::toggleScreen) {
                    Text(if (state.screenBusy) "Cancel share" else if (session?.screenShare == true) "Stop share" else "Share screen (no audio)")
                }
                TextButton(onClick = { owner.updateMedia(state.media.copy(hidden = true)) }) { Text("Hide controls") }
            }
            Slider(state.volume, owner::setVolume, Modifier.fillMaxWidth())
        }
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

@Composable
internal fun VoiceTalkButton(owner: VoiceRoomOwner) {
    val state by owner.state.collectAsState()
    if (!state.media.pushToTalk || state.muted || state.phase != "connected") return
    DisposableEffect(owner) { onDispose { owner.releaseTalk(true) } }
    Box(Modifier.fillMaxWidth().height(Grid.tapTarget).background(LocalFiberIrcColors.current.groupedCell)
        .pointerInput(owner) { detectTapGestures(onPress = {
            owner.pressTalk()
            var released = false
            try { released = tryAwaitRelease() } finally { owner.releaseTalk(!released) }
        }) }, contentAlignment = Alignment.Center) {
        Text(if (state.talking) "Talking" else "Hold to talk · "+state.media.key, color = LocalFiberIrcColors.current.link)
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
