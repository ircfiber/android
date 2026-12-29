package com.kevinpostal.fiberirc.ui.shell

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.People
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.irc.MediaItem
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.actions.MessageMenuHost
import com.kevinpostal.fiberirc.ui.actions.MessageMenuTarget
import com.kevinpostal.fiberirc.ui.actions.ModerationController
import com.kevinpostal.fiberirc.ui.actions.rememberMessageMenuState
import com.kevinpostal.fiberirc.ui.chat.ChatLink
import com.kevinpostal.fiberirc.ui.chat.ChatLog
import com.kevinpostal.fiberirc.ui.chat.ChatRow
import com.kevinpostal.fiberirc.ui.chat.ChatRowCallbacks
import com.kevinpostal.fiberirc.ui.chat.ChatRows
import com.kevinpostal.fiberirc.ui.chat.ChatRowsInput
import com.kevinpostal.fiberirc.ui.chat.historyHeaderState
import com.kevinpostal.fiberirc.ui.chat.rememberChatRowStyle
import com.kevinpostal.fiberirc.ui.components.GlassBackdrop
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.LocalGlassBackdrop
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.glassBackdrop
import com.kevinpostal.fiberirc.ui.components.itemOnScreen
import com.kevinpostal.fiberirc.ui.components.rememberGlassBackdrop
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What the chat screen hosts from other milestones ([SessionHost] supplies them).
 *
 * @param composer the shown buffer's composer (M7 `ComposerBar` host: drafts in [IrcBuffer.draft], sending through
 *   the client, [ShellController.composerRequest] applied then consumed). `thread` is the open thread's parent
 *   msgid, null for the buffer itself.
 * @param media inline previews under a line ([ChatRowsInput.media]: M10 `InlineMedia`, already filtered for closed
 *   previews, the buffer's embed prefs and metered networks).
 * @param mediaContent draws one preview row at the text column's width (M10 `InlineMediaCard`).
 */
class ChatSlots(
    val composer: @Composable (shown: ShownBuffer, thread: String?) -> Unit,
    val media: (client: IrcClient, buffer: IrcBuffer, line: IrcLine) -> List<MediaItem>,
    val mediaContent: @Composable (shown: ShownBuffer, row: ChatRow.Media, textWidth: Dp) -> Unit,
)

/**
 * The chat (iOS `BufferViewController`): the navigation bar — the channels button (or Back in a thread), the buffer's
 * name over its subtitle, the members button — over the message log ([ChatLog]), which scrolls under the floating
 * composer slot. A person's page shows it without the bar ([navigationBar]). The thread view is the same screen
 * filtered to one thread. A long press on the channels button opens the quick switcher.
 */
@Composable
fun BufferScreen(
    controller: ShellController,
    stores: AccountStores,
    deviceSettings: DeviceSettingsStore,
    moderation: ModerationController,
    slots: ChatSlots,
    modifier: Modifier = Modifier,
    navigationBar: Boolean = true,
    active: Boolean = true,
    onNavigateUp: () -> Unit = {},
    onQuickSwitch: () -> Unit = {},
    onShowMembers: () -> Unit = {},
    linked: List<com.kevinpostal.fiberirc.data.people.ContactRef> = emptyList(),
) {
    val shown = controller.current
    Column(modifier.fillMaxSize().background(LocalFiberIrcColors.current.background)) {
        if (navigationBar || controller.thread != null) ChatNavBar(controller, shown, onNavigateUp, onQuickSwitch, onShowMembers)
        if (shown == null) return@Column
        if (active && controller.thread == null) com.kevinpostal.fiberirc.ui.settings.UsernameChoice(controller.api, stores.accountSettings)
        key(shown.client, shown.buffer) { NetworkBanner(controller, shown) }
        if (controller.thread == null) com.kevinpostal.fiberirc.ui.voice.VoiceBanner(shown.client, shown.buffer)
        val backdrop = rememberGlassBackdrop()
        val density = LocalDensity.current
        var composerHeight by remember { mutableStateOf(0.dp) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Box(Modifier.fillMaxSize().glassBackdrop(backdrop)) {
                key(shown.buffer, controller.thread) {
                    ChatPane(controller, stores, deviceSettings, moderation, slots, shown, backdrop, composerHeight, active, linked)
                }
            }
            TipCapsule(controller.tip, onDone = { controller.tip = null })
            val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { composerHeight = with(density) { it.height.toDp() } }
                    .padding(bottom = maxOf(keyboard, LocalBottomBarInset.current)),
            ) {
                Column {
                    if (controller.thread == null) ChatExtras(controller, shown)
                    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { slots.composer(shown, controller.thread) }
                }
            }
        }
    }
}

