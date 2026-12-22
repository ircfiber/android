package com.kevinpostal.fiberirc.ui.management

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * A card row of the network editor: `NetworkEditorViewController`'s field cell with [label] on the leading edge and
 * the borderless value filling the rest, right-aligned like the iOS form (natural alignment for the auto-join row).
 * Without a label the value spans the row (the commands editor, mono and growing with its text).
 */
@Composable
internal fun FormRow(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    enabled: Boolean = true,
    placeholder: String? = null,
    secure: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    words: Boolean = false,
    singleLine: Boolean = true,
    mono: Boolean = false,
    alignEnd: Boolean = true,
    tag: String? = null,
    focus: FocusRequester? = null,
    onDone: (() -> Unit)? = null,
) {
    val c = LocalFiberIrcColors.current
    // iOS's text-field rows are 15 pt (bodyMedium here), in 44 dp rows; switch rows stay 17 pt and 52 dp.
    val style = MaterialTheme.typography.bodyMedium.copy(
        color = c.chatText,
        fontFamily = if (mono) FontFamily.Monospace else null,
        textAlign = if (alignEnd && singleLine) TextAlign.End else TextAlign.Start,
    )
    val field = @Composable {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
            enabled = enabled,
            readOnly = !enabled,
            textStyle = style,
            cursorBrush = SolidColor(c.link),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (secure) KeyboardType.Password else keyboard,
                capitalization = if (words) KeyboardCapitalization.Words else KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = if (alignEnd && singleLine) Alignment.CenterEnd else Alignment.CenterStart) {
                    if (value.isEmpty() && placeholder != null) {
                        Text(placeholder, style = style.copy(color = c.textTertiary))
                    }
                    inner()
                }
            },
        )
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .heightIn(min = if (singleLine) 44.dp else 88.dp)
            .padding(horizontal = Grid.margin, vertical = Grid.gutter)
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = if (label != null && singleLine) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (label != null) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = c.chatText, modifier = Modifier.padding(end = Grid.gutter, top = if (singleLine) 0.dp else 2.dp))
            Box(Modifier.weight(1f)) { field() }
        } else {
            Box(Modifier.weight(1f).padding(vertical = 2.dp)) { field() }
        }
    }
}

/** Registers [listener] with [client] while composed (the iOS screens' `addObserver` in `viewDidLoad`). */
@Composable
internal fun ObserveClient(client: IrcClient, listener: IrcClientListener) {
    DisposableEffect(client, listener) {
        client.addObserver(listener)
        onDispose { client.removeObserver(listener) }
    }
}

/** Medium date and short time, as IRCCloud shows topic and list-entry times (`ChannelInfoText.format`). */
internal fun mediumDateTime(t: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(t)
