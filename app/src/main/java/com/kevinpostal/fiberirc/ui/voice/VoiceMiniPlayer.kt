package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.voice.VideoTileKey
import com.kevinpostal.fiberirc.data.voice.VoiceVideoTrackInfo
import com.kevinpostal.fiberirc.data.voice.miniPlayerTrack
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

private enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/**
 * The voice mini player (`VoiceMiniPlayerView`): 168 dp wide, 16:9, starting bottom-right above the
 * dock; drags and snaps to the 4 corners. Tap opens the room screen; the ✕ hides it until a new
 * video track starts. Shown when joined, not on the room screen, and at least one live remote
 * camera/screen track is showing the speaking participant's video, else the first live track.
 */
@Composable
fun VoiceMiniPlayer(
    visible: Boolean,
    tracks: List<VoiceVideoTrackInfo>,
    speaking: List<String>,
    video: @Composable BoxScope.(VideoTileKey) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "",
) {
    if (!visible) return
    // Remote video only: the local preview lives on the room screen.
    if (tracks.none { it.live && !it.local }) return
    val focus = miniPlayerTrack(tracks, speaking) ?: return
    val videoKey: Any = "${focus.sessionId}:${focus.source}"
    var dismissedKey by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(videoKey) {
        if (videoKey != dismissedKey) dismissedKey = null
    }
    if (dismissedKey == videoKey) return
    val density = LocalDensity.current
    var corner by remember { mutableStateOf(Corner.BOTTOM_RIGHT) }
    var drag by remember { mutableStateOf(IntOffset.Zero) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val margin = with(density) { 12.dp.toPx() }
        val tileW = with(density) { 168.dp.toPx() }
        val tileH = with(density) { 168.dp.toPx() * 9 / 16 }
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        fun snap(target: Corner): IntOffset = when (target) {
            Corner.TOP_LEFT -> IntOffset(margin.roundToInt(), margin.roundToInt())
            Corner.TOP_RIGHT -> IntOffset((maxW - tileW - margin).roundToInt(), margin.roundToInt())
            Corner.BOTTOM_LEFT -> IntOffset(margin.roundToInt(), (maxH - tileH - margin).roundToInt())
            Corner.BOTTOM_RIGHT -> IntOffset(
                (maxW - tileW - margin).roundToInt(),
                (maxH - tileH - margin).roundToInt(),
            )
        }
        val base = snap(corner)
        Box(
            Modifier
                .offset { IntOffset(base.x + drag.x, base.y + drag.y) }
                .size(168.dp, 94.5.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(LocalFiberIrcColors.current.inputArea)
                .pointerInput(maxW, maxH) {
                    detectDragGestures(
                        onDrag = { change, amount ->
                            change.consume()
                            drag += IntOffset(amount.x.roundToInt(), amount.y.roundToInt())
                        },
                        onDragEnd = {
                            val cx = base.x + drag.x + tileW / 2
                            val cy = base.y + drag.y + tileH / 2
                            corner = when {
                                cx < maxW / 2 && cy < maxH / 2 -> Corner.TOP_LEFT
                                cx >= maxW / 2 && cy < maxH / 2 -> Corner.TOP_RIGHT
                                cx < maxW / 2 -> Corner.BOTTOM_LEFT
                                else -> Corner.BOTTOM_RIGHT
                            }
                            drag = IntOffset.Zero
                        },
                    )
                }
                .clickable(role = Role.Button, onClick = onOpen)
                .testTag("voiceMiniPlayer"),
            contentAlignment = Alignment.Center,
        ) {
            video(VideoTileKey(focus.sessionId, focus.source))
            // The speaking title bottom-left, over a dark chip (`VoiceMiniPlayerView.titleLabel`).
            if (title.isNotEmpty()) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
            // The dark ✕ top-right.
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(role = Role.Button) { dismissedKey = videoKey }
                    .testTag("voiceMiniPlayerClose"),
                contentAlignment = Alignment.Center,
            ) {
                Text("✕", style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}
