package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.irc.ChatCommand
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.api.PolicyHighlightWord
import com.kevinpostal.fiberirc.ui.actions.SavedAccess
import com.kevinpostal.fiberirc.ui.actions.ServiceDialog
import com.kevinpostal.fiberirc.ui.actions.ServiceShortcut
import com.kevinpostal.fiberirc.ui.actions.serviceShortcut
import com.kevinpostal.fiberirc.ui.settings.highlightWordProblem
import kotlinx.coroutines.CancellationException
import com.kevinpostal.fiberirc.data.irc.ComposeStyle
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcEncryptionConfig
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.irc.artLineBudget
import com.kevinpostal.fiberirc.data.irc.privateService
import com.kevinpostal.fiberirc.data.irc.privateWireTarget
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.irc.TypingState
import com.kevinpostal.fiberirc.data.media.Snippet
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.ui.actions.UploadActionSheet
import com.kevinpostal.fiberirc.ui.actions.AttachmentInput
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalWindowInfo
import com.kevinpostal.fiberirc.ui.actions.Uploads
import com.kevinpostal.fiberirc.ui.chat.BufferActionCallbacks
import com.kevinpostal.fiberirc.ui.chat.BufferActionContext
import com.kevinpostal.fiberirc.ui.chat.BufferActionSheet
import com.kevinpostal.fiberirc.ui.chat.Completion
import com.kevinpostal.fiberirc.ui.chat.CompletionKind
import com.kevinpostal.fiberirc.ui.chat.CompletionSuggestion
import com.kevinpostal.fiberirc.ui.chat.ComposerBar
import com.kevinpostal.fiberirc.ui.chat.ComposerCompletion
import com.kevinpostal.fiberirc.ui.chat.ComposerSend
import com.kevinpostal.fiberirc.ui.chat.ReplyTarget
import com.kevinpostal.fiberirc.ui.chat.UploadProgressField
import com.kevinpostal.fiberirc.ui.chat.applyCompletion
import com.kevinpostal.fiberirc.ui.chat.insertMention
import com.kevinpostal.fiberirc.ui.chat.insertReply
import com.kevinpostal.fiberirc.ui.chat.style.StyleStudioSheet
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.encryption.AudienceSheet
import com.kevinpostal.fiberirc.ui.encryption.ComposerEncryptionBanner
import com.kevinpostal.fiberirc.ui.encryption.ComposerLockControl
import com.kevinpostal.fiberirc.ui.encryption.UnlockDialog
import com.kevinpostal.fiberirc.ui.encryption.rememberComposerEncryption
import com.kevinpostal.fiberirc.ui.media.LogExportDialog
import com.kevinpostal.fiberirc.ui.media.SnippetEditorScreen
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Gear-menu items that open screens the session host owns. */
private suspend fun changeHighlights(deps: Deps, command: ChatCommand) {
    val policy = deps.notificationPolicy.view.value?.policy?.highlight?.words
    val words = (policy?.map { it.w } ?: deps.accountSettings.highlightWords.value).toMutableList()
    for (word in command.words) {
        if (command.name == "highlight") {
            highlightWordProblem(word, words)?.let { error(it) }
            words += word
        } else check(words.removeAll { it.equals(word, true) }) { "$word is not highlighted." }
    }
    if (policy == null) deps.accountSettings.setHighlightWords(words)
    else deps.notificationPolicy.setHighlightWords(words.map { w -> policy.firstOrNull { it.w == w } ?: PolicyHighlightWord(w) })
}
class BufferComposerActions(
    val banList: (IrcClient, IrcBuffer) -> Unit,
    val search: (IrcClient, IrcBuffer) -> Unit,
    val ignoreList: () -> Unit,
    val signOut: suspend () -> Unit,
)

