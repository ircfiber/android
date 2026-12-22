package com.kevinpostal.fiberirc.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

/** The app's latest press, in screen pixels: a [Popover] opened by it points there. */
@Stable
class LastPress {
    internal var position: Offset? = null

    internal fun take(): Offset? = position.also { position = null }
}

val LocalLastPress = staticCompositionLocalOf { LastPress() }

/** Keeps [press] at the latest press on this content, which still handles it. */
@Composable
fun Modifier.trackPress(press: LastPress): Modifier {
    val view = LocalView.current
    return pointerInput(press, view) {
        val origin = IntArray(2)
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Press) continue
                view.getLocationOnScreen(origin)
                press.position = event.changes.first().position + Offset(origin[0].toFloat(), origin[1].toFloat())
            }
        }
    }
}

/**
 * A window over the whole app for content placed by screen position ([origin] is the window's own). Back and a tap
 * outside the content call [onDismiss].
 */
@Composable
private fun WindowLayer(onDismiss: () -> Unit, content: @Composable BoxScope.(origin: Offset) -> Unit) {
    val c = LocalFiberIrcColors.current
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            // The app shows through, under the system bars too.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val mode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                if (window.attributes.layoutInDisplayCutoutMode != mode) {
                    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
                }
            }
            window.setDimAmount(0f)
            window.setWindowAnimations(0)
            WindowCompat.getInsetsController(window, view).run {
                isAppearanceLightStatusBars = !c.dark
                isAppearanceLightNavigationBars = !c.dark
            }
        }
        var origin by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { origin = it.positionOnScreen() }
                .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                .semantics { dismiss { onDismiss(); true } },
        ) { content(origin) }
    }
}

/**
 * iOS's action sheet as it shows on this version: a glass popover whose arrow points at the press that opened it
 * ([LocalLastPress]), below it in the upper half of the screen and above it in the lower. Without a press (TalkBack,
 * a keyboard) it is centred and has no arrow. It scrolls when its rows don't fit.
 */
@Composable
fun Popover(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalFiberIrcColors.current
    val press = LocalLastPress.current
    val target = remember { press.take() }
    WindowLayer(onDismiss) { origin ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val safe = WindowInsets.safeDrawing.asPaddingValues()
            val at = with(LocalDensity.current) {
                target?.let { DpOffset((it.x - origin.x).toDp(), (it.y - origin.y).toDp()) }
            }
            val width = minOf(maxWidth - POPOVER_MARGIN * 2, 365.dp)
            val left = if (at == null) (maxWidth - width) / 2 else (at.x - width / 2).coerceIn(POPOVER_MARGIN, maxWidth - POPOVER_MARGIN - width)
            val below = at != null && at.y < maxHeight / 2
            val above = at != null && !below
            val shape = remember(at, left, below) { PopoverShape(at?.let { it.x - left }, below) }
            Box(
                Modifier.fillMaxSize().padding(
                    top = if (at != null && below) at.y + TOUCH_GAP else safe.calculateTopPadding() + Grid.gutter,
                    bottom = if (at != null && above) maxHeight - at.y + TOUCH_GAP else safe.calculateBottomPadding() + Grid.gutter,
                ),
                contentAlignment = when {
                    below -> Alignment.TopStart
                    above -> Alignment.BottomStart
                    else -> Alignment.CenterStart
                },
            ) {
                Column(
                    Modifier
                        .padding(start = left)
                        .width(width)
                        // A press between two buttons is not a press outside.
                        .pointerInput(Unit) { detectTapGestures {} }
                        .glass(shape, fill = c.glassSolid, elevation = 24.dp)
                        .padding(top = if (below) ARROW_HEIGHT else 0.dp, bottom = if (above) ARROW_HEIGHT else 0.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(Grid.gutter),
                    content = content,
                )
            }
        }
    }
}

private val POPOVER_MARGIN = 18.dp
private val ARROW_HEIGHT = 13.dp
private val TOUCH_GAP = 14.dp

