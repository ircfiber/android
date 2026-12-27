package com.kevinpostal.fiberirc.ui.actions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.BackHand
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DisabledByDefault
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.ClientTagFeatures
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.irc.IrcSendState
import com.kevinpostal.fiberirc.ui.chat.EncryptedRowText
import com.kevinpostal.fiberirc.ui.components.ContextMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.MenuSeparator
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/**
 * IRCCloud's long-press on a message (ports `ios/UI/Actions/MessageMenu.swift` for which items a line gets and
 * `BufferViewController`'s `menuAction`/`confirmDeleteMessage`/`confirmClearBacklog` for what they do).
 */
object MessageMenu {
    enum class Item {
        RETRY_SEND, DISCARD_SEND,
        COPY_URL, SHARE_URL, CLOSE_PREVIEW, COPY_MESSAGE, REPLY, EDIT_MESSAGE, DELETE_MESSAGE, REPORT, BLOCK, CLEAR_BACKLOG,
    }


    /**
     * `onURL`: the press is on a URL in the line; `preview`: on one of its inline previews (its URL, and Close
     * Preview). `clearBacklog`: the buffer's network belongs to the account (the site clears its history).
     * `heldSend`: the line is your own send still held for its lock decision ([IrcClient.isHeldSend]).
     */
    fun items(
        line: IrcLine,
        ownNick: String,
        onURL: Boolean,
        preview: Boolean = false,
        features: ClientTagFeatures,
        clearBacklog: Boolean,
        heldSend: Boolean = false,
    ): List<Item> {
        val items = ArrayList<Item>()
        // Your own encrypted send that didn't (certainly) go out: retry with fresh ciphertext, or let it go. An
        // uncertain one is never offered a retry (it may already have been delivered); one still held for its lock
        // decision can be dropped.
        when (line.send) {
            is IrcSendState.Failed -> items += listOf(Item.RETRY_SEND, Item.DISCARD_SEND)
            is IrcSendState.Uncertain -> items += Item.DISCARD_SEND
            IrcSendState.Sending -> if (heldSend) items += Item.DISCARD_SEND
            null -> Unit
        }
        if (preview) {
            items += listOf(Item.COPY_URL, Item.SHARE_URL, Item.CLOSE_PREVIEW)
        } else if (onURL) {
            items += listOf(Item.COPY_URL, Item.SHARE_URL)
        }
        items += Item.COPY_MESSAGE
        val sender = line.sender.orEmpty()
        val own = sender.isNotEmpty() && sender.equals(ownNick, ignoreCase = true)
        val live = line.msgid != null && !line.redacted
        val said = line.kind == IrcLineKind.MESSAGE || line.kind == IrcLineKind.ACTION
        if (live && said && features.reply) items += Item.REPLY
        if (own && live && line.kind == IrcLineKind.MESSAGE && features.edit) items += Item.EDIT_MESSAGE
        if (sender.isNotEmpty() && live && (said || line.kind == IrcLineKind.NOTICE) && features.redact) items += Item.DELETE_MESSAGE
        if (sender.isNotEmpty() && !own && (said || line.kind == IrcLineKind.NOTICE)) items += listOf(Item.REPORT, Item.BLOCK)
        if (clearBacklog) items += Item.CLEAR_BACKLOG
        return items
    }

}

/**
 * What was long-pressed: a line (or art row), the URL under the press if any, or one of its inline previews. [row] is
 * the pressed row's area on the screen, which the menu lifts.
 */
data class MessageMenuTarget(val line: IrcLine, val url: String? = null, val preview: Boolean = false, val row: Rect? = null)

/** One per chat screen: rows call [open] on long-press; [MessageMenuHost] shows the menu and its confirmations. */
@Stable
class MessageMenuState {
    internal sealed interface Step {
        data class Menu(val target: MessageMenuTarget) : Step
        data class React(val msgid: String) : Step
        data class ConfirmDelete(val msgid: String) : Step
        data object ConfirmClearBacklog : Step
    }

