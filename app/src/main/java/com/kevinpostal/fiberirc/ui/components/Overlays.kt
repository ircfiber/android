package com.kevinpostal.fiberirc.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** How far iOS dims the screen behind an alert or sheet. */
private const val DIM = 0.24f

/** Which part of an [AlertDialog] a control is in: buttons and fields draw as the alert's own there. */
enum class AlertRole { BODY, PLAIN, CONFIRM }

val LocalAlertRole = staticCompositionLocalOf<AlertRole?> { null }

/**
 * `UIAlertController`'s alert: a rounded panel with a leading title and message over capsule buttons, side by side when
 * two short ones fit, else stacked with the confirming one first. Takes Material3 `AlertDialog`'s slots: put bare
 * [TextButton]s in the button slots (several confirming ones as siblings, not in a Row), `destructive = true` for red.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    val c = LocalFiberIrcColors.current
    Dialog(onDismissRequest, properties) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(DIM) }
        Column(
            modifier.widthIn(max = 320.dp).fillMaxWidth().glass(Corners.alert, fill = c.glassSolid, elevation = 24.dp).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(Grid.gutter),
        ) {
            if (title != null) {
                CompositionLocalProvider(LocalContentColor provides c.heading, LocalTextStyle provides MaterialTheme.typography.titleMedium) {
                    Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp).semantics { heading() }) { title() }
                }
            }
            if (text != null) {
                CompositionLocalProvider(
                    LocalAlertRole provides AlertRole.BODY,
                    LocalContentColor provides c.textSecondary,
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                ) {
                    // Focus the first input in the body, never a confirmation button.
                    val firstInput = remember { FocusRequester() }
                    Column(
                        Modifier.weight(1f, fill = false).fillMaxWidth().focusRequester(firstInput),
                        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
                    ) { text() }
                    LaunchedEffect(firstInput) { firstInput.requestFocus() }
                }
            }
            AlertButtons(confirmButton, dismissButton ?: {}, Modifier.padding(top = Grid.gutter))
        }
    }
}

/** The message lines of an alert's body, on the title's text edge (fields and buttons span the panel). */
@Composable
fun AlertMessage(text: String, color: Color = Color.Unspecified) {
    Text(text, color = color, modifier = Modifier.padding(horizontal = 14.dp))
}

@Composable
private fun AlertButtons(confirm: @Composable () -> Unit, dismiss: @Composable () -> Unit, modifier: Modifier) {
    Layout(
        contents = listOf(
            { CompositionLocalProvider(LocalAlertRole provides AlertRole.CONFIRM, content = confirm) },
            { CompositionLocalProvider(LocalAlertRole provides AlertRole.PLAIN, content = dismiss) },
        ),
        modifier = modifier.fillMaxWidth(),
    ) { (confirms, dismisses), constraints ->
        val gap = Grid.gutter.roundToPx()
        val width = constraints.maxWidth
        val half = (width - gap) / 2
        val pair = confirms.size == 1 && dismisses.size == 1 &&
            (confirms + dismisses).all { it.maxIntrinsicWidth(Constraints.Infinity) <= half }
        if (pair) {
            val box = Constraints.fixedWidth(half)
            val d = dismisses.single().measure(box)
            val y = confirms.single().measure(box)
            layout(width, maxOf(d.height, y.height)) {
                d.placeRelative(0, 0)
                y.placeRelative(width - half, 0)
            }
        } else {
            val placed = (confirms + dismisses).map { it.measure(Constraints.fixedWidth(width)) }
            layout(width, (placed.sumOf { it.height } + gap * (placed.size - 1)).coerceAtLeast(0)) {
                var y = 0
                for (p in placed) {
                    p.placeRelative(0, y)
                    y += p.height + gap
                }
            }
        }
    }
}

/** A `UIMenu`: a rounded glass panel by its anchor. Rows are [DropdownMenuItem]s, groups split by [MenuSeparator]s. */
@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(min = 220.dp, max = 300.dp),
        offset = offset,
        shape = Corners.menu,
        containerColor = c.glassSolid,
        tonalElevation = 0.dp,
        // As much as a pop-up window leaves room for.
        shadowElevation = 8.dp,
        border = BorderStroke(0.5.dp, c.glassEdge),
        content = content,
    )
}

/** A [DropdownMenu] row: icon, title, and a trailing mark (a checkmark, a submenu chevron). */
@Composable
fun DropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = Grid.unit)
            .alpha(if (enabled) 1f else 0.4f),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (destructive) c.error else c.heading,
            LocalTextStyle provides MaterialTheme.typography.bodyLarge,
        ) {
            leadingIcon?.let { Box(Modifier.size(22.dp), propagateMinConstraints = true) { it() } }
            Box(Modifier.weight(1f)) { text() }
            trailingIcon?.let { Box(Modifier.size(20.dp), propagateMinConstraints = true) { it() } }
        }
    }
}

/** The line between two groups of a menu. */
@Composable
fun MenuSeparator() = Separator(Modifier.padding(vertical = Grid.gutter), start = 22.dp, end = 22.dp)

/** Whether the content is on a [PageSheet]: its [NavBar] then sits below the sheet's corners, not the status bar. */
val LocalInSheet = staticCompositionLocalOf { false }

/**
 * `UISheetPresentationController`'s page sheet: the screen it was opened from stays dimmed behind its rounded top edge.
 * Dragging it down or Back calls [onDismiss]; while [canDismiss] is false it stays up then, as with
 * `isModalInPresentation`. Its screen brings its own [NavBar] (✕ or ✓ to close). A [medium] one covers half the screen
 * and has a grabber instead of a bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageSheet(onDismiss: () -> Unit, medium: Boolean = false, canDismiss: () -> Boolean = { true }, content: @Composable () -> Unit) {
    val c = LocalFiberIrcColors.current
    val dismiss by rememberUpdatedState(onDismiss)
    val dismissible by rememberUpdatedState(canDismiss)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { value ->
                (value != SheetValue.Hidden || dismissible()).also { allowed -> if (!allowed) dismiss() }
            },
        ),
        shape = Corners.sheet,
        containerColor = c.groupedBackground,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = DIM),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(if (medium) 0.52f else 0.94f).navigationBarsPadding()) {
            if (medium) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = 5.dp).size(36.dp, 5.dp).background(c.fillStrong, Corners.capsule))
            }
            CompositionLocalProvider(LocalInSheet provides true, LocalBottomBarInset provides 0.dp, LocalGlassBackdrop provides null, content = content)
        }
    }
}

/** iOS's hub toast: a pill with the message and an optional action ("Undo"). */
@Composable
fun ToastPill(data: SnackbarData, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier
            .padding(horizontal = Grid.margin)
            .glass(RoundedCornerShape(18.dp), fill = c.inputArea)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Grid.margin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(data.visuals.message, color = c.textPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
        data.visuals.actionLabel?.let { label ->
            Box(
                Modifier.clip(Corners.capsule).clickable(role = Role.Button) { data.performAction() }.defaultMinSize(minHeight = 28.dp).background(Color.Transparent),
                contentAlignment = Alignment.Center,
            ) { Text(label, color = c.link, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