@Composable
private fun ChatNavBar(
    controller: ShellController,
    shown: ShownBuffer?,
    onNavigateUp: () -> Unit,
    onQuickSwitch: () -> Unit,
    onShowMembers: () -> Unit,
) {
    controller.manager.revision.collectAsState().value   // topic, state and member changes
    val thread = controller.thread
    val buffer = shown?.buffer
    val (name, subtitle) = when {
        buffer == null -> "" to ""
        thread != null -> "Thread" to "in ${buffer.name}"
        else -> buffer.name to subtitle(shown.client, buffer)
    }
    NavBar(
        title = name,
        subtitle = subtitle,
        onTitleClick = if (shown != null && thread == null) ({ titleTapped(controller, shown) }) else null,
        titleModifier = Modifier.testTag("bufferTitle"),
        subtitleModifier = Modifier.testTag("bufferTitleSubtitle"),
        leading = {
            if (thread != null) NavBackButton(controller::closeThread)
            else MenuButton(controller.menuState, onClick = onNavigateUp, onLongClick = onQuickSwitch)
        },
        trailing = if (thread == null && buffer?.kind == IrcBufferKind.CHANNEL && buffer.joined) {
            { NavButton(Icons.Outlined.People, "Members", onShowMembers, Modifier.testTag("membersButton"), iconSize = 26.dp) }
        } else if (thread == null && buffer?.kind == IrcBufferKind.QUERY) {
            { com.kevinpostal.fiberirc.ui.voice.ContactButton(shown.client, buffer.name, com.kevinpostal.fiberirc.ui.voice.voiceBlocked(buffer.name)) }
        } else null,
    )
}

/** A channel's topic, the server buffer's connection state, a conversation partner's real name. */
private fun subtitle(client: IrcClient, buffer: IrcBuffer): String = when (buffer.kind) {
    IrcBufferKind.CHANNEL -> buffer.topic?.let(IrcFormatting::strip).orEmpty()
    IrcBufferKind.SERVER -> when (client.state) {
        IrcState.CONNECTED -> "Connected"
        IrcState.CONNECTING, IrcState.REGISTERING -> "Connecting…"
        IrcState.DISCONNECTED -> "Offline"
    }
    IrcBufferKind.QUERY -> client.buffers.asSequence()
        .mapNotNull { it.member(buffer.name)?.realname }
        .firstOrNull { it.isNotEmpty() }
        ?.let { if (it.equals(buffer.name, ignoreCase = true)) "" else it }
        .orEmpty()
}

/** A channel opens Channel Info, a conversation Whois on its partner; a disconnected server buffer reconnects. */
private fun titleTapped(controller: ShellController, shown: ShownBuffer) {
    val client = shown.client
    val buffer = shown.buffer
    when (buffer.kind) {
        IrcBufferKind.CHANNEL -> controller.navigation.channelInfo(client, buffer)
        IrcBufferKind.QUERY -> controller.profile = BufferKey.of(client, buffer)
        IrcBufferKind.SERVER -> if (client.state == IrcState.DISCONNECTED) client.connect()
    }
}

/** Throttle only rendering. Network delivery, permission checks and composer state stay live.
 * Do not wait on edits, redactions, encryption lock changes or a history page the reader requested. */