    internal var step: Step? by mutableStateOf(null)

    fun open(target: MessageMenuTarget) {
        step = Step.Menu(target)
    }

    fun dismiss() {
        step = null
    }
}

@Composable
fun rememberMessageMenuState(): MessageMenuState = remember { MessageMenuState() }

/**
 * Hosts [state]'s menu for [buffer] of [client]. The chat owns the composer and the thread view, so it supplies
 * [onReply] (open the line's thread, or focus the composer inside one), [onEdit] (load the line into the composer
 * as a `+draft/edit`) and [onPreviewClosed] (rebuild rows after the URL joined `buffer.hiddenMedia`). Clear Backlog
 * removes only rows through the server-confirmed boundary.
 */
@Composable
fun MessageMenuHost(
    state: MessageMenuState,
    client: IrcClient,
    buffer: IrcBuffer,
    moderation: ModerationController,
    onReply: (IrcLine) -> Unit,
    onQuote: (IrcLine) -> Unit,
    onPrivateReply: (IrcLine) -> Unit,
    onEdit: (IrcLine) -> Unit,
    onPreviewClosed: (url: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (val step = state.step) {
        null -> Unit
        is MessageMenuState.Step.React -> EmojiPicker("More reactions",
            onDismiss = state::dismiss,
            onPick = { client.toggleReaction(buffer, step.msgid, it, addOnly = true); state.dismiss() },
        )
        is MessageMenuState.Step.Menu -> {
            val (line, url, preview, row) = step.target
            val networkId = client.settings.networkId
            val items = MessageMenu.items(
                line = line,
                ownNick = client.nick,
                onURL = url != null,
                preview = preview,
                features = client.clientTagFeatures,
                clearBacklog = networkId.isNotEmpty(),
                heldSend = client.isHeldSend(line),
            )
            val nick = line.sender.orEmpty()
            val actions = items.mapNotNull { item ->
                when (item) {
                    MessageMenu.Item.RETRY_SEND -> SheetAction("Retry Sending", icon = Icons.Rounded.Refresh) {
                        if (!client.retryOwnSend(line, buffer)) {
                            moderation.showError("Not sent", IllegalStateException("Check the connection, identity, membership and encryption lock."))
                        }
                    }
                    MessageMenu.Item.DISCARD_SEND -> SheetAction(
                        if (line.send is IrcSendState.Uncertain) "Dismiss" else "Remove unsent message",
                        destructive = true,
                        icon = Icons.Outlined.Cancel,
                    ) { client.discardOwnSend(line, buffer) }
                    MessageMenu.Item.COPY_URL -> url?.let {
                        SheetAction("Copy URL", icon = Icons.Outlined.Link) { copyText(context, "URL", it) }
                    }
                    MessageMenu.Item.SHARE_URL -> url?.let {
                        SheetAction("Share URL", icon = Icons.Outlined.IosShare) { shareText(context, it) }
                    }
                    MessageMenu.Item.CLOSE_PREVIEW -> url?.let {
                        SheetAction("Close Preview", icon = Icons.Outlined.VisibilityOff) {
                            buffer.hiddenMedia.add(it)
                            onPreviewClosed(it)
                        }
                    }
                    MessageMenu.Item.COPY_MESSAGE -> SheetAction("Copy text", icon = Icons.Outlined.ContentCopy) {
                        copyText(context, "Message", line.text)
                    }
                    MessageMenu.Item.REPLY -> SheetAction("Reply", icon = Icons.AutoMirrored.Outlined.Reply) { onReply(line) }
                    MessageMenu.Item.EDIT_MESSAGE -> SheetAction("Edit Message", icon = Icons.Outlined.Edit) { onEdit(line) }
                    MessageMenu.Item.DELETE_MESSAGE -> line.msgid?.let { msgid ->
                        SheetAction("Delete Message", destructive = true, icon = Icons.Outlined.Delete) {
                            state.step = MessageMenuState.Step.ConfirmDelete(msgid)
                        }
                    }
                    MessageMenu.Item.REPORT -> SheetAction("Report Message…", icon = Icons.Outlined.Feedback) {
                        moderation.reportMessage(line, nick, buffer.name, client.settings.networkName)
                    }
                    MessageMenu.Item.BLOCK -> SheetAction("Block $nick", destructive = true, icon = Icons.Outlined.BackHand) {
                        moderation.confirmBlock(nick)
                    }
                    MessageMenu.Item.CLEAR_BACKLOG ->
                        SheetAction("Clear Backlog", destructive = true, icon = Icons.Outlined.DisabledByDefault) {
                            state.step = MessageMenuState.Step.ConfirmClearBacklog
                        }
                }
            }
            ContextMenu(onDismiss = state::dismiss, row = row) {
                val held = buffer.line(line.id)
                val hub = com.kevinpostal.fiberirc.ui.shell.LocalHubPeople.current
                if (hub != null && nick.isNotBlank() && IrcClient.isValidNick(nick)) {
                    DropdownMenuItem(text = { Text("Profile · $nick") }, onClick = { state.dismiss(); hub.shell.card = Triple(client, buffer, nick) })
                    DropdownMenuItem(text = { Text("Find messages from $nick") }, onClick = {
                        state.dismiss(); hub.shell.navigation.findSender?.invoke(client, buffer, nick)
                    })
                }
                if (held != null && client.canReact(buffer, held)) {
                    QuickReactions(held, client.nick, onToggle = {
                        client.toggleReaction(buffer, checkNotNull(held.msgid), it)
                        state.dismiss()
                    }, onMore = { state.step = MessageMenuState.Step.React(checkNotNull(held.msgid)) })
                }
                if (held != null && !held.redacted && held.sender != null && held.text.isNotBlank() && held.send == null) {
                    DropdownMenuItem(text = { Text("Quote") }, onClick = { state.dismiss(); onQuote(held) })
                    if (com.kevinpostal.fiberirc.data.irc.DraftActions.privateReply(client, buffer, held) != null) {
                        DropdownMenuItem(text = { Text("Reply privately") }, onClick = { state.dismiss(); onPrivateReply(held) })
                    }
                }
                // An encrypted row says how it was protected and who the runtime says sent it.
                EncryptedRowText.details(line)?.let {
                    Text(
                        it,
                        color = LocalFiberIrcColors.current.textSecondary,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = Grid.gutter),
                    )
                    MenuSeparator()
                }
                for (a in actions) {
                    DropdownMenuItem(
                        text = { Text(a.title) },
                        onClick = {
                            a.onClick()
                            // An action that moved on to a confirmation has already replaced `step`.
                            if (state.step === step) state.dismiss()
                        },
                        leadingIcon = a.icon?.let { icon -> { Icon(icon, contentDescription = null) } },
                        enabled = a.enabled,
                        destructive = a.destructive,
                    )
                }
            }
        }
        is MessageMenuState.Step.ConfirmDelete -> ConfirmDialog(
            title = "Delete this message?",
            action = "Delete",
            onConfirm = {
                state.dismiss()
                if (client.clientTagFeatures.redact && buffer.lineByMsgid(step.msgid)?.redacted == false) client.redact(step.msgid, buffer)
                else moderation.showError("Delete message", IllegalStateException("This message can no longer be deleted."))
            },
            onDismiss = state::dismiss,
        )
        MessageMenuState.Step.ConfirmClearBacklog -> {
            val name = buffer.name
            ConfirmDialog(
                title = "Clear the backlog of $name?",
                action = "Clear",
                onConfirm = {
                    state.dismiss()
                    val networkId = client.settings.networkId
                    if (networkId.isNotEmpty()) {
                        scope.launch {
                            try {
                                client.clearBacklog(moderation.api, buffer)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                moderation.showError("Couldn't clear $name", e)
                            }
                        }
                    }
                },
                onDismiss = state::dismiss,
            )
        }
    }
}

/** The system share sheet for a URL. */
private fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    val chooser = Intent.createChooser(send, null)
    if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
    }
}
