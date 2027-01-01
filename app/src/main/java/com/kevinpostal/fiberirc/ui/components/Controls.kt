package com.kevinpostal.fiberirc.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.FiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.contrastRatio
import kotlin.math.min

// The app's controls, drawn like the iOS app's. Those that stand in for a Material3 component keep its name and
// parameters: import them from here instead of `androidx.compose.material3`.

internal val FiberIrcColors.buttonShape: Shape
    get() = if (classic) RectangleShape else Corners.capsule

/** Draw inside the measured bounds so classic controls keep the same tap targets and baselines. */
internal fun Modifier.classicBevel(c: FiberIrcColors, recessed: Boolean = false, focused: Boolean = false): Modifier {
    if (!c.classic) return this
    return drawWithContent {
        drawContent()
        val shade = Color(0xff555555)
        val upper = if (recessed) shade else Color.White
        val lower = if (recessed) Color.White else shade
        val edge = if (recessed) 2.dp.toPx() else 1.dp.toPx()
        drawRect(upper, size = Size(size.width, edge))
        drawRect(upper, size = Size(edge, size.height))
        drawRect(lower, Offset(0f, size.height - edge), Size(size.width, edge))
        drawRect(lower, Offset(size.width - edge, 0f), Size(edge, size.height))
        if (recessed) {
            val stroke = if (focused) 1.5.dp.toPx() else 1.dp.toPx()
            val inset = edge + stroke / 2
            val ink = if (focused) c.focus else c.inputPillBorder
            drawRect(ink, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2), style = Stroke(stroke))
        }
    }
}

internal fun DrawScope.leadingMark(color: Color) {
    val width = 3.dp.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
    drawRect(color, Offset(x, 0f), Size(width, size.height))
}

/** A hairline between rows, inset from the leading (and optionally trailing) edge. */
@Composable
fun Separator(modifier: Modifier = Modifier, start: Dp = 0.dp, end: Dp = 0.dp, color: Color = LocalFiberIrcColors.current.separator) {
    Box(modifier.padding(start = start, end = end).fillMaxWidth().height(1.dp).background(color))
}

/** `UISwitch`: a 64×28 capsule with a wide thumb; the accent when on. A null [onCheckedChange] only shows the state. */
@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalFiberIrcColors.current.accent,
) {
    val c = LocalFiberIrcColors.current
    val track by animateColorAsState(if (checked) tint else c.fillStrong, tween(180), label = "switchTrack")
    val x by animateDpAsState(if (checked) 23.dp else 2.dp, tween(180), label = "switchThumb")
    Box(
        modifier
            .then(
                if (onCheckedChange == null) Modifier
                else Modifier.toggleable(checked, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onCheckedChange),
            )
            .alpha(if (enabled) 1f else 0.4f)
            .size(64.dp, 28.dp)
            .clip(c.buttonShape)
            .background(track)
            .classicBevel(c),
        contentAlignment = Alignment.CenterStart,
    ) {
        val thumb = if (checked && tint == c.accent) c.onAccent else Color.White
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.roundToPx(), 0) }.size(39.dp, 24.dp).shadow(1.dp, c.buttonShape).background(thumb))
    }
}

/** A quiet track with the selected segment in the theme accent. */
@Composable
fun SegmentedControl(options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Row(modifier.fillMaxWidth().height(32.dp).clip(c.buttonShape).background(c.fill).padding(2.dp)) {
        options.forEachIndexed { i, option ->
            val on = i == selectedIndex
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(if (on) Modifier.shadow(if (c.dark) 0.dp else 1.dp, c.buttonShape).background(c.accent) else Modifier.clip(c.buttonShape))
                    .classicBevel(c)
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .semantics { selected = on },
                contentAlignment = Alignment.Center,
            ) {
                Text(option, color = if (on) c.onAccent else c.heading, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A filter capsule: filled when [selected], plain link text otherwise. */
@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier
            .height(28.dp)
            .clip(c.buttonShape)
            .background(if (selected) c.accent else Color.Transparent)
            .classicBevel(c)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = Grid.margin)
            .alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Content(if (selected) c.onAccent else c.link, 13, FontWeight.Normal) { label() }
    }
}

@Composable
private fun Content(color: Color, size: Int, weight: FontWeight, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides color,
        LocalTextStyle provides MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, fontWeight = weight, lineHeight = (size + 5).sp),
        content = content,
    )
}

@Composable
private fun CapsuleButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    compact: Boolean,
    fill: Color,
    contentColor: Color,
    weight: FontWeight,
    shape: Shape = Corners.capsule,
    content: @Composable RowScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier
            .defaultMinSize(minHeight = if (compact) 28.dp else Grid.tapTarget)
            .clip(if (c.classic) RectangleShape else shape)
            .background(fill)
            .classicBevel(c)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = Grid.unit)
            .alpha(if (enabled) 1f else 0.45f),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Content(contentColor, if (compact) 15 else 17, weight) { content() }
    }
}

