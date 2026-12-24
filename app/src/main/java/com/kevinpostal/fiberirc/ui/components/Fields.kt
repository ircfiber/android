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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** The small secondary caption over a field (LoginViewController's field labels). */
@Composable
fun FieldCaption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalFiberIrcColors.current.textSecondary)
}

/**
 * A form field: white, with a hairline border and square-ish corners, its [label] (or [placeholder]) shown while it is
 * empty. Inside an [AlertDialog] it is the alert's borderless capsule. Named after the Material3 field it replaces.
 */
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
    val shape = when {
        !inAlert -> Corners.field
        singleLine -> Corners.capsule
        else -> RoundedCornerShape(22.dp)
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.semantics(mergeDescendants = true) {},
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle.copy(color = c.heading),
        cursorBrush = SolidColor(c.link),
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        decorationBox = { inner ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(shape)
                    .background(if (inAlert) c.fillStrong else c.field)
                    .then(
                        if (inAlert && !isError) Modifier
                        else Modifier.border(1.dp, if (isError) c.error else c.border, shape),
                    ),
            ) {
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

/** `UISearchBar`: a glass capsule with the magnifier and a clear button, for a [NavBar]'s `below` slot. */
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
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = placeholder },
        textStyle = textStyle.copy(color = c.heading),
        cursorBrush = SolidColor(c.link),
        singleLine = true,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(Grid.tapTarget)
                    .clip(Corners.capsule)
                    .background(c.glassButton)
                    .border(0.5.dp, c.glassEdge, Corners.capsule)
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
                        modifier = Modifier.clip(Corners.capsule).clickable(role = Role.Button) { onValueChange("") }.size(20.dp),
                    )
                }
            }
        },
    )
}
