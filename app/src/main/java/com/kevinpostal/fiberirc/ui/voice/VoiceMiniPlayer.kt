package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

private enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/**
 * The voice mini player (web `VoiceMiniPlayer`): 168 dp wide, 16:9, starting bottom-right above the
 * dock; drags and snaps to the 4 corners. Tap opens the room screen; the ✕ hides it until a new video
 * track starts (`videoKey`). Shown when joined, not on the room screen, and at least one remote
 * camera/screen track is live — Phase 7 supplies the video; the visibility hook is ready.
 */
@Composable
fun VoiceMiniPlayer(
    visible: Boolean,
    videoKey: Any?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dismissedKey by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(videoKey) {
        if (videoKey != null) dismissedKey = null
    }
    if (!visible || (videoKey != null && dismissedKey == videoKey)) return
    val c = LocalFiberIrcColors.current
    val density = LocalDensity.current
    var corner by remember { mutableStateOf(Corner.BOTTOM_RIGHT) }
    var drag by remember { mutableStateOf(IntOffset.Zero) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val margin = with(density) { 12.dp.toPx() }
        val tileW = with(density) { 168.dp.toPx() }
        val tileH = with(density) { 94.5.dp.toPx() }
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        fun snap(target: Corner): IntOffset = when (target) {
            Corner.TOP_LEFT -> IntOffset(margin.roundToInt(), margin.roundToInt())
            Corner.TOP_RIGHT -> IntOffset((maxW - tileW - margin).roundToInt(), margin.roundToInt())
            Corner.BOTTOM_LEFT -> IntOffset(margin.roundToInt(), (maxH - tileH - margin).roundToInt())
            Corner.BOTTOM_RIGHT -> IntOffset((maxW - tileW - margin).roundToInt(), (maxH - tileH - margin).roundToInt())
        }
        val base = snap(corner)
        Box(
            Modifier
                .offset { IntOffset(base.x + drag.x, base.y + drag.y) }
                .size(168.dp, 94.5.dp)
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
                                cx >= maxW / 2 && cy >= maxH / 2 -> Corner.BOTTOM_RIGHT
                                cx < maxW / 2 && cy >= maxH / 2 -> Corner.BOTTOM_LEFT
                                cx >= maxW / 2 -> Corner.TOP_RIGHT
                                else -> Corner.TOP_LEFT
                            }
                            drag = IntOffset.Zero
                        },
                    )
                }
                .background(c.groupedCell)
                .clickable(onClick = onOpen)
                .testTag("voiceMiniPlayer"),
            contentAlignment = Alignment.Center,
        ) {
            Text("●", color = c.online)
        }
        if (videoKey != null) {
            val closeAt = snap(corner)
            Text(
                "✕",
                color = c.textSecondary,
                modifier = Modifier
                    .offset { IntOffset(closeAt.x + tileW.roundToInt() - 48, closeAt.y) }
                    .clickable { dismissedKey = videoKey }
                    .testTag("voiceMiniPlayerClose"),
            )
        }
    }
}