@Composable
private fun transcriptRevision(manager: IrcSessionManager, interval: Int): Long {
    if (interval == 0) return manager.revision.collectAsState().value
    return androidx.compose.runtime.produceState(manager.revision.value, manager, interval) {
        var next = 0L
        var pending: kotlinx.coroutines.Job? = null
        fun flush() {
            pending?.cancel()
            pending = null
            next = android.os.SystemClock.uptimeMillis() + interval
            value = manager.revision.value
        }
        val listener = object : IrcClientListener {
            override fun onLinesChanged(client: IrcClient, buffer: IrcBuffer) = flush()
            override fun onHistoryLoaded(client: IrcClient, buffer: IrcBuffer, added: Int) = flush()
            override fun onStateChanged(client: IrcClient, state: IrcState, error: Throwable?) = flush()
            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                if (line.sender.equals(client.nick, true) || line.e2e != null) flush()
            }
        }
        manager.addListener(listener)
        try {
            manager.revision.collect { revision ->
                if (value != revision && pending == null) {
                    val wait = next - android.os.SystemClock.uptimeMillis()
                    if (wait <= 0) flush() else pending = launch {
                        delay(wait)
                        pending = null
                        flush()
                    }
                }
            }
        } finally {
            pending?.cancel()
            manager.removeListener(listener)
        }
    }.value
}