/** A filled button in the theme accent or in [color]. [compact] is the 28dp inline size. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    color: Color = Color.Unspecified,
    shape: Shape = Corners.capsule,
    content: @Composable RowScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val fill = if (color == Color.Unspecified) c.accent else color
    CapsuleButton(
        onClick, modifier, enabled, compact,
        fill = if (enabled) fill else c.fill,
        contentColor = when {
            !enabled -> c.textTertiary
            fill == c.accent -> c.onAccent
            contrastRatio(fill, Color.White) >= 4.5 -> Color.White
            else -> Color.Black
        },
        weight = FontWeight.Medium,
        shape = shape,
        content = content,
    )
}

/** `UIButton.Configuration.gray`: a quiet capsule. [destructive] colours its text red. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    CapsuleButton(onClick, modifier, enabled, compact, fill = c.fill, contentColor = if (destructive) c.error else c.link, weight = FontWeight.Medium, content = content)
}

/**
 * A plain text button in the link colour ([destructive]: red). Inside an [AlertDialog] it draws itself as one of the
 * alert's capsules, filled when it is the confirming action.
 */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val role = LocalAlertRole.current
    if (role != null) {
        val filled = role == AlertRole.CONFIRM && !destructive && enabled
        Row(
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(c.buttonShape)
                .background(if (filled) c.accent else c.fillStrong)
                .classicBevel(c)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = Grid.margin, vertical = Grid.unit)
                .alpha(if (enabled) 1f else 0.4f),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Content(if (filled) c.onAccent else if (destructive) c.error else c.heading, 17, FontWeight.Medium) { content() }
        }
        return
    }
    Row(
        modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(c.buttonShape)
            .classicBevel(c)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Grid.gutter)
            .alpha(if (enabled) 1f else 0.4f),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Content(if (destructive) c.error else c.link, 17, FontWeight.Normal) { content() }
    }
}

/** A selection mark: `checkmark.circle.fill` or an empty circle. A null [onCheckedChange] only shows the state. */
@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = LocalFiberIrcColors.current
    Box(
        modifier
            .then(if (onCheckedChange == null) Modifier else Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange))
            .alpha(if (enabled) 1f else 0.4f)
            .padding(10.dp)
            .size(24.dp)
            .clip(c.buttonShape)
            .then(if (checked) Modifier.background(c.accent) else Modifier.border(1.5.dp, c.textTertiary, c.buttonShape))
            .classicBevel(c),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(16.dp))
    }
}

/** `UIStepper`: − and + in one quiet capsule. */
@Composable
fun Stepper(onDecrement: () -> Unit, onIncrement: () -> Unit, modifier: Modifier = Modifier, canDecrement: Boolean = true, canIncrement: Boolean = true, label: String = "") {
    val c = LocalFiberIrcColors.current
    Row(modifier.size(94.dp, 32.dp).clip(c.buttonShape).background(c.fill).classicBevel(c), verticalAlignment = Alignment.CenterVertically) {
        for (up in listOf(false, true)) {
            val on = if (up) canIncrement else canDecrement
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(enabled = on, role = Role.Button, onClick = if (up) onIncrement else onDecrement)
                    .semantics { contentDescription = "${if (up) "Increment" else "Decrement"} $label".trim() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (up) Icons.Rounded.Add else Icons.Rounded.Remove, contentDescription = null, tint = c.heading, modifier = Modifier.size(20.dp).alpha(if (on) 1f else 0.3f))
            }
            if (!up) Box(Modifier.size(1.dp, 18.dp).background(c.separator))
        }
    }
}

/** `UISlider`: a thin track, filled up to a wide white thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val c = LocalFiberIrcColors.current
    val sliderState = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    sliderState.value = value
    androidx.compose.material3.Slider(
        state = sliderState,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Box(Modifier.size(38.dp, 24.dp).shadow(3.dp, Corners.capsule).background(Color.White)) },
        track = { state ->
            SliderDefaults.Track(
                state,
                modifier = Modifier.height(6.dp),
                colors = SliderDefaults.colors(activeTrackColor = c.accent, inactiveTrackColor = c.fillStrong),
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 0.dp,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
            )
        },
    )
}

/** `UIActivityIndicatorView`: eight fading spokes. */
@Composable
fun CircularProgressIndicator(modifier: Modifier = Modifier, color: Color = LocalFiberIrcColors.current.textSecondary) {
    val step by rememberInfiniteTransition(label = "spinner")
        .animateFloat(0f, 8f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "spinnerStep")
    Box(
        modifier
            .defaultMinSize(20.dp, 20.dp)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }
            .drawBehind {
                val r = min(size.width, size.height) / 2
                val stroke = r * 0.24f
                for (i in 0 until 8) {
                    val age = ((step.toInt() - i) % 8 + 8) % 8
                    rotate(i * 45f) {
                        drawLine(
                            color.copy(alpha = color.alpha * (1f - age * 0.11f)),
                            Offset(center.x, center.y - r + stroke / 2),
                            Offset(center.x, center.y - r * 0.52f),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            },
    )
}

/** `UIProgressView`; indeterminate without [progress]. */
@Composable
fun LinearProgressIndicator(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val c = LocalFiberIrcColors.current
    val m = modifier.height(4.dp).clip(Corners.capsule)
    if (progress == null) androidx.compose.material3.LinearProgressIndicator(m, color = c.link, trackColor = c.fill)
    else androidx.compose.material3.LinearProgressIndicator(progress, m, color = c.link, trackColor = c.fill, gapSize = 0.dp, drawStopIndicator = {})
}

/** A leading icon and its text, spaced as UIKit does in filled and gray buttons. */
@Composable
fun RowScope.ButtonLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
    Spacer(Modifier.width(Grid.gutter))
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
