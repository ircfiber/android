package com.kevinpostal.fiberirc.ui.media

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.media.UploadPayload
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * What an encrypted buffer's upload or snippet actually protects: the posted link and message travel encrypted,
 * the uploaded file (or snippet page) itself does not (web parity; uploads are never labelled end-to-end encrypted).
 */
const val ENCRYPTED_UPLOAD_NOTE =
    "Encryption is on: your message and the link are encrypted, but the uploaded file itself is not end-to-end " +
        "encrypted — anyone with the link can open it."

/**
 * Before an upload (ports `UploadViewController`, `ios/UI/Media/UploadViewController.swift:82-203`): a preview, the
 * file size, the file name (editable) and an optional message. Send hands both back (a blank name keeps the
 * suggested one); Cancel dismisses. The sheet closes on Send; the upload's progress shows in the composer's field.
 * [encrypted]: the buffer's lock isn't off, so [ENCRYPTED_UPLOAD_NOTE] is shown.
 */
@Composable
fun UploadConfirmScreen(
    payload: UploadPayload,
    encrypted: Boolean,
    onCancel: () -> Unit,
    onSend: (filename: String, message: String) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    var name by rememberSaveable(payload.file.path) { mutableStateOf(payload.filename) }
    var message by rememberSaveable(payload.file.path) { mutableStateOf("") }
    val messageFocus = remember { FocusRequester() }
    val send = {
        val trimmed = name.trim()
        onSend(trimmed.ifEmpty { payload.filename }, message)
    }
    LaunchedEffect(Unit) { runCatching { messageFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
        NavBar(
            title = "Upload",
            leading = { NavCloseButton(onCancel) },
            trailing = {
                NavTextButton(
                    "Send",
                    send,
                    Modifier.testTag("uploadSendButton"),
                    prominent = true,
                )
            },
        )
        Column(
            Modifier.fillMaxSize().imePadding().padding(Grid.margin),
            verticalArrangement = Arrangement.spacedBy(Grid.gutter),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Grid.tapTarget * 2, max = 240.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(c.panel),
                contentAlignment = Alignment.Center,
            ) {
                val preview = payload.preview
                if (preview != null) {
                    Image(
                        preview.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    )
                } else {
                    Icon(
                        if (payload.mime.startsWith("video/")) Icons.Outlined.Movie else Icons.Outlined.Description,
                        contentDescription = null,
                        tint = c.textSecondary,
                        modifier = Modifier.padding(vertical = Grid.section).size(48.dp),
                    )
                }
            }
            Text(
                Formatter.formatFileSize(context, payload.size),
                color = c.textSecondary,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Grid.unit))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text("File name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { runCatching { messageFocus.requestFocus() } }),
                modifier = Modifier.fillMaxWidth().testTag("uploadNameField"),
            )
            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                placeholder = { Text("Add a message") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.fillMaxWidth().focusRequester(messageFocus).testTag("uploadMessageField"),
            )
            if (encrypted) {
                Text(
                    ENCRYPTED_UPLOAD_NOTE,
                    color = c.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("uploadEncryptionNotice"),
                )
            }
        }
    }
}