/**
 * The chat's composer (ports the composer half of `BufferViewController`): [ComposerBar] over the shown buffer's
 * draft (a thread's composer keeps none), nick/channel/emoji completion, "is typing" both ways, Edit Message,
 * replies inside a thread, `/paste` and the long-text snippet offer, `/list` as the channel browser, the upload
 * menu, the gear menu ([BufferActionSheet]) and the "Aa" sheet ([StyleStudioSheet]). The whole-message style comes from
 * [DeviceSettingsStore]; a styled send resets it when Clear Formatting After Sending is on.
 *
 * Bare nicknames open after two code points and 250 ms idle, then refilter immediately. Picking preserves the
 * token's following words and keyboard; Return sends the literal draft. Focus/IME dismissal and buffer/thread
 * changes cancel automatic opening. Hardware Tab keeps its synchronous snapshot, even with suggestions disabled.
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BufferComposer(
    shown: ShownBuffer,
    thread: String?,
    controller: ShellController,
    deps: Deps,
    uploads: Uploads,
    actions: BufferComposerActions,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val client = shown.client
    val buffer = shown.buffer
    val device by deps.deviceSettings.settings.collectAsState()
    val display by deps.accountSettings.display.collectAsState()
    val infos by controller.manager.networkInfos.collectAsState()
    val revision by controller.manager.revision.collectAsState()
    val serviceChat = buffer.kind == IrcBufferKind.QUERY && client.serviceIdentity(buffer.name, "")

    var value by remember(buffer, thread) {
        val draft = if (thread == null) buffer.draft else ""
        mutableStateOf(TextFieldValue(draft, TextRange(draft.length)))
    }
    /** Edit Message: the msgid the field's text replaces when sent; cleared by sending or emptying the field. */
    var editingMsgid by remember(buffer, thread) { mutableStateOf<String?>(null) }
    var replying by remember(buffer, thread) { mutableStateOf<String?>(null) }
    var help by remember(buffer) { mutableStateOf<String?>(null) }
    var service by remember(buffer) { mutableStateOf<ServiceShortcut?>(null) }
    var access by remember(buffer) { mutableStateOf<ChatCommand?>(null) }
    var saving by remember(buffer) { mutableStateOf(false) }
    var historyIndex by remember(buffer) { mutableStateOf(-1) }
    var beforeRecall by remember(buffer) { mutableStateOf(TextFieldValue()) }
    var gifQuery by remember(buffer, thread) { mutableStateOf<String?>(null) }
    var emojiOpen by remember(buffer, thread) { mutableStateOf(false) }
    /** The edit the send in progress carries (only its first line edits). */
    var sendingEdit by remember(buffer, thread) { mutableStateOf<String?>(null) }
    val completion = remember(buffer, thread) { ComposerCompletion() }
    var completionRevision by remember(buffer, thread) { mutableLongStateOf(-1) }
    val fieldFocus = remember { FocusRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    var automaticNickVisible by remember(buffer, thread) { mutableStateOf(false) }
    val showSuggestions = controller.effective(BufferPrefsStore.Key.NICK_SUGGESTIONS, client, buffer)
    val imeVisible = WindowInsets.isImeVisible
    var previouslyVisibleIme by remember { mutableStateOf(imeVisible) }
    var automaticDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (previouslyVisibleIme && !imeVisible) {
            automaticDismissed = true
            automaticNickVisible = false
        } else if (imeVisible) {
            automaticDismissed = false
        }
        previouslyVisibleIme = imeVisible
    }

    var gearOpen by remember { mutableStateOf(false) }
    var uploading by remember(buffer, thread) { mutableStateOf(false) }
    var attachment by remember(buffer, thread) { mutableStateOf<AttachmentInput?>(null) }
    val windowInfo = LocalWindowInfo.current
    var onlySnippet by remember(buffer, thread) { mutableStateOf(false) }
    var styling by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var topicDraft by remember { mutableStateOf<String?>(null) }
    /** The snippet editor's text, and whether it was offered for the field's text (sent → the field clears). */
    var snippet by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var typingText by remember(buffer) { mutableStateOf("") }

    val suggest: (Completion.Word) -> List<CompletionSuggestion> = { w ->
        val channels = client.buffers.filter { it.kind == IrcBufferKind.CHANNEL }.map { it.name }
        Completion.suggestions(w, buffer, channels, client.nick, Completion.recentSenders(buffer.lines))
    }
    val latestSuggest by rememberUpdatedState(suggest)
    fun bareWord(v: TextFieldValue): Completion.Word? =
        Completion.word(v.text, v.selection.start)?.takeIf { it.word.first() !in "/@#&:" }
    fun automaticEligible(v: TextFieldValue): Boolean {
        val word = bareWord(v) ?: return false
        return inputFocused && !automaticDismissed && showSuggestions && v.selection.collapsed && v.composition == null &&
            word.word.codePointCount(0, word.word.length) >= 2
    }

    // Keep the synchronous engine available to hardware Tab; only automatic presentation waits.
    // A visible automatic row refilters immediately. Never refresh a manual Tab snapshot on roster changes.
    LaunchedEffect(buffer, thread, value.text, value.selection, value.composition, inputFocused,
        showSuggestions, automaticDismissed, revision, completion.suggestions, completion.selection) {
        if (completion.selection != null) {
            automaticNickVisible = false
            return@LaunchedEffect
        }
        if (!automaticEligible(value)) {
            automaticNickVisible = false
            return@LaunchedEffect
        }
        if (completionRevision != revision || completion.range == null) {
            completion.refresh(value, latestSuggest)
            completionRevision = revision
        }
        if (completion.suggestions.isEmpty()) {
            automaticNickVisible = false
            return@LaunchedEffect
        }
        if (automaticNickVisible) return@LaunchedEffect
        val openingDraft = value
        delay(250)
        if (value != openingDraft || !automaticEligible(value) || completion.selection != null) return@LaunchedEffect
        completion.refresh(value, latestSuggest)
        completionRevision = revision
        automaticNickVisible = completion.suggestions.isNotEmpty()
    }

    val visibleSuggestions = when {
        !inputFocused || value.composition != null || !value.selection.collapsed -> emptyList()
        completion.selection != null -> completion.suggestions
        bareWord(value) != null -> if (automaticEligible(value) && automaticNickVisible) completion.suggestions else emptyList()
        Completion.word(value.text, value.selection.start)?.word?.firstOrNull()?.let { it in "@#&:" } == true -> completion.suggestions
        else -> emptyList()
    }

    /** The field's new value: the draft follows it, and typing is shared while it holds a message. */
    fun setText(new: TextFieldValue) {
        val old = value
        value = new
        if (!automaticEligible(new)) automaticNickVisible = false
        if (thread == null && editingMsgid == null) {
            // Never seed another surface (upload caption, style preview, restored chat) with service input.
            buffer.draft = if (serviceChat || ComposerSend.hasCommandLine(new.text)) "" else new.text
        }
        if (old.text == new.text) return
        if (new.text.isEmpty()) {
            editingMsgid = null
            client.sendTyping(TypingState.DONE, buffer)
        } else if (!serviceChat && inputFocused && !new.text.startsWith("/") && device.shareTyping &&
            controller.effective(BufferPrefsStore.Key.TYPING, client, buffer) && client.clientTagFeatures.typing
        ) {
            client.sendTyping(TypingState.ACTIVE, buffer)
        }
    }

    fun edit(new: TextFieldValue) {
        historyIndex = -1
        val old = value
        if (old.text != new.text || old.selection != new.selection) automaticDismissed = false
        setText(new)
        completion.onEdit(old, new, suggest)
        if (old.composition != new.composition) completion.refresh(new, suggest)
        if (old.text != new.text || old.selection != new.selection || old.composition != new.composition) completionRevision = revision
        if (completion.suggestions.isEmpty()) automaticNickVisible = false
    }

    /** Clear Formatting After Sending: a styled send moves the style to "last" and starts over unstyled. */
    fun resetStyle(wasStyled: Boolean) {
        if (!wasStyled || !device.clearFormattingAfterSending) return
        deps.deviceSettings.update { it.copy(composeStyleLast = it.composeStyle, composeStyle = ComposeStyle.Default) }
    }

    fun wasStyled(plain: String) = ComposerSend.styleable(plain) && device.composeStyle.isActive()

    fun fail(reason: String) {
        controller.prompt = ShellPrompt.Error("Chat", reason)
    }
    fun cancelEdit() {
        editingMsgid = null
        val old = buffer.draft
        edit(TextFieldValue(old, TextRange(old.length)))
    }
    fun beginEdit(line: com.kevinpostal.fiberirc.data.irc.IrcLine) {
        if (line.redacted || line.msgid == null || line.send != null || line.kind != IrcLineKind.MESSAGE ||
            !line.sender.equals(client.nick, true) || !client.clientTagFeatures.edit || line.text.startsWith('/')) {
            fail("This message can no longer be edited.")
            return
        }
        replying = null
        editingMsgid = line.msgid
        edit(TextFieldValue(line.text, TextRange(line.text.length)))
        fieldFocus.requestFocus()
    }
    val mayType = !serviceChat && inputFocused && device.shareTyping && controller.effective(BufferPrefsStore.Key.TYPING, client, buffer)
    LaunchedEffect(buffer, mayType, value.text) {
        if (!mayType || value.text.isEmpty() || value.text.startsWith('/')) client.sendTyping(TypingState.DONE, buffer)
        else {
            delay(3_000)
            client.sendTyping(TypingState.PAUSED, buffer)
            delay(7_000)
            client.sendTyping(TypingState.DONE, buffer)
        }
    }
    androidx.compose.runtime.DisposableEffect(client, buffer) {
        onDispose { client.sendTyping(TypingState.DONE, buffer) }
    }

    // Mention, reply-to-sender, Edit and Focus requests from the member sheet, the chat and the message menu.
    val request = controller.composerRequest
    LaunchedEffect(request) {
        val r = request ?: return@LaunchedEffect
        when (r) {
            is ComposerRequest.Quote -> if (r.buffer === buffer) {
                val draft = buffer.line(r.line.id)?.let {
                    com.kevinpostal.fiberirc.data.irc.DraftActions.quote(it, value.text, editingMsgid != null)
                }
                if (draft == null) android.widget.Toast.makeText(context,
                    "Finish your edit or private command before quoting.", android.widget.Toast.LENGTH_LONG).show()
                else edit(TextFieldValue(draft, TextRange(draft.length)))
            }
            is ComposerRequest.Mention -> edit(insertMention(value, r.nick))
            is ComposerRequest.ReplyToSender -> edit(insertReply(value, r.nick))
            is ComposerRequest.Reply -> if (r.buffer === buffer && thread == null) {
                if (editingMsgid != null) cancelEdit()
                replying = r.line.msgid
            }
            is ComposerRequest.Edit -> if (thread == null) buffer.line(r.line.id)?.let(::beginEdit)
            ComposerRequest.Focus -> Unit
        }
        controller.consumeComposerRequest(r)
        runCatching { fieldFocus.requestFocus() }
    }

    // "a is typing": lapsed states are dropped every second while anyone is still typing.
    LaunchedEffect(buffer, revision) {
        while (true) {
            val now = Instant.now()
            buffer.typing.entries.removeAll { !it.value.isAfter(now) }
            val nicks = buffer.typing.keys.sorted().map { key ->
                buffer.member(key)?.nick ?: if (buffer.name.lowercase() == key) buffer.name else key
            }
            typingText = TypingText.text(nicks)
            if (nicks.isEmpty()) break
            delay(1000)
        }
    }

    val networkId = client.settings.networkId
    val gearContext = BufferActionContext(
        kind = buffer.kind,
        joined = buffer.joined,
        accountNetwork = networkId.isNotEmpty(),
        pinned = deps.pinList.isPinned(networkId, buffer.name),
        archived = deps.archiveList.isArchived(networkId, buffer.name),
        networkConnected = infos.firstOrNull { it.id == networkId }?.takeIf {
            it.connected != true || controller.canDisconnect(client)
        }?.let { it.connected == true },
        rank = buffer.member(client.nick)?.rank ?: 0,
        encryption = controller.manager.e2ee != null && client.encryption is IrcEncryptionConfig.Encrypted && networkId.isNotEmpty(),
    )
    val callbacks = BufferActionCallbacks(
        onPin = { controller.setPinned(true, client, buffer) },
        onUnpin = { controller.setPinned(false, client, buffer) },
        onReconnect = { controller.reconnectNetwork(client) },
        onDisconnect = { controller.disconnectNetwork(client) },
        onEditConnection = { controller.editConnection(client) },
        onLeave = { controller.confirmLeave(client, buffer) },
        onBanList = { actions.banList(client, buffer) },
        onInviteToChannel = { controller.promptInvite(client, buffer) },
        onSetTopic = { topicDraft = buffer.topic.orEmpty() },
        onSearch = { actions.search(client, buffer) },
        onRejoin = { client.joinChannel(buffer.name, buffer.channelModeArgs['k']) },
        onArchive = { controller.setArchived(true, client, buffer) },
        onUnarchive = { controller.setArchived(false, client, buffer) },
        onDelete = { controller.confirmDelete(client, buffer) },
        onClearBacklog = if (networkId.isBlank()) null else ({ controller.clearHistory(client, buffer) }),
        onCopyChannel = if (buffer.kind != IrcBufferKind.CHANNEL) null else ({ com.kevinpostal.fiberirc.ui.actions.copyText(context, "Channel", buffer.name) }),
        onVersions = if (!client.activeChannel(buffer)) null else ({ controller.versions = client to buffer }),
        onMembers = if (!client.activeChannel(buffer)) null else ({ controller.showRoster = true }),
        onWhois = { controller.navigation.whois(client, buffer.name) },
        onIgnoreList = actions.ignoreList,
        onAddNetwork = { controller.navigation.addNetwork(null) },
        onJoinChannel = { controller.promptJoinChannel(client) },
        onDisplayOptions = { controller.navigation.displayOptions(client, buffer) },
        onExportLog = { exporting = true },
        onSettings = controller::openSettings,
        onSendFeedback = { controller.hubPage = "support" },
        onSignOut = { scope.launch { actions.signOut() } },
        onEncryption = { controller.navigation.conversationEncryption(client, buffer) },
    )

    // Encryption (bouncer networks of a signed-in account): the lock, its state line, audience and unlock. The lock
    // shows when Settings → Encryption turns it on, or while this conversation encrypts (so it can be turned off).
    val encryption = rememberComposerEncryption(controller.manager.e2ee, client, buffer, deps.bufferPrefs, revision)
        ?.takeIf { device.encryptionLockInComposer || it.lock != com.kevinpostal.fiberirc.data.e2ee.ComposerLock.Off }
    var lockError by remember(buffer) { mutableStateOf<String?>(null) }
    var audienceOpen by remember(buffer) { mutableStateOf(false) }
    var unlockOpen by remember { mutableStateOf(false) }
    LaunchedEffect(lockError) {
        if (lockError != null) {
            delay(6_000)
            lockError = null
        }
    }

    fun mediaTargetActive() = controller.messenger?.let { it == BufferKey.of(client, buffer) }
        ?: (controller.current?.buffer === buffer)
    fun attach(input: AttachmentInput?) {
        focus.clearFocus()
        if (serviceChat) {
            controller.prompt = ShellPrompt.Error("Upload unavailable", "Service input can’t be attached or uploaded.")
        } else if (controller.messenger != null && client.lockDecision(buffer.name) != com.kevinpostal.fiberirc.data.irc.IrcLockDecision.OFF) {
            controller.prompt = ShellPrompt.Error("Upload unavailable", "Messenger uploads require an unencrypted conversation.")
        } else {
            attachment = input
            uploading = true
        }
    }
    val activeTransfer = uploads.active.firstOrNull { it.batch.buffer === buffer }
    val upload = activeTransfer?.takeIf { it.error == null }
    val previousUpload = remember(buffer, thread) { mutableStateOf(activeTransfer) }
    LaunchedEffect(activeTransfer) {
        if (previousUpload.value != null && activeTransfer == null && thread == null && value.text.isEmpty() && buffer.draft.isNotEmpty()) {
            edit(TextFieldValue(buffer.draft, TextRange(buffer.draft.length)))
        }
        previousUpload.value = activeTransfer
    }
    val parentId = thread ?: replying
    val replyTarget = remember(buffer, parentId, revision) {
        parentId?.let(buffer::lineByMsgid)?.let {
            ReplyTarget(it.sender.orEmpty(), if (it.redacted) "(message deleted)" else IrcFormatting.strip(it.text).take(120))
        }
    }

    help?.let { CommandHelp(it) { help = null } }
    if (emojiOpen) com.kevinpostal.fiberirc.ui.actions.EmojiPicker("Pick an emoji", { emojiOpen = false }) { emoji ->
        emojiOpen = false
        if (mediaTargetActive()) {
            edit(applyCompletion(value, value.selection.min until value.selection.max, emoji))
            fieldFocus.requestFocus()
        }
    }
    service?.let {
        if (it.browseAccess) SavedAccess(deps.api, client, requireNotNull(it.channel), emptyList(), "access", false) { service = null }
        else ServiceDialog(deps.api, client, it.section, it.channel, it.target, onDismiss = { service = null }, shortcut = it)
    }
    access?.let { command ->
        SavedAccess(deps.api, client, buffer, command.targets, requireNotNull(command.role), command.remove) { access = null }
    }
    if (editingMsgid != null) {
        TextButton(onClick = ::cancelEdit) { Text("Editing message · Cancel edit") }
    }
    if (saving) Text("Saving…")

    fun perform(plain: String, action: suspend () -> Unit) {
        saving = true
        scope.launch {
            try {
                action()
                if (controller.current?.buffer === buffer && value.text == plain) edit(TextFieldValue())
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { controller.showError("Couldn't complete command", e) }
            finally { saving = false }
        }
    }

    ComposerBar(
        value = value,
        onValueChange = { next ->
            val added = next.text.length - value.text.length + value.selection.length
            val start = value.selection.min
            if (added > 20 && next.text.startsWith("data:image/", start) && start + added <= next.text.length) {
                attach(AttachmentInput(data = next.text.substring(start, start + added)))
            } else edit(next)
        },
        onSend = { line ->
            client.sendInput(line, buffer, replyTo = parentId, editOf = sendingEdit)
            if (line.isNotBlank() && !line.startsWith('/') && client.lockDecision(buffer.name) == com.kevinpostal.fiberirc.data.irc.IrcLockDecision.ENCRYPT) {
                controller.launchBackup = true
            }
            sendingEdit = null
        },
        style = if (serviceChat) ComposeStyle.Default else device.composeStyle,
        suggestions = if (serviceChat) emptyList() else visibleSuggestions,
        selectedSuggestion = completion.selection,
        privateInput = serviceChat || client.lockDecision(buffer.name) != com.kevinpostal.fiberirc.data.irc.IrcLockDecision.OFF,
        onTabCycle = {
            automaticNickVisible = false
            if (value.text.startsWith('/') && value.text.drop(1).all { it.isLetter() }) {
                help = value.text.drop(1)
            } else if (value.composition == null) completion.tab(value, suggest)?.let(::setText)
        },
        onReverseTab = {
            automaticNickVisible = false
            completion.tab(value, suggest, reverse = true)?.let(::setText)
        },
        onEscape = {
            val restore = completion.cancel()
            when {
                restore != null -> setText(restore)
                editingMsgid != null -> cancelEdit()
                replying != null -> replying = null
                else -> return@ComposerBar false
            }
            true
        },
        onHistory = { backwards, lastEdit ->
            if (thread != null || editingMsgid != null || '\n' in value.text || !value.selection.collapsed) return@ComposerBar false
            if (!lastEdit && visibleSuggestions.isNotEmpty() &&
                (completion.selection != null || Completion.word(value.text, value.selection.start)?.word?.startsWith('@') == true)) {
                completion.tab(value, suggest, reverse = backwards)?.let(::setText)
                return@ComposerBar true
            }
            if (lastEdit) {
                if (!backwards || value.text.isNotEmpty()) return@ComposerBar false
                val row = buffer.lines.lastOrNull { it.sender.equals(client.nick, true) && !it.redacted &&
                    it.msgid != null && it.send == null && it.kind == IrcLineKind.MESSAGE && !it.text.startsWith('/') }
                if (row != null) beginEdit(row) else fail("No editable message here.")
            } else {
                val index = historyIndex + if (backwards) 1 else -1
                if (index < -1) return@ComposerBar false
                val recalled = if (index == -1) beforeRecall else buffer.recalled(index)?.let { TextFieldValue(it, TextRange(it.length)) }
                    ?: return@ComposerBar false
                if (historyIndex == -1) beforeRecall = value
                edit(recalled)
                historyIndex = index
            }
            true
        },
        onPickSuggestion = { s ->
            if (value.composition == null) {
                val automaticPick = automaticNickVisible && completion.selection == null && bareWord(value) != null && s.kind == CompletionKind.NICK
                automaticNickVisible = false
                if (automaticPick) {
                    val start = completion.range?.first ?: s.replaceRange.first
                    var end = value.selection.start
                    while (end < value.text.length) {
                        val ch = value.text[end]
                        if (ch == '\u0085' || (ch.isWhitespace() && ch !in '\u001C'..'\u001F')) break
                        end++
                    }
                    if (s.insertText.endsWith(" ") && value.text.getOrNull(end) == ' ') end++
                    val out = applyCompletion(value, start until end, s.insertText)
                    setText(out)
                    completion.refresh(out, suggest)
                } else {
                    setText(completion.pick(value, s, suggest))
                }
                fieldFocus.requestFocus()
            }
        },
        showSuggestions = showSuggestions,
        onInputFocusChange = { focused ->
            inputFocused = focused
            if (focused) automaticDismissed = false
            if (!focused) automaticNickVisible = false
        },
        placeholder = "Message ${buffer.name}",
        onStyleChange = { s -> deps.deviceSettings.update { it.copy(composeStyle = s) } },
        onStyleClick = {
            if (device.composeStyle.isActive()) {
                deps.deviceSettings.update { it.copy(composeStyleLast = it.composeStyle, composeStyle = ComposeStyle.Default) }
            } else {
                focus.clearFocus()
                styling = true
            }
        },
        onUploadClick = { attach(null) },
        uploadMenu = {
            if (uploading) {
                UploadActionSheet(client, buffer, deps.media, uploads, deps.deviceSettings,
                    draft = value.text.takeUnless { editingMsgid != null || it.startsWith("/") }.orEmpty(),
                    messenger = controller.messenger != null,
                    attachment = attachment,
                    onEmoji = { emojiOpen = true },
                    onInsert = { text ->
                        if (!mediaTargetActive() || editingMsgid != null || value.text.startsWith("/")) false
                        else {
                            val next = if (value.text.isEmpty()) text else value.text + (if ('\n' in text) "\n" else " ") + text
                            edit(TextFieldValue(next, TextRange(next.length)))
                            controller.requestComposer(ComposerRequest.Focus)
                            true
                        }
                    },
                    onClear = { old -> if (value.text == old && editingMsgid == null) edit(TextFieldValue()) },
                    onDismiss = { attachment = null; uploading = false },
                )
            }
        },
        fieldOverlay = upload?.let { { UploadProgressField(it.name) { it.progress } } },
        replyTarget = replyTarget,
        onCancelReply = if (replying != null) ({ replying = null }) else null,
        onJumpToReply = parentId?.let { id -> { buffer.lineByMsgid(id)?.let(controller::reveal); Unit } },
        onGearClick = {
            focus.clearFocus()
            gearOpen = true
        },
        gearMenu = {
            BufferActionSheet(
                expanded = gearOpen,
                onDismissRequest = { gearOpen = false },
                context = gearContext,
                linkUp = client.state == IrcState.CONNECTED,
                callbacks = callbacks,
            )
        },
        typingText = if (device.showTyping && controller.effective(BufferPrefsStore.Key.TYPING, client, buffer)) typingText else "",
        convertEmoji = device.convertEmoji && !serviceChat,
        autoCapitalization = device.autoCapitalization,
        chatFontScale = display.chatFontScale * device.textSize.ratio,
        interceptSend = { plain, rendered ->
            if (saving || controller.current?.buffer !== buffer) return@ComposerBar true
            val command = ChatCommand.parse(plain)
            val multiline = ComposerSend.isMultiline(plain)
            if (serviceChat && (multiline || Snippet.isPasteCommand(plain))) {
                fail("Send one service command at a time. Service input can’t be uploaded.")
                return@ComposerBar true
            }
            // Handle private service text BEFORE formatting, paste prompts, draft history or a local echo.
            if (command?.name == "raw" &&
                com.kevinpostal.fiberirc.data.irc.IrcMessage.parse(command.arg)?.let(client::privateWireTarget) == true) {
                fail("Use the verified service chat or service controls for private commands.")
                return@ComposerBar true
            }
            val directed = command != null && (command.name == "msg" || command.name == "query" || command.name == "notice")
            val targetName = if (directed) checkNotNull(command).first else buffer.name
            val serviceBody = when {
                directed -> checkNotNull(command).arg.substringAfter(' ', "").trimStart()
                command?.name == "say" -> command.arg
                command == null -> plain
                else -> ""
            }
            if (client.privateService(targetName, serviceBody) != null) {
                val problem = when {
                    editingMsgid != null || parentId != null || multiline -> "Send a private service command by itself."
                    else -> client.sendPrivateService(targetName, serviceBody, command?.name == "notice")
                }
                if (problem != null) fail(problem) else edit(TextFieldValue())
                return@ComposerBar true
            }
            if (editingMsgid != null && (command != null || multiline || ComposerSend.isMultiline(rendered) || !client.clientTagFeatures.edit ||
                    editingMsgid?.let(buffer::lineByMsgid)?.redacted != false)) {
                fail("Edit a single message, not a command. Cancel the edit to continue.")
                return@ComposerBar true
            }
            if (!Snippet.isPasteCommand(plain) && multiline && ComposerSend.hasCommandLine(plain)) {
                fail("Commands must be sent one at a time. Use // to send a literal slash, or /paste.")
                return@ComposerBar true
            }
            if (replying != null && (replyTarget == null || !client.clientTagFeatures.reply ||
                    replying?.let(buffer::lineByMsgid)?.redacted != false)) {
                fail("This reply is no longer available. Cancel the reply to continue.")
                return@ComposerBar true
            }
            if (command != null && !Snippet.isPasteCommand(plain)) {
                command.problem(client, buffer)?.let { fail(it); return@ComposerBar true }
                val name = command.name
                val arg = command.arg
                val target = if (arg.isEmpty()) buffer else client.buffer(arg)
                when (name) {
                    "help" -> { help = arg; edit(TextFieldValue()); return@ComposerBar true }
                    "gif" -> { gifQuery = arg; return@ComposerBar true }
                    "clear" -> {
                        perform(plain) { client.clearBacklog(deps.api, buffer) }
                        return@ComposerBar true
                    }
                    "close", "delete" -> {
                        when {
                            target == null || target.kind == IrcBufferKind.SERVER -> fail("Choose an open channel or conversation.")
                            name == "delete" -> { edit(TextFieldValue()); controller.confirmDelete(client, target) }
                            target.kind == IrcBufferKind.QUERY && networkId.isNotBlank() -> perform(plain) {
                                controller.shelve(client, target)
                            }
                            target.kind == IrcBufferKind.CHANNEL -> {
                                client.partBuffer(target); edit(TextFieldValue())
                            }
                            else -> fail("This chat can't be closed. Use /delete to remove it from the sidebar.")
                        }
                        return@ComposerBar true
                    }
                    "channel" -> {
                        if (target?.kind != IrcBufferKind.CHANNEL) fail("Choose an open channel.")
                        else { edit(TextFieldValue()); controller.navigation.channelInfo(client, target) }
                        return@ComposerBar true
                    }
                    "banlist" -> { edit(TextFieldValue()); actions.banList(client, buffer); return@ComposerBar true }
                    "query" -> {
                        edit(TextFieldValue())
                        client.sendInput(plain, buffer)
                        controller.show(client.queryBuffer(command.first), client)
                        return@ComposerBar true
                    }
                    "quit", "reconnect" -> {
                        val info = infos.firstOrNull { it.id == networkId }
                        if (client.settings.viaBouncer && info == null) fail("Refresh the network before changing the connection.")
                        else if (name == "quit" && client.settings.viaBouncer && !controller.canDisconnect(client)) {
                            fail("The managed IRC Fiber connection can't be disconnected.")
                        } else {
                            edit(TextFieldValue())
                            if (name == "quit") {
                                if (client.settings.viaBouncer) controller.disconnectNetwork(client) else client.disconnect(arg.ifBlank { "FiberIRC" })
                            } else if (client.settings.viaBouncer) controller.reconnectNetwork(client) else client.connect()
                        }
                        return@ComposerBar true
                    }
                    "ignore", "unignore" -> {
                        if (arg.isEmpty()) { edit(TextFieldValue()); actions.ignoreList() }
                        else perform(plain) { deps.blockList.changeMask(arg, name == "unignore") }
                        return@ComposerBar true
                    }
                    "highlight", "unhighlight" -> {
                        if (arg.isEmpty()) { edit(TextFieldValue()); controller.navigation.openHighlightWords() }
                        else perform(plain) { changeHighlights(deps, command) }
                        return@ComposerBar true
                    }
                    "aop", "avoice", "sop", "halfop", "access" -> {
                        access = command; edit(TextFieldValue()); return@ComposerBar true
                    }
                    "ns", "cs", "ms", "hs" -> {
                        try {
                            service = serviceShortcut(command, client, buffer)
                            edit(TextFieldValue())
                        } catch (e: com.kevinpostal.fiberirc.data.api.ServiceFailure) {
                            fail(e.message.orEmpty())
                        }
                        return@ComposerBar true
                    }
                }
            } else if (!Snippet.isPasteCommand(plain) && (client.state != IrcState.CONNECTED || buffer.kind == IrcBufferKind.SERVER ||
                    client.settings.viaBouncer && !client.upstreamConnected ||
                    buffer.kind == IrcBufferKind.CHANNEL && !client.activeChannel(buffer))) {
                if (client.offlineQueueFull) {
                    fail("500 messages are waiting. Remove a queued message or reconnect. Your draft is still here.")
                    return@ComposerBar true
                }
                if (editingMsgid == null && parentId == null && !multiline && !device.composeStyle.isActive() &&
                    client.queueOffline(buffer, rendered)) {
                    edit(TextFieldValue())
                    android.widget.Toast.makeText(context, "Queued for up to one minute while reconnecting.", android.widget.Toast.LENGTH_LONG).show()
                    return@ComposerBar true
                }
                fail("Join a connected chat before sending. Your draft is still here.")
                return@ComposerBar true
            }
            if (editingMsgid == null && wasStyled(plain)) {
                val limit = client.artLineBudget(buffer.name)
                if (rendered.lineSequence().any { it.toByteArray().size > limit }) {
                    focus.clearFocus()
                    onlySnippet = true
                    snippet = rendered to true
                    return@ComposerBar true
                }
            }
            // An edit ends with this send, whichever way the text goes.
            sendingEdit = editingMsgid
            editingMsgid = null
            when {
                Snippet.isPasteCommand(plain) -> {
                    edit(TextFieldValue())
                    resetStyle(wasStyled(plain))
                    snippet = Snippet.pasteBody(plain) to false
                    true
                }
                !serviceChat && Snippet.offersSnippet(plain, device.askToPostSnippet) -> {
                    focus.clearFocus()
                    snippet = plain to true
                    true
                }
                plain.trim().lowercase() == "/list" -> {
                    // The channel browser instead of raw 322 rows in the server buffer (`/list <args>` stays raw).
                    edit(TextFieldValue())
                    controller.navigation.browseChannels(client)
                    true
                }
                else -> false
            }
        },
        afterSend = { plain, styled ->
            replying = null
            if (thread == null && !client.serviceIdentity(buffer.name, "") &&
                client.lockDecision(buffer.name) == com.kevinpostal.fiberirc.data.irc.IrcLockDecision.OFF) buffer.rememberSent(plain)
            resetStyle(styled)
            if (!plain.startsWith("/")) controller.showTip(FirstRunTip.DOUBLE_TAP)
        },
        modifier = Modifier.focusRequester(fieldFocus).contentReceiver { content ->
            val input = AttachmentInput.from(content.clipEntry.clipData)
            if (input == null || uploading) content else {
                val modifiers = windowInfo.keyboardModifiers
                val immediate = content.source == TransferableContent.Source.DragAndDrop &&
                    (modifiers.isShiftPressed || modifiers.isAltPressed)
                attach(if (immediate) input.copy(immediate = true) else input)
                null
            }
        },
        lockControl = encryption?.let { enc ->
            {
                ComposerLockControl(
                    enc,
                    onDetails = { controller.navigation.conversationEncryption(client, buffer) },
                    onAudience = { audienceOpen = true },
                    onUnlock = { unlockOpen = true },
                    onError = { lockError = it },
                )
            }
        },
        encryptionBanner = encryption?.let { enc ->
            {
                ComposerEncryptionBanner(
                    enc,
                    peer = buffer.name.takeIf { buffer.kind == IrcBufferKind.QUERY },
                    revision = revision,
                    error = lockError,
                    onAudience = { audienceOpen = true },
                    onUnlock = { unlockOpen = true },
                )
            }
        },
    )

    if (audienceOpen && encryption != null) {
        AudienceSheet(encryption.service, client, buffer, revision, onDismiss = { audienceOpen = false })
    }
    if (unlockOpen) {
        controller.manager.e2ee?.let { UnlockDialog(it, onDismiss = { unlockOpen = false }) }
    }

    if (styling) StyleStudioSheet(deps.deviceSettings, sampleText = value.text.takeUnless { it.trimStart().startsWith('/') }.orEmpty(),
        budget = client.artLineBudget(buffer.name), onDismiss = { styling = false })
    if (exporting) {
        LogExportDialog(client, buffer, onDone = { exporting = false })
    }
    snippet?.let { (body, offered) ->
        SnippetEditorScreen(
            client = client,
            buffer = buffer,
            media = deps.media,
            initialBody = body,
            snippetOnly = onlySnippet,
            onDismiss = { snippet = null; onlySnippet = false },
            onSent = {
                if (offered) {
                    resetStyle(wasStyled(value.text))
                    edit(TextFieldValue())
                }
            },
        )
    }
    gifQuery?.let { initial ->
        fun close() {
            gifQuery = null
            fieldFocus.requestFocus()
        }
        com.kevinpostal.fiberirc.ui.chat.GifPicker(deps.api, initial, ::close) { link, report ->
            edit(TextFieldValue(link, TextRange(link.length)))
            close()
            scope.launch { report() }
        }
    }
    topicDraft?.let { draft ->
        SetTopicDialog(
            channel = buffer.name,
            initial = draft,
            onSet = { text ->
                topicDraft = null
                if (text != buffer.topic.orEmpty()) client.setTopic(text, buffer)
            },
            onDismiss = { topicDraft = null },
        )
    }
}

/** Gear → Set Topic (`BufferViewController.editTopic`): empty clears the topic. */
@Composable
private fun SetTopicDialog(channel: String, initial: String, onSet: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set Topic") },
        text = {
            AlertMessage("Topic for $channel. Leave it empty to clear the topic.")
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("No topic") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().testTag("topicField"),
            )
        },
        confirmButton = { TextButton(onClick = { onSet(text.trim()) }) { Text("Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The composer's "is typing" line (ports `TypingText.swift`): names in the order given, "" for nobody. */
object TypingText {
    fun text(nicks: List<String>): String = when (nicks.size) {
        0 -> ""
        1 -> "${nicks[0]} is typing"
        2 -> "${nicks[0]} and ${nicks[1]} are typing"
        3 -> "${nicks[0]}, ${nicks[1]} and ${nicks[2]} are typing"
        else -> "${nicks.size} people are typing"
    }
}
