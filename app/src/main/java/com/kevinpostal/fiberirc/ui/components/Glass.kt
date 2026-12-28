package com.kevinpostal.fiberirc.ui.components

import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * What the floating bars blur: the content under them, recorded as it draws. See [glassBackdrop]. Positions are on the
 * screen, so a surface in another window can blur it too.
 */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberGlassBackdrop(): GlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/** The backdrop [glass] surfaces blur; null draws them on the solid material, as alerts and pop-up menus do. */
val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/** The recording of the whole screen under the floating bars, for menus that lift a part of it ([ContextMenu]). */
val LocalScreenBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/**
 * Records this content for the [glass] surfaces drawn over it. Those surfaces must be siblings after it, never inside
 * it: a layer cannot draw itself.
 */
fun Modifier.glassBackdrop(backdrop: GlassBackdrop): Modifier = this
    .onGloballyPositioned { backdrop.origin = it.positionOnScreen() }
    .drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/**
 * iOS's floating glass: the content behind, blurred, under a translucent fill with a hairline edge and a soft shadow.
 * Below Android 12, where layers can't blur, and without a [LocalGlassBackdrop], the fill is the opaque material.
 */
@Composable
fun Modifier.glass(shape: Shape, fill: Color = Color.Unspecified, elevation: Dp = 10.dp): Modifier {
    val c = LocalFiberIrcColors.current
    val backdrop = LocalGlassBackdrop.current.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    val shadow = Color.Black.copy(alpha = if (c.dark) 0.5f else 0.22f)
    val edged = shadow(elevation, shape, clip = false, ambientColor = shadow, spotColor = shadow)
    if (backdrop == null) {
        val solid = if (fill == Color.Unspecified) c.glassSolid else fill.copy(alpha = 1f)
        return edged.clip(shape).drawBehind { drawRect(solid) }.border(0.5.dp, c.glassEdge, shape)
    }
    val blurred = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val tint = if (fill == Color.Unspecified) c.glass else fill
    return edged
        .onGloballyPositioned { position = it.positionOnScreen() }
        .clip(shape)
        .drawBehind {
            val radius = 18.dp.toPx()
            blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            blurred.record {
                drawRect(c.background)
                translate(backdrop.origin.x - position.x, backdrop.origin.y - position.y) { drawLayer(backdrop.layer) }
            }
            drawLayer(blurred)
            drawRect(tint)
        }
        .border(0.5.dp, c.glassEdge, shape)
}
