package com.kevinpostal.fiberirc.ui.voice

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.util.Rational
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.MainActivity
import com.kevinpostal.fiberirc.data.voice.*
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

/** The activity covers the entire app, including the last chat, until the OS leaves PiP. */
@Composable
internal fun VoicePip(owner: VoiceRoomOwner, source: VideoTileKey?) {
    val state by owner.state.collectAsState()
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (source != null && state.session?.ownedByThisClient == true && state.videoTracks.any {
                it.live && !it.local && it.sessionId == source.sessionId && it.source == source.source
            }) LiveKitVideoRenderer(owner, source.sessionId, source.source, false)
        else Text("Video ended", Modifier.align(Alignment.Center), color = Color.White)
    }
}

@Composable
internal fun VoiceMiniPlayer(owner: VoiceRoomOwner, baseUrl: String, onOpen: () -> Unit,
                             fiberClient: com.kevinpostal.fiberirc.data.irc.IrcClient?, modifier: Modifier = Modifier) {
    val s by owner.state.collectAsState()
    val session = s.session?.takeIf { it.ownedByThisClient } ?: return
    val room = s.snapshot?.rooms?.firstOrNull { it.id == session.roomId } ?: return
    val activity = LocalActivity.current as? MainActivity
    if (activity?.voicePip?.value == true) return
    val link = LocalChannel.current
    val watch = room.watch
    val sources = s.videoTracks.filter { it.live && !it.local }
    if (sources.isEmpty() && watch == null) return
    val screens = sources.filter { it.source == VoiceVideoSource.SCREEN }.map { it.track }
    var hidden by remember(session.id, screens, watch?.id, link?.restoreVideo) { mutableStateOf(false) }
    if (hidden) return
    var selection by remember(session.id, screens, watch?.id) { mutableStateOf<VideoTileKey?>(null) }
    val selected = sources.firstOrNull { it.sessionId == selection?.sessionId && it.source == selection?.source }
    val focus = selected ?: if (watch == null) miniPlayerTrack(sources, s.speakers.toList()) else null
    val person = room.participants.orEmpty().firstOrNull { it.sessionId == focus?.sessionId }
    val pref = owner.preferences; val id = owner.accountId ?: return
    var large by remember(id) { mutableStateOf(pref.getBoolean("$id.mini.large", false)) }
    var right by remember(id) { mutableStateOf(pref.getBoolean("$id.mini.right", true)) }
    var bottom by remember(id) { mutableStateOf(pref.getBoolean("$id.mini.bottom", true)) }
    var drag by remember { mutableStateOf(IntOffset.Zero) }
    var menu by remember(session.id, focus?.sessionId) { mutableStateOf(false) }
    val messages = if (menu && person != null) voiceMessaging(owner, room.id, fiberClient) else null
    val calls = LocalVoiceDeps.current?.callCenter
    var opening by remember(menu, session.id, focus?.sessionId) { mutableStateOf(false) }
    LaunchedEffect(opening, messages?.pending, messages?.error) {
        if (opening && messages?.pending == null) {
            opening = false
            if (messages?.error == null) menu = false
        }
    }
    var pipFailed by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = minOf(maxWidth, if (focus == null) maxWidth else if (large) 332.dp else 214.dp)
        val height = minOf(maxHeight, width * (9f / 16) + if (focus == null) 100.dp else 48.dp)
        val dx = with(density) { (maxWidth - width).roundToPx() }.coerceAtLeast(0)
        val dy = with(density) { (maxHeight - height).roundToPx() }.coerceAtLeast(0)
        val x = if (right) dx else 0
        val y = if (bottom) dy else 0
        Column(Modifier.offset { IntOffset((x + drag.x).coerceIn(0, dx), (y + drag.y).coerceIn(0, dy)) }
            .size(width, height).clip(RoundedCornerShape(12.dp)).background(LocalFiberIrcColors.current.inputArea)
            .testTag("voiceMiniPlayer")) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (focus == null && watch != null) VoiceWatchTile(owner, room, watch, baseUrl)
                else if (focus != null) {
                    Box(Modifier.fillMaxSize().clickable(onClick = onOpen)) {
                        LiveKitVideoRenderer(owner, focus.sessionId, focus.source, false)
                    }
                    if (focus.source == VoiceVideoSource.SCREEN && sources.any { it.sessionId == focus.sessionId && it.source == VoiceVideoSource.CAMERA }) {
                        Box(Modifier.align(Alignment.BottomEnd).size(72.dp, 48.dp)) {
                            LiveKitVideoRenderer(owner, focus.sessionId, VoiceVideoSource.CAMERA, false)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(48.dp).pointerInput(x, y, dx, dy) {
                detectDragGestures(onDrag = { change, offset ->
                    change.consume(); drag += IntOffset(offset.x.roundToInt(), offset.y.roundToInt())
                }, onDragCancel = { drag = IntOffset.Zero }, onDragEnd = {
                    right = x + drag.x > dx / 2; bottom = y + drag.y > dy / 2; drag = IntOffset.Zero
                    pref.edit().putBoolean("$id.mini.right", right).putBoolean("$id.mini.bottom", bottom).apply()
                })
            }, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { menu = true }) { Text("Sources") }
                TextButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text("Open", maxLines = 1) }
                TextButton(onClick = { hidden = true }, modifier = Modifier.testTag("voiceMiniPlayerClose")) { Text("Hide") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (watch != null) DropdownMenuItem(text = { Text("Watch together") }, onClick = { selection = null; menu = false })
                    sources.forEach { track ->
                        val name = room.participants?.firstOrNull { it.sessionId == track.sessionId }?.username ?: "Video"
                        DropdownMenuItem(text = { Text(name+" · "+track.source.name.lowercase()) },
                            onClick = { selection = VideoTileKey(track.sessionId, track.source); menu = false })
                    }
                    if (person != null && messages != null) {
                        messages.error?.let { Text(it, color = LocalFiberIrcColors.current.error) }
                        messages.nicks[person.sessionId]?.let { nick ->
                            DropdownMenuItem(text = { Text("Message $nick") }, enabled = messages.pending == null,
                                onClick = { messages.open?.invoke(person); opening = true })
                        }
                    }
                    if (focus != null) {
                        if (focus.source == VoiceVideoSource.SCREEN && focus.sessionId in s.shareAudio) {
                            SharedAudio(owner, Modifier.fillMaxWidth())
                        }
                        DropdownMenuItem(text = { Text(if (large) "Smaller" else "Larger") }, onClick = {
                            menu = false; large = !large; pref.edit().putBoolean("$id.mini.large", large).apply()
                        })
                        if (activity != null && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                            DropdownMenuItem(text = { Text(if (pipFailed) "PiP unavailable · Retry" else "Picture in picture") }, onClick = {
                                menu = false
                                activity.pipSource = VideoTileKey(focus.sessionId, focus.source)
                                pipFailed = !runCatching { activity.enterPictureInPictureMode(PictureInPictureParams.Builder()
                                    .setAspectRatio(Rational(16, 9)).build()) }.getOrDefault(false)
                            })
                        }
                    }
                    if (s.micBusy || !s.muted || (s.maySpeakNow() && !s.deafened && !session.deafened)) {
                        DropdownMenuItem(text = { Text(when {
                            s.micBusy -> "Cancel microphone request"
                            !s.muted -> "Mute"
                            s.media.pushToTalk -> "Arm microphone"
                            else -> "Unmute"
                        }) }, onClick = { menu = false; owner.perform { owner.setMuted(s.micBusy || !s.muted) } })
                    }
                    if (s.mayPublish(false) || s.cameraBusy || session.camera) DropdownMenuItem(
                        text = { Text(if (s.cameraBusy) "Cancel camera request" else if (session.camera) "Stop video" else "Turn camera on") },
                        onClick = { menu = false; owner.perform { owner.setCameraEnabled(!s.cameraBusy && !session.camera) } })
                    if (s.mayPublish(true) || s.screenBusy || session.screenShare) DropdownMenuItem(
                        text = { Text(if (s.screenBusy) "Cancel screen request" else if (session.screenShare) "Stop screen share" else "Share screen (no audio)") },
                        onClick = { menu = false; owner.toggleScreen() })
                    DropdownMenuItem(text = { Text(if (room.kind == VoiceRoomKind.CALL) "End call" else "Leave voice") }, onClick = {
                        menu = false
                        if (calls != null && calls.active.value?.roomId == room.id) calls.hangUp()
                        else owner.perform { owner.leave() }
                    })
                }
            }
        }
    }
}
