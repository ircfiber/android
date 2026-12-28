package com.kevinpostal.fiberirc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.theme.Appearance
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.FiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** The small secondary caption over a field (LoginViewController's field labels). */
@Composable
fun FieldCaption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalFiberIrcColors.current.textSecondary)
}

/** Shared inset strokes; neither focus nor theme changes the measured editor height. */
@Composable
internal fun Modifier.inputFrame(
    c: FiberIrcColors,
    focused: Boolean,
    overGlass: Boolean = false,
    isError: Boolean = false,
): Modifier {
    val outlined = when {
        isError -> border(1.5.dp, c.error, c.inputShape)
        c.classic -> classicBevel(c, recessed = true, focused = focused)
        focused -> border(1.5.dp, c.focus, c.inputShape)
        else -> border(1.dp, c.inputPillBorder, c.inputShape)
    }
    val field = if (overGlass) outlined.glass(c.inputShape, fill = c.inputPill.copy(alpha = 0.9f))
        else outlined.clip(c.inputShape).background(c.field)
    if (!focused || isError) return field
    val bottom = when (c.theme) {
        Appearance.GRUVBOX -> 3.dp
        Appearance.MONOKAI -> 2.dp
        else -> return field
    }
    return field.drawBehind {
        val height = bottom.toPx()
        drawRect(c.focus, Offset(0f, size.height - height), Size(size.width, height))
    }
}

/** A themed form field, or the alert's borderless capsule inside an [AlertDialog]. */
@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
) {
    val c = LocalFiberIrcColors.current
    val inAlert = LocalAlertRole.current != null
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.semantics(mergeDescendants = true) {},
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle.copy(color = c.heading),
        cursorBrush = SolidColor(c.focus),
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        decorationBox = { inner ->
            val frame = if (inAlert && !c.classic) {
                val shape = if (singleLine) Corners.capsule else RoundedCornerShape(22.dp)
                Modifier.clip(shape).background(c.fillStrong)
                    .then(if (isError) Modifier.border(1.dp, c.error, shape) else Modifier)
            } else Modifier.inputFrame(c, focused, isError = isError)
            Column(Modifier.fillMaxWidth().then(frame)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = Grid.tapTarget)
                        .padding(horizontal = if (inAlert) 16.dp else Grid.margin, vertical = 10.dp)
                        .alpha(if (enabled) 1f else 0.5f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    leadingIcon?.let { Box(Modifier.padding(end = Grid.gutter)) { it() } }
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) {
                            CompositionLocalProvider(LocalContentColor provides c.textTertiary, LocalTextStyle provides textStyle.copy(color = c.textTertiary)) {
                                (placeholder ?: label)?.invoke()
                            }
                        }
                        inner()
                    }
                    trailingIcon?.let { Box(Modifier.padding(start = Grid.gutter)) { it() } }
                }
                if (supportingText != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides if (isError) c.error else c.textSecondary,
                        LocalTextStyle provides MaterialTheme.typography.bodySmall,
                    ) {
                        Box(Modifier.padding(start = Grid.unit, end = Grid.unit, top = Grid.unit)) { supportingText() }
                    }
                }
            }
        },
    )
}

/** Search field with magnifier and clear button, for a [NavBar]'s `below` slot. */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: () -> Unit = {},
) {
    val c = LocalFiberIrcColors.current
    val textStyle = MaterialTheme.typography.bodyLarge
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.onFocusChanged { focused = it.isFocused }
            .semantics(mergeDescendants = true) { contentDescription = placeholder },
        textStyle = textStyle.copy(color = c.heading),
        cursorBrush = SolidColor(c.focus),
        singleLine = true,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(Grid.tapTarget)
                    .inputFrame(c, focused)
                    .padding(horizontal = Grid.margin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = c.heading, modifier = Modifier.size(22.dp))
                Box(Modifier.weight(1f).padding(horizontal = Grid.gutter)) {
                    if (value.isEmpty()) Text(placeholder, style = textStyle, color = c.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                if (value.isNotEmpty()) {
                    Icon(
                        Icons.Rounded.Cancel,
                        contentDescription = "Clear text",
                        tint = c.textTertiary,
                        modifier = Modifier.clip(c.buttonShape).clickable(role = Role.Button) { onValueChange("") }.size(20.dp),
                    )
                }
            }
        },
    )
}