/** A rounded panel with an arrow [arrowX] from its left edge, on the top edge when [up], else on the bottom one. */
private class PopoverShape(private val arrowX: Dp?, private val up: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val radius = 34.dp.toPx()
        val arrow = if (arrowX == null) 0f else ARROW_HEIGHT.toPx()
        val top = if (up) arrow else 0f
        val bottom = if (up) size.height else size.height - arrow
        val panel = Path().apply { addRoundRect(RoundRect(Rect(0f, top, size.width, bottom), CornerRadius(radius))) }
        if (arrowX == null) return Outline.Generic(panel)
        val half = 16.dp.toPx()
        val x = arrowX.toPx().coerceIn(radius + half, size.width - radius - half)
        val base = if (up) top else bottom
        val tip = if (up) 0f else size.height
        val point = Path().apply {
            moveTo(x - half, base)
            cubicTo(x - half * 0.55f, base, x - half * 0.3f, tip, x, tip)
            cubicTo(x + half * 0.3f, tip, x + half * 0.55f, base, x + half, base)
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, panel, point))
    }
}

/** The visible part of item [index] on the screen, for a list whose top left corner is at [origin] there. */
fun LazyListState.itemOnScreen(index: Int, origin: Offset): Rect? {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    val top = maxOf(item.offset, info.viewportStartOffset)
    val bottom = minOf(item.offset + item.size, info.viewportEndOffset - info.afterContentPadding)
    if (bottom <= top) return null
    return Rect(0f, top.toFloat(), info.viewportSize.width.toFloat(), bottom.toFloat())
        .translate(origin.x, origin.y - info.viewportStartOffset)
}

/**
 * A `UIContextMenuInteraction` menu: the app dims, the pressed [row] (its area on the screen) rises as a card and the
 * menu opens under it, or over it when it doesn't fit there. Rows are [DropdownMenuItem]s.
 */
@Composable
fun ContextMenu(onDismiss: () -> Unit, row: Rect?, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalFiberIrcColors.current
    val backdrop = LocalScreenBackdrop.current
    val press = LocalLastPress.current
    val target = remember { press.take() }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
    // A layer can be drawn into another window only as a render node.
    val lifted = row.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
    WindowLayer(onDismiss) { origin ->
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = shown.value * if (c.dark) 0.45f else 0.2f) })
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val area = row?.translate(-origin)
        if (area != null && lifted != null && backdrop != null) {
            Box(
                Modifier
                    .placedAt(area)
                    .graphicsLayer {
                        val scale = lerp(1f, 1f - LIFT_INSET.toPx() * 2 / size.width, shown.value)
                        scaleX = scale
                        scaleY = scale
                        shadowElevation = 16.dp.toPx() * shown.value
                        shape = RoundedCornerShape(LIFT_CORNER)
                        clip = true
                    }
                    .drawBehind {
                        drawRect(c.background)
                        translate(backdrop.origin.x - lifted.left, backdrop.origin.y - lifted.top) { drawLayer(backdrop.layer) }
                    },
            )
        }
        Layout(
            content = {
                CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
                    Column(
                        Modifier
                            .width(IntrinsicSize.Max)
                            .widthIn(min = 250.dp, max = 300.dp)
                            .graphicsLayer {
                                alpha = shown.value
                                val scale = lerp(0.85f, 1f, shown.value)
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = TransformOrigin(0.1f, 0.5f)
                            }
                            .pointerInput(Unit) { detectTapGestures {} }
                            .glass(Corners.menu, elevation = 20.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 10.dp),
                        content = content,
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { menus, constraints ->
            val gap = LIFT_GAP.roundToPx()
            val top = safe.calculateTopPadding().roundToPx() + gap
            val bottom = constraints.maxHeight - safe.calculateBottomPadding().roundToPx() - gap
            val point = target?.let { it.y - origin.y } ?: (constraints.maxHeight / 2f)
            val upper = ((area?.top ?: point) - gap).roundToInt()
            val lower = ((area?.bottom ?: point) + gap).roundToInt()
            val room = maxOf(upper - top, bottom - lower).coerceIn(0, bottom - top)
            val menu = menus.single().measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = maxOf(room, 200.dp.roundToPx())))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val y = if (lower + menu.height <= bottom) lower else upper - menu.height
                menu.place(LIFT_INSET.roundToPx(), y.coerceIn(top, maxOf(top, bottom - menu.height)))
            }
        }
    }
}

/** Fixed bounds in the window, in pixels. */
private fun Modifier.placedAt(area: Rect): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints.fixed(area.width.roundToInt(), area.height.roundToInt()))
    layout(placeable.width, placeable.height) { placeable.place(area.left.roundToInt(), area.top.roundToInt()) }
}

private val LIFT_INSET = 16.dp
private val LIFT_CORNER = 12.dp
private val LIFT_GAP = 12.dp
