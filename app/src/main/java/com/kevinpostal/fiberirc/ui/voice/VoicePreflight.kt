@file:Suppress("DEPRECATION")
package com.kevinpostal.fiberirc.ui.voice

import android.hardware.Camera
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.*

@Composable
internal fun VoicePreflight(owner: VoiceRoomOwner, cameraAllowed: Boolean, settings: Boolean = false) {
    val state by owner.state.collectAsState()
    val pref = state.media
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var preview by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var monitor by remember { mutableStateOf(false) }
    var test by remember { mutableStateOf<Job?>(null) }
    var requesting by remember { mutableStateOf(false) }
    var speaker by remember { mutableStateOf(false) }
    fun stop() { test?.cancel(); test = null; requesting = false; speaker = false; owner.stopMicrophoneTest() }
    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { preview = false; if (speaker || owner.state.value.micLevel != null) stop() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    LaunchedEffect(state.pending, state.muted, state.deafened, state.phase, state.session?.camera, state.cameraBusy) {
        if (!owner.testsAllowed) stop()
        if (state.pending || state.session?.camera == true || state.cameraBusy) preview = false
    }
    fun mic(playback: Boolean) {
        stop(); error = null
        requesting = true
        test = scope.launch { try { owner.testMicrophone(playback) } finally { requesting = false } }
    }
    Text("Microphone and camera", color = c.heading, style = MaterialTheme.typography.titleMedium)
    Choice("Mute on join", pref.muteOnJoin) { owner.updateMedia(pref.copy(muteOnJoin = it)) }
    if (!pref.muteOnJoin) Text("Joining a room will turn on your microphone when speaking is permitted, unless push to talk is enabled.", color = c.textSecondary)
    if (cameraAllowed) {
        Choice("Turn camera on when joining", pref.cameraOnJoin) { owner.updateMedia(pref.copy(cameraOnJoin = it)) }
        SegmentedControl(options = listOf("Front camera", "Back camera"), selectedIndex = if (pref.front) 0 else 1,
            onSelect = { owner.updateMedia(pref.copy(front = it == 0)) })
        if (state.session?.camera != true && !state.cameraBusy && !state.pending) {
            LinkButton(if (preview) "Stop preview" else "Preview camera") {
                if (preview) preview = false else scope.launch {
                    error = null
                    if (owner.requestCamera?.invoke() == true && owner.isVisible && !owner.state.value.pending) preview = true
                    else error = "Camera permission denied. Allow Camera in Android app settings."
                }
            }
            if (preview) key(pref.front) { LocalPreview(pref.front) { preview = false; error = "Camera unavailable. Try the other camera." } }
        }
    }
    Text("Microphone and speaker follow the Android communication route: "+(state.route ?: "System default"), color = c.textSecondary)
    if (!settings) state.devices.forEach { name -> LinkButton(name) { owner.selectOutput(name) } }
    if (state.devices.isNotEmpty()) LinkButton("Refresh devices") { owner.refreshAudioRoutes() }
    else {
        val audio = LocalContext.current.getSystemService(AudioManager::class.java)
        var devices by remember { mutableStateOf("") }
        LinkButton("Refresh devices") {
            devices = audio?.getDevices(AudioManager.GET_DEVICES_ALL)?.map { it.productName.toString() }?.distinct()?.joinToString().orEmpty()
        }
        Text("$devices Select an available route after joining, or use Android’s output picker.", color = c.textSecondary)
    }
    Text("Input level: "+(pref.input * 100).toInt()+"%", color = c.textPrimary)
    Slider(pref.input, { stop(); owner.updateMedia(pref.copy(input = it)) })
    if (settings) {
        Choice("Focused push to talk", pref.pushToTalk) { owner.updateMedia(pref.copy(pushToTalk = it)) }
        if (pref.pushToTalk) {
            Text("Arm the microphone to start capture. It stays on but sends silence unless you hold the talk button or key. Mute disarms it.", color = c.textSecondary)
            val keys = listOf("Space", "V", "B")
            SegmentedControl(options = keys, selectedIndex = keys.indexOf(pref.key), onSelect = { owner.updateMedia(pref.copy(key = keys[it])) })
            Text("Release delay: "+pref.delayMs+" ms", color = c.textPrimary)
            Slider(pref.delayMs.toFloat(), { owner.updateMedia(pref.copy(delayMs = it.toInt())) }, valueRange = 0f..1000f)
        }
    }
    Text("Mic check · local only", color = c.heading)
    val active = state.micLevel != null || speaker || requesting
    if (active) {
        var elapsed by remember { mutableIntStateOf(0) }
        LaunchedEffect(state.micLevel != null) { while (true) { delay(1000); elapsed++ } }
        state.micLevel?.let { level ->
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().testTag("voiceMicLevel"))
            Text("$elapsed / 30 seconds", color = c.textSecondary)
        }
        LinkButton(stringResource(R.string.voice_test_stop), Modifier.testTag("voiceMicTest")) { stop() }
    } else {
        if (!owner.testsAllowed) Text("Mute and undeafen, then wait for voice to settle to test audio.", color = c.textSecondary)
        LinkButton(stringResource(R.string.voice_test_microphone), Modifier.testTag("voiceMicTest"), enabled = owner.testsAllowed) { mic(false) }
        if (state.volume == 0f) Text("Receive volume is zero.", color = c.error)
        LinkButton("Hear myself", enabled = owner.testsAllowed && state.volume > 0f) { monitor = true }
        LinkButton("Test speakers", enabled = owner.testsAllowed && state.volume > 0f) {
            error = null; speaker = true
            test = scope.launch {
                var tone: ToneGenerator? = null
                try {
                    tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, (state.volume * 50).toInt())
                    check(tone.startTone(ToneGenerator.TONE_PROP_BEEP, 800)); delay(800)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Speaker test failed. Check your output device." }
                finally { tone?.release(); speaker = false }
            }
        }
    }
    if (monitor) AlertDialog(onDismissRequest = { monitor = false }, title = { Text("Hear yourself?") },
        text = { Text("Wear headphones to avoid feedback. Your microphone will play locally for up to 30 seconds.") },
        confirmButton = { TextButton(onClick = { monitor = false; mic(true) }) { Text("Start monitoring") } },
        dismissButton = { TextButton(onClick = { monitor = false }) { Text("Cancel") } })
    (error ?: state.testError)?.let { Text(it, color = c.error) }
    if (settings) {
        var stats by remember { mutableStateOf<String?>(null) }
        LinkButton(if (stats == null) "Connection diagnostics" else "Hide diagnostics") {
            if (stats == null) owner.diagnostics { stats = it } else stats = null
        }
        stats?.let { Text(it, color = c.textPrimary) }
    }
}

@Composable
private fun Choice(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalFiberIrcColors.current.textPrimary)
        Switch(value, change)
    }
}

/** Preview never constructs a LiveKit track. Surface and lifecycle loss both release the physical camera. */
@Composable
private fun LocalPreview(front: Boolean, failed: () -> Unit) {
    var camera by remember { mutableStateOf<Camera?>(null) }
    fun close() { camera?.release(); camera = null }
    DisposableEffect(Unit) { onDispose { close() } }
    AndroidView(modifier = Modifier.fillMaxWidth().height(196.dp), factory = { context ->
        SurfaceView(context).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    try {
                        val info = Camera.CameraInfo()
                        val id = (0 until Camera.getNumberOfCameras()).first {
                            Camera.getCameraInfo(it, info); (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) == front
                        }
                        val device = Camera.open(id); camera = device
                        device.setDisplayOrientation(if (front) (360 - info.orientation) % 360 else info.orientation)
                        device.setPreviewDisplay(holder); device.startPreview()
                    } catch (_: Exception) { close(); failed() }
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) = close()
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            })
        }
    })
}