@Composable
private fun ChatPane(
    controller: ShellController,
    stores: AccountStores,
    deviceSettings: DeviceSettingsStore,
    moderation: ModerationController,
    slots: ChatSlots,
    shown: ShownBuffer,
    backdrop: GlassBackdrop,
    bottomInset: Dp,
    active: Boolean,
    linked: List<com.kevinpostal.fiberirc.data.people.ContactRef>,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val client = shown.client
    val buffer = shown.buffer
    val thread = controller.thread
    val display by stores.accountSettings.display.collectAsState()
    val device by deviceSettings.settings.collectAsState()
    val interval = device.liveUpdateIntervalMs
    val revision = transcriptRevision(controller.manager, interval)
    val highlightWords by stores.accountSettings.highlightWords.collectAsState()
    val highlightOptions by stores.accountSettings.highlightOptions.collectAsState()
    val bufferPrefs by stores.bufferPrefs.values.collectAsState()
    val blocked by stores.blockList.masks.collectAsState()
    var expanded by remember(buffer) { mutableStateOf<Set<String>>(emptySet()) }
    var hiddenMediaRevision by remember(buffer) { mutableStateOf(0) }
    val openedAt = remember(shown) { Instant.now() }
    val menu = rememberMessageMenuState()

    fun pref(k: BufferPrefsStore.Key) = controller.effective(k, client, buffer)

    val hub = LocalHubPeople.current
    val calls = if (linked.isNotEmpty()) hub?.calls?.recent?.collectAsState()?.value.orEmpty() else emptyList()
    val merged = remember(shown, thread, revision, linked, calls, blocked) {
        if (linked.isEmpty() || thread != null) null else linkedTimeline(controller, shown, linked, calls, stores.blockList)
    }
    val rows = remember(shown, thread, revision, display, device, bufferPrefs, blocked, expanded, hiddenMediaRevision, c, merged) {
        ChatRows.build(
            ChatRowsInput(
                lines = merged?.lines ?: buffer.lines,
                unreadSince = shown.unreadSince,
                openedAt = openedAt,
                showJoinPart = pref(BufferPrefsStore.Key.SHOW_JOIN_PART),
                collapse = !pref(BufferPrefsStore.Key.EXPAND_JOIN_PART),
                expanded = expanded,
                isIgnored = { line -> buffer.kind != IrcBufferKind.QUERY &&
                    stores.blockList.matchesIdentity(line.sender.orEmpty(), line.senderMask) },
                showDeleted = device.showDeletedMessages,
                replyCollapse = merged == null && pref(BufferPrefsStore.Key.REPLY_COLLAPSE),
                thread = thread,
                media = { line -> merged?.sources?.get(line.id)?.let { slots.media(it.client, it.buffer, line) } ?: slots.media(client, buffer, line) },
                separateNickLine = device.nicknamesOnSeparateLine,
                groupMessages = device.groupMessages,
                artChatText = c.chatText,
            ),
        )
    }
    val style = rememberChatRowStyle(
        display = stores.bufferPrefs.value(BufferPrefsStore.Key.SHOW_AVATARS, client.settings.networkId, buffer.name)?.let {
            display.copy(showUserIcons = it)
        } ?: display,
        device = device,
        highlightWords = highlightWords,
        highlightOptions = highlightOptions,
        ownNick = client.nick,
        members = buffer.members,
    )
    val arrivals = remember(rows, revision) { buffer.arrivals }
    val mentions = remember(rows, revision) { buffer.mentionArrivals }
    val rendered = androidx.compose.runtime.rememberUpdatedState(if (interval == 0) 0 else arrivals)
    val listState = rememberLazyListState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    DisposableEffect(buffer) {
        buffer.onScreen = true
        onDispose { buffer.onScreen = false }
    }
    if (active && thread == null) {
        LaunchedEffect(buffer, lifecycle, window, bufferPrefs, interval) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val key = BufferKey.of(client, buffer)
                buffer.deferReadUntilRendered = interval > 0
                stores.accountSettings.scrollback?.visit(client, buffer)
                try {
                    snapshotFlow {
                        val focused = window.isWindowFocused && controller.current?.buffer === buffer
                        Triple(focused, focused && controller.reveal == null && listState.layoutInfo.totalItemsCount > 0 &&
                            !listState.canScrollForward && !listState.isScrollInProgress, rendered.value)
                    }.collect { (focused, atTail, displayed) ->
                        if (focused) controller.visibleChat = key
                        else if (controller.visibleChat == key) controller.visibleChat = null
                        buffer.foregroundTail = atTail
                        if (atTail && (interval == 0 || displayed == buffer.arrivals) && client.autoMarksRead(buffer)) {
                            client.markRead(buffer)
                            controller.updateMenuState()
                        }
                    }
                } finally {
                    buffer.foregroundTail = false
                    buffer.deferReadUntilRendered = false
                    if (controller.visibleChat == key) controller.visibleChat = null
                }
            }
        }
    }
    /** Where a row of the pressed message is on the screen: its preview of [url] when [preview], else the message. */
    fun rowBounds(line: IrcLine, url: String?, preview: Boolean): Rect? {
        val index = rows.indexOfFirst { row ->
            when (row) {
                is ChatRow.Media -> preview && row.parent === line && row.item.url == url
                is ChatRow.Line -> !preview && row.line === line
                is ChatRow.Art -> !preview && row.line === line
                else -> false
            }
        }
        // Item 0 is the history header; the log fills the recorded area.
        return if (index < 0) null else listState.itemOnScreen(index + 1, backdrop.origin)
    }
    val memberActions = com.kevinpostal.fiberirc.ui.actions.rememberUserActionsState()
    com.kevinpostal.fiberirc.ui.actions.UserActionsHost(memberActions, moderation, controller.navigation.whois,
        onSendMessage = { c, nick -> controller.show(c.queryBuffer(nick), c) },
        onMention = { nick -> controller.requestComposer(ComposerRequest.Mention(nick)) })
    val callbacks = ChatRowCallbacks(
        onLink = { link -> openLink(context, controller, client, link, device.openLinksInApp, device.removeTrackers) },
        onNickname = { line, nick ->
            val source = merged?.sources?.get(line.id) ?: shown
            // Linked rows decorate the author with a network label. Never dispatch that label as a nick.
            val target = if (source !== shown && nick == line.sender) source.buffer.line(line.id)?.sender else nick
            if (target != null) {
                source.buffer.member(target)?.let { memberActions.open(it, source.buffer, source.client) }
                    ?: run { controller.card = Triple(source.client, source.buffer, target) }
            }
        },
        onOpenThread = controller::openThread,
        onReplyToSender = { controller.requestComposer(ComposerRequest.ReplyToSender(it)) },
        onTap = { focus.clearFocus() },
        onRetry = { line ->
            val source = merged?.sources?.get(line.id) ?: shown
            source.client.retryOwnSend(line, source.buffer)
        },
        onLongPress = { line, url, preview ->
            val source = merged?.sources?.get(line.id)
            if (source != null) {
                controller.show(source.buffer, source.client)
                source.buffer.line(line.id)?.let(controller::reveal)
            } else if (buffer.line(line.id) != null) menu.open(MessageMenuTarget(line, url, preview, rowBounds(line, url, preview)))
        },
        onToggleGroup = { id -> expanded = if (id in expanded) expanded - id else expanded + id },
    )
    // A search result: scroll to its row and flash it; a line no longer here (trimmed) scrolls to the bottom.
    var flashKey by remember(buffer) { mutableStateOf<String?>(null) }
    val reveal = controller.reveal
    LaunchedEffect(reveal) {
        val line = reveal ?: return@LaunchedEffect
        if (thread != null) return@LaunchedEffect
        val index = rows.indexOfFirst { it is ChatRow.Line && it.line.id == line.id }
        if (index < 0) {
            controller.consumeReveal(line)
            if (rows.isNotEmpty()) listState.scrollToItem(rows.size)
            return@LaunchedEffect
        }
        listState.scrollToItem(index + 1) // item 0 is the history header
        controller.consumeReveal(line)
        flashKey = rows[index].anchorKey
        delay(FLASH_MILLIS)
        flashKey = null
    }
    ChatLog(
        rows = rows,
        style = style,
        callbacks = callbacks,
        header = historyHeaderState(buffer),
        network = client.settings.networkId, target = buffer.name,
        canPage = active && thread == null && client.canRequestOlderHistory(buffer),
        arrivals = arrivals,
        mentionArrivals = mentions,
        revealing = reveal != null,
        modifier = Modifier.fillMaxSize(),
        state = listState,
        bottomInset = bottomInset,
        flashKey = flashKey,
        onNearTop = { client.requestOlderHistory(buffer) },
        reactions = { row ->
            if (row.reactions.isNotEmpty() && !row.redacted) {
                val source = merged?.sources?.get(row.id) ?: shown
                com.kevinpostal.fiberirc.ui.actions.ReactionChips(source.client, source.buffer, row)
            }
        },
        onMarkRead = {
            client.markRead(buffer)
            controller.updateMenuState()
        },
        mediaContent = { row, width ->
            androidx.compose.runtime.CompositionLocalProvider(LocalPreviewClosed provides { hiddenMediaRevision++ }) {
                slots.mediaContent(merged?.sources?.get(row.parent.id) ?: shown, row, width)
            }
        },
    )
    MessageMenuHost(
        state = menu,
        client = client,
        buffer = buffer,
        moderation = moderation,
        onReply = { line ->
            if (thread == null) {
                controller.requestComposer(ComposerRequest.Reply(buffer, line))
            } else {
                controller.requestComposer(ComposerRequest.Focus)
            }
        },
        onQuote = { controller.requestComposer(ComposerRequest.Quote(buffer, it)) },
        onPrivateReply = { line ->
            val reply = if (controller.current?.buffer === buffer) {
                com.kevinpostal.fiberirc.data.irc.DraftActions.privateReply(client, buffer, line)
            } else null
            if (reply == null) {
                android.widget.Toast.makeText(context, "Private reply is no longer available.", android.widget.Toast.LENGTH_LONG).show()
            } else {
                val (nick, quote) = reply
                val query = client.queryBuffer(nick)
                if (query.draft.isEmpty()) query.draft = quote
                else android.widget.Toast.makeText(context, "Kept your existing draft for $nick.", android.widget.Toast.LENGTH_LONG).show()
                controller.show(query, client)
                controller.requestComposer(ComposerRequest.Focus)
            }
        },
        onEdit = { controller.requestComposer(ComposerRequest.Edit(it)) },
        onPreviewClosed = { hiddenMediaRevision++ },
    )
}

/** How long a revealed search result keeps its flash key (MessageRow's 1.2 s hold + 0.6 s fade). */
private const val FLASH_MILLIS = 1800L
internal val LocalPreviewClosed = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

/** A URL opens per Open Links In App; a channel name joins (or shows) it on the same network. */
private fun openLink(context: Context, controller: ShellController, client: IrcClient, link: ChatLink, openLinksInApp: Boolean, removeTrackers: Boolean) {
    when (link) {
        is ChatLink.Url -> {
            AgentBotRoute.link(link.url)?.let { AppRouter.openAgent(it); return }
            val site = controller.api.baseUrl
            if (!AppRouter.openAccount(link.url, site) && !AppRouter.openHub(link.url, site) &&
                !AppRouter.openStyle(link.url, site) && !AppRouter.openMedia(link.url, site)) {
                LinkOpener.open(context, link.url, openLinksInApp, removeTrackers)
            }
        }
        is ChatLink.Channel -> controller.open(BufferLink.Join(client.settings.networkId, link.name))
    }
}
