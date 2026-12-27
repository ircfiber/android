package com.kevinpostal.fiberirc.ui.media

import android.os.SystemClock
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.IrcLockDecision
import com.kevinpostal.fiberirc.ui.actions.Batch
import com.kevinpostal.fiberirc.ui.actions.Transfer
import com.kevinpostal.fiberirc.ui.actions.Uploads
import com.kevinpostal.fiberirc.ui.components.*
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.delay

const val ENCRYPTED_UPLOAD_NOTE =
    "Encryption is on: your message and the link are encrypted, but the uploaded file itself is not end-to-end " +
        "encrypted — anyone with the link can open it."

@Composable
private fun TransferRow(t: Transfer, editing: Boolean, retry: () -> Unit, remove: () -> Unit) {
    val file = t.payload
    val colors = LocalFiberIrcColors.current
    var stalled by remember { mutableStateOf(false) }
    LaunchedEffect(t.status, t.error, t.lastProgress) {
        stalled = false
        if (t.status == "Uploading" && t.error == null) {
            delay(10_000)
            stalled = SystemClock.elapsedRealtime() - t.lastProgress >= 10_000
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        file.preview?.let { Image(it.asImageBitmap(), null, Modifier.size(72.dp).padding(end = Grid.gutter)) }
        Column(Modifier.weight(1f)) {
            Text(t.name, color = colors.heading)
            Text(Formatter.formatFileSize(LocalContext.current, file.size) + " · " + when {
                t.error != null -> t.error
                stalled -> "Stalled"
                t.status != "Uploading" -> t.status
                t.progress >= 1f -> "Finishing"
                else -> "Uploading ${(100 * t.progress).toInt()}%"
            }, color = if (t.error != null) colors.offlineError else colors.textSecondary)
        }
        if (t.error != null) TextButton(onClick = retry) { Text("Retry") }
        TextButton(onClick = remove, destructive = true) { Text("Remove") }
    }
    if (editing && (file.mime.startsWith("video/") || file.mime == "image/webp")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(t.gif, { t.gif = it })
            Text(if (file.mime == "image/webp") "Convert to GIF" else "Send as GIF", color = colors.chatText)
        }
    }
}

@Composable
internal fun UploadConfirmScreen(batch: Batch, uploads: Uploads, onCancel: () -> Unit, onSend: () -> Unit, onArt: () -> Unit) {
    val c = LocalFiberIrcColors.current
    Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
        NavBar(title = "Upload", leading = { NavCloseButton(onCancel) }, trailing = {
            NavTextButton("Send", onSend, Modifier.testTag("uploadSendButton"), prominent = true)
        })
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(Grid.margin),
            verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
            Text("To ${batch.buffer.name}", color = c.heading)
            if (batch.client.lockDecision(batch.buffer.name) != IrcLockDecision.OFF) {
                Text(ENCRYPTED_UPLOAD_NOTE, Modifier.testTag("uploadEncryptionNotice"), color = c.textSecondary)
            }
            for (entry in batch.entries.toList()) key(entry) {
                TransferRow(entry, true, { uploads.retry(entry) }) {
                    uploads.discard(entry)
                    if (batch.entries.isEmpty()) onCancel()
                }
            }
            batch.entries.singleOrNull()?.let { entry ->
                OutlinedTextField(entry.name, { entry.name = it }, Modifier.fillMaxWidth().testTag("uploadNameField"),
                    label = { Text("Choose a file name") }, singleLine = true)
                if (entry.payload.mime.startsWith("image/")) TextButton(onClick = onArt) { Text("Convert to IRC") }
            }
            OutlinedTextField(batch.caption, { batch.caption = it }, Modifier.fillMaxWidth().testTag("uploadMessageField"),
                placeholder = { Text("Add a message") }, maxLines = 5)
        }
    }
}

@Composable
internal fun TransferCenter(uploads: Uploads) {
    fun hide() { uploads.showing = false }
    if (uploads.showing) PageSheet(onDismiss = ::hide) {
        Column(Modifier.fillMaxSize().background(LocalFiberIrcColors.current.groupedBackground)) {
            NavBar("Transfers", leading = { NavCloseButton(::hide, label = "Hide") })
            Column(Modifier.verticalScroll(rememberScrollState()).padding(Grid.margin)) {
                if (uploads.active.isEmpty()) Text("No active transfers")
                for (entry in uploads.active.toList()) key(entry) {
                    Text("To ${entry.batch.buffer.name}")
                    TransferRow(entry, false, { uploads.retry(entry) }) { uploads.discard(entry) }
                }
                if (uploads.active.any { it.error != null }) TextButton(onClick = {
                    uploads.active.filter { it.error != null }.forEach(uploads::retry)
                }) { Text("Retry failed uploads") }
                TextButton(onClick = {
                    uploads.active.toList().forEach { uploads.discard(it, flush = false) }; hide()
                }, destructive = uploads.active.isNotEmpty()) { Text(if (uploads.active.isEmpty()) "Close" else "Cancel all") }
            }
        }
    }
    uploads.failed?.takeUnless { uploads.showing }?.let { t ->
        AlertDialog(onDismissRequest = { uploads.failed = null }, title = { Text("Upload failed") },
            text = { AlertMessage("${t.name} · ${t.batch.buffer.name}: ${t.error}") },
            dismissButton = { TextButton(onClick = { uploads.discard(t) }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { uploads.retry(t) }) { Text("Try Again") } })
    }
    uploads.notice?.let { text ->
        AlertDialog(onDismissRequest = { uploads.notice = null }, text = { AlertMessage(text) },
            title = { Text("Transfers") }, confirmButton = { TextButton(onClick = { uploads.notice = null }) { Text("OK") } })
    }
}
