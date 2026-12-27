package com.kevinpostal.fiberirc.ui.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcLockDecision
import com.kevinpostal.fiberirc.data.media.MediaApi
import com.kevinpostal.fiberirc.data.media.MediaUrls
import com.kevinpostal.fiberirc.data.media.Snippet
import com.kevinpostal.fiberirc.data.media.UploadFile
import androidx.compose.ui.input.key.*
import com.kevinpostal.fiberirc.ui.actions.canPost
import com.kevinpostal.fiberirc.ui.components.Button
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.OutlinedButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.ErrorDialog
import com.kevinpostal.fiberirc.ui.settings.rememberAlertState
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/**
 * A new text snippet (ports `SnippetEditorViewController`, IRCCloud's pastebin editor): a name (`snippet.txt`), a
 * syntax, the monospaced text and an optional message. Post Snippet saves it on the site and sends
 * `"<message> <snippet page>"` to [buffer]; Send as Messages sends the text line by line instead
 * ([Snippet.messageLines]). Both need text. [onSent] runs after either went out (the composer clears its draft),
 * then [onDismiss]. Presented as a page sheet over its caller.
 */
@Composable
fun SnippetEditorScreen(
    client: IrcClient,
    buffer: IrcBuffer,
    media: MediaApi,
    initialBody: String,
    onDismiss: () -> Unit,
    onSent: () -> Unit = {},
    initialName: String = Snippet.DEFAULT_NAME,
    snippetOnly: Boolean = false,
) {
    PageSheet(onDismiss) { SnippetEditorContent(client, buffer, media, initialBody, onDismiss, onSent, initialName, snippetOnly) }
}

@Composable
private fun SnippetEditorContent(
    client: IrcClient,
    buffer: IrcBuffer,
    media: MediaApi,
    initialBody: String,
    onDismiss: () -> Unit,
    onSent: () -> Unit,
    initialName: String,
    snippetOnly: Boolean,
) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alert = rememberAlertState()
    val focus = LocalFocusManager.current
    val bodyFocus = remember { FocusRequester() }
    var name by rememberSaveable { mutableStateOf(initialName) }
    var syntax by rememberSaveable { mutableStateOf(Snippet.syntax(initialName)) }
    // A picked document may be much larger than an Android saved-state transaction.
    var body by remember { mutableStateOf(initialBody) }
    var message by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var syntaxMenu by remember { mutableStateOf(false) }
    val hasText = body.isNotBlank()

    fun finish() {
        onSent()
        onDismiss()
    }

    fun sendLines() {
        if (!client.canPost(buffer)) {
            alert.show("Couldn't send messages", IllegalStateException("Join a connected chat before sending."))
            return
        }
        for (line in Snippet.messageLines(body)) client.sendInput(line, buffer)
        finish()
    }

    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) { if (initialBody.isEmpty()) runCatching { bodyFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().background(c.groupedBackground).onPreviewKeyEvent {
        if (!snippetOnly && hasText && !busy && it.type == KeyEventType.KeyDown && it.isCtrlPressed && it.key == Key.Enter) {
            sendLines()
            true
        } else false
    }) {
        NavBar(title = "Text Snippet", leading = { NavCloseButton(onDismiss) })
        Column(
            Modifier.fillMaxSize().imePadding().padding(Grid.margin),
            verticalArrangement = Arrangement.spacedBy(Grid.gutter),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { runCatching { bodyFocus.requestFocus() } }),
                    modifier = Modifier.weight(1f).testTag("snippetNameField"),
                )
                Box {
                    TextButton(onClick = { syntaxMenu = true }, modifier = Modifier.testTag("snippetSyntaxButton")) {
                        Text(syntax)
                        Icon(Icons.Filled.UnfoldMore, contentDescription = "Syntax", tint = c.link, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = syntaxMenu, onDismissRequest = { syntaxMenu = false }) {
                        for (s in Snippet.syntaxes) {
                            DropdownMenuItem(
                                text = { Text(s) },
                                onClick = {
                                    syntax = s
                                    syntaxMenu = false
                                },
                                trailingIcon = if (s == syntax) ({ Icon(Icons.Filled.Check, contentDescription = null) }) else null,
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                placeholder = { Text("Snippet") },
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().weight(1f).heightIn(min = 120.dp).focusRequester(bodyFocus).testTag("snippetBody"),
            )
            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                placeholder = { Text("Add a message") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("snippetMessageField"),
            )
            if (client.lockDecision(buffer.name) != IrcLockDecision.OFF) {
                Text(
                    ENCRYPTED_UPLOAD_NOTE.replace("uploaded file", "snippet"),
                    color = c.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("snippetEncryptionNotice"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                if (!snippetOnly) OutlinedButton(
                    enabled = hasText && !busy,
                    onClick = ::sendLines,
                    modifier = Modifier.weight(1f).heightIn(min = Grid.tapTarget).testTag("snippetSendLinesButton"),
                ) { Text("Send as Messages") }
                Button(
                    enabled = hasText && !busy,
                    onClick = {
                        if (!client.canPost(buffer)) {
                            alert.show("Couldn't post the snippet", IllegalStateException("Join a connected chat before posting."))
                            return@Button
                        }
                        busy = true
                        val trimmed = name.trim()
                        scope.launch {
                            media.createPastebin(
                                name = trimmed.ifEmpty { Snippet.DEFAULT_NAME },
                                body = body,
                                syntax = syntax,
                                networkId = client.settings.networkId,
                                buffer = buffer.name,
                            ).onSuccess { paste ->
                                if (!client.canPost(buffer)) {
                                    busy = false
                                    alert.show("Snippet saved", IllegalStateException("Chat disconnected. Insert the link from File Uploads after reconnecting."))
                                    return@onSuccess
                                }
                                client.sendMessage(UploadFile.message(message, MediaUrls.pasteUrl(paste.id, media.siteBase)), buffer, action = false)
                                finish()
                            }.onFailure {
                                busy = false
                                alert.show("Couldn't post the snippet", it)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = Grid.tapTarget).testTag("snippetPostButton"),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = c.onAccent)
                    } else {
                        Text("Post Snippet")
                    }
                }
            }
        }
    }
    ErrorDialog(alert)
}
