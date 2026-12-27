package com.kevinpostal.fiberirc.ui.shell

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.NetworkInfo
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.channelMembers
import com.kevinpostal.fiberirc.data.api.deleteNetwork
import com.kevinpostal.fiberirc.data.api.disconnectNetwork
import com.kevinpostal.fiberirc.data.api.networks
import com.kevinpostal.fiberirc.data.api.reconnectNetwork
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.irc.mentions
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.ShareTarget
import com.kevinpostal.fiberirc.data.prefs.ShareTargetsStore
import com.kevinpostal.fiberirc.ui.chat.HighlightMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant

/** An `irc(s)://` link's host for Add a Network when the account has no network on it. */
data class NetworkPrefill(val host: String, val port: Int?, val tls: Boolean)

/** The buffer in the chat: [unreadSince] is the read marker when it was opened with unread rows (New messages). */
class ShownBuffer(val client: IrcClient, val buffer: IrcBuffer, val unreadSince: Instant?)

/**
 * Screens other milestones own, opened from the drawer, the shell's shortcuts and links. [SessionHost] pushes each
 * (M9 management screens, M11 settings) over the shell.
 */
class ShellNavigation(
    val openSettings: () -> Unit,
    /** Settings → Highlight Words, pushed over the hub (the Activity feed's edit button). */
    val openHighlightWords: () -> Unit,
    /** Add a Network ([prefill] from an `irc(s)://` link, else empty). */
    val addNetwork: (prefill: NetworkPrefill?) -> Unit,
    /** Edit Connection with the network's `GET /api/networks` row. */
    val editNetwork: (NetworkInfo) -> Unit,
    /** The server's channel list (`ChannelListScreen`) for the client. */
    val browseChannels: (IrcClient) -> Unit,
    val whois: (IrcClient, nick: String) -> Unit,
    val displayOptions: (IrcClient, IrcBuffer) -> Unit,
    /** Delete Active Conversations… (`ConversationCleanupScreen`). */
    val conversationCleanup: () -> Unit,
    /** A channel's Channel Info (the chat title's tap). */
    val channelInfo: (IrcClient, IrcBuffer) -> Unit,
    /** `ReorderScreen(title, items (id, title), save)`. */
    val reorder: (title: String, items: List<Pair<String, String>>, save: suspend (List<String>) -> Unit) -> Unit,
    /** A channel's or conversation's encryption (lock, audience, mode, safety number, OpenPGP peer key). */
    val conversationEncryption: (IrcClient, IrcBuffer) -> Unit,
    /** Settings → Encryption (devices, backup, linking, defaults, unlock). */
    val encryptionSettings: () -> Unit,
    val voice: com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner? = null,
    val openAudio: (String?) -> Unit = {},
    val findSender: ((IrcClient, IrcBuffer, String) -> Unit)? = null,
    val messengerSettings: (() -> Unit)? = null,
    val appearance: (() -> Unit)? = null,
)

/** A small dialog the shell shows (`Prompts.swift`, confirmations, errors). */
sealed interface ShellPrompt {
    /** "Which network?" before [then]. */
    class ChooseNetwork(val clients: List<IrcClient>, val then: (IrcClient) -> Unit) : ShellPrompt
    class JoinChannel(val client: IrcClient) : ShellPrompt
    class SendMessage(val client: IrcClient) : ShellPrompt
    class Invite(val client: IrcClient, val channel: IrcBuffer) : ShellPrompt
    class Confirm(val title: String, val message: String, val action: String, val perform: () -> Unit) : ShellPrompt
    class Error(val title: String, val message: String) : ShellPrompt
}

/** A request from the shell to the shown chat's composer ([ShellController.composerRequest]). */
sealed interface ComposerRequest {
    class Reply(val buffer: IrcBuffer, val line: IrcLine) : ComposerRequest
    /** Member sheet "Mention": an empty composer gets `"nick: "`, otherwise `"nick "` at the cursor. */
    class Mention(val nick: String) : ComposerRequest

    /** Double tap on someone's message: a reply to [nick] (same insertion rule as [Mention]). */
    class ReplyToSender(val nick: String) : ComposerRequest
    class Quote(val buffer: IrcBuffer, val line: IrcLine) : ComposerRequest

    /** Message menu "Edit": load [line] into the composer as a `+draft/edit`. */
    class Edit(val line: IrcLine) : ComposerRequest

    /** Message menu "Reply" inside a thread: focus the composer. */
    data object Focus : ComposerRequest
}

/**
 * The client a link names: the raw network id first, then the id-or-name network key (direct-ircd
 * fallback networks have no id). Every link kind (buffer taps, conversation shortcuts, joins, App Links)
 * resolves through this so a tap for server B routes to B no matter which server is selected.
 */
internal fun routeClient(clients: List<IrcClient>, network: String): IrcClient? =
    clients.firstOrNull { it.settings.networkId == network || IrcSessionManager.networkKey(it) == network }

/**
 * The signed-in session's UI state (ports the non-layout half of `SessionViewController.swift`): the shown buffer,
 * back/forward history, the buffer to restore at launch, links waiting for their buffer, the menu button's unread
 * state, share-target publishing, the drawer's row actions and the foreground refresh. Compose reads its
 * `mutableStateOf` fields; everything runs on the main thread.
 *
 * @param sessionPrefs where the last shown buffer persists (`session.lastBuffer` on iOS).
 */
class ShellController(
    val manager: IrcSessionManager,
    internal val api: SiteApi,
    private val stores: AccountStores,
    private val deviceSettings: DeviceSettingsStore,
    private val shareTargets: ShareTargetsStore,
    private val sessionPrefs: SharedPreferences,
    private val scope: CoroutineScope,
    /** Screens other milestones own (settings, management sheets). */
    val navigation: ShellNavigation,
) : IrcClientListener {
    constructor(
        context: Context,
        manager: IrcSessionManager,
        api: SiteApi,
        stores: AccountStores,
        deviceSettings: DeviceSettingsStore,
        shareTargets: ShareTargetsStore,
        scope: CoroutineScope,
        navigation: ShellNavigation,
    ) : this(manager, api, stores, deviceSettings, shareTargets,
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE), scope, navigation)

    /**
     * The hub's hook into user-driven buffer shows (row taps, switcher picks, links): the hub opens a thread
     * for each. Restores and replacements show without it, so launching never opens a thread by itself.
     */
    var onShown: ((client: IrcClient, buffer: IrcBuffer) -> Unit)? = null

    var current by mutableStateOf<ShownBuffer?>(null)
        private set
    // Selection also exists under the hub or a modal. Only a focused transcript consumes push badges.
    internal var visibleChat by mutableStateOf<BufferKey?>(null)
    internal val appearanceSettings get() = deviceSettings.settings

    /** The thread (parent msgid) shown over the chat, or null; Back returns to the buffer. */
    var thread by mutableStateOf<String?>(null)
        private set
    var menuState by mutableStateOf(MenuState.NONE)
        private set

    var prompt by mutableStateOf<ShellPrompt?>(null)

    /** Network ids whose Archives group is open (this session only). */
    var expandedArchives by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Clients whose link last dropped with an error (warning icon on the network row). */
    var failed by mutableStateOf<Set<IrcClient>>(emptySet())
        private set

    val history = BufferHistory()

    private var restoreKey: BufferKey? = sessionPrefs.getString(KEY_LAST_BUFFER, null)?.let(BufferKey::parse)
    private var restorePending = restoreKey != null
    private val finishedReplay = HashSet<IrcClient>()
    private var userPicked = false

    /** The shown buffer is the stand-in server buffer, replaced by the first channel as soon as one exists. */
    private var showingFallback = false

    /** A link that named a buffer or network not here yet; retried as buffers arrive. */
    private var pendingLink: BufferLink? = null
    private var started = false
    private var tornDown = false
    internal val hub get() = stores.networkLayout.hub
    internal var manageServer by mutableStateOf<IrcClient?>(null)
    internal var messenger by mutableStateOf<BufferKey?>(null)
    internal var arrival by mutableStateOf<BufferKey?>(null, androidx.compose.runtime.referentialEqualityPolicy())
    internal var friendsOpen by mutableStateOf(false)
    internal var profile by mutableStateOf<BufferKey?>(null)
    internal var card by mutableStateOf<Triple<IrcClient, IrcBuffer, String>?>(null)
    internal var launchBackup by mutableStateOf(false)
    internal var showRoster by mutableStateOf(false)
    internal var supportUnread by mutableStateOf(0)
    internal var holiday by mutableStateOf<String?>(null)
    internal var versions by mutableStateOf<Pair<IrcClient, IrcBuffer>?>(null)
    internal var notice by mutableStateOf<Triple<IrcClient, IrcBuffer, String>?>(null)
    internal fun openMessenger(c: IrcClient, b: IrcBuffer) {
        if (b.kind != IrcBufferKind.QUERY || stores.blockList.isBlocked(b.name) || hidden(c, b) || b.name.equals("MemoServ", true)) {
            prompt = ShellPrompt.Error("Messenger", "This conversation is hidden, ignored or unavailable.")
            return
        }
        if (stores.archiveList.isArchived(c.settings.networkId, b.name)) setArchived(false, c, b)
        val key = BufferKey.of(c, b)
        hub.retain(listOf(key.string) + hub.chips)
        friendsOpen = false
        messenger = key
    }
    internal var pinScope: String? = null
    internal var hubPage by mutableStateOf<String?>(null)
    internal fun saveHub(next: com.kevinpostal.fiberirc.data.prefs.HubLayout, reset: Boolean = false) =
        run("Couldn't save hub layout", refreshNetworks = false) { hub.save(api, next, reset) }

    internal fun hidden(c: IrcClient, b: IrcBuffer) = BufferKey.of(c, b).string.lowercase() in hub.hidden

    internal fun focusNetwork(c: IrcClient) {
        val target = hub.last(stripKey(c))?.let(c::buffer)?.takeUnless {
            hidden(c, it) || stores.archiveList.isArchived(c.settings.networkId, it.name)
        } ?: c.serverBuffer
        show(target, c)
    }

    val clients: List<IrcClient> get() = manager.clients.value

    init {
        manager.configure = ::wire
        manager.addListener(this)
    }

    /**
     * The session's rules on a client: highlights include the account's highlight words; a muted buffer never
     * counts highlights; "Mark As Read Automatically" decides whether showing a buffer reads it.
     */
    private fun wire(c: IrcClient) {
        val network = c.settings.networkId
        if (network.isNotBlank()) {
            c.restoreMonitored(deviceSettings.monitored(network))
            c.persistMonitored = { deviceSettings.saveMonitored(network, it) }
        }
        c.isHighlight = { line: IrcLine, nick: String ->
            val policy = stores.notificationPolicy.view.value?.policy?.highlight
            val sender = line.sender
            val excluded = policy != null && sender != null && (
                (policy.ignoreServices && c.serviceIdentity(sender, line.senderMask?.substringAfter('@').orEmpty())) ||
                    policy.exclude.any { mask -> com.kevinpostal.fiberirc.data.prefs.BlockListStore.glob(mask,
                        if ('!' in mask) "$sender!${line.senderMask.orEmpty()}" else sender) }
                )
            !excluded && (line.mentions(nick) || HighlightMatcher.matches(line, stores.accountSettings.highlightWords.value, nick, stores.accountSettings.highlightOptions.value))
        }
        c.isMuted = { b -> effective(BufferPrefsStore.Key.MUTE, c, b) }
        c.cleanSentUrls = { deviceSettings.settings.value.removeTrackers }
        c.autoMarksRead = { b -> effective(BufferPrefsStore.Key.MARK_AS_READ, c, b) }
        c.ignored = stores.blockList::matchesIdentity
    }

    /** A buffer pref as [b] on [c] uses it (its own value, else the device/account default). */
    fun effective(k: BufferPrefsStore.Key, c: IrcClient, b: IrcBuffer): Boolean = stores.bufferPrefs.effective(
        k, c.settings.networkId, b.name, deviceSettings.settings.value, stores.accountSettings.display.value.formatColors,
    )

    /** The session appeared (`viewDidLoad`): pick the buffer, follow a waiting link, refresh account and networks. */
    fun start() {
        if (started || tornDown) return
        started = true
        restoreSelection()
        pendingLink?.let { pendingLink = null; open(it) }
        refreshAccount(syncing = false)
        refreshNetworks()
    }

    /** Leaving for the sign-in screen: stops listening (the owner stops [manager]). */
    fun tearDown() {
        if (tornDown) return
        tornDown = true
        manager.removeListener(this)
    }

    // region Back and forward

    /** Two-finger swipe: right goes back, left goes forward; skips entries whose buffer is gone. */
    fun twoFingerSwipe(back: Boolean) {
        if (thread != null) return
        val cur = current ?: return
        val curKey = BufferKey.of(cur.client, cur.buffer)
        while (true) {
            val target = (if (back) history.goBack(curKey) else history.goForward(curKey)) ?: return
            val found = resolve(target) ?: continue
            show(found.second, found.first, recordHistory = false)
            return
        }
    }

    // endregion

    // region Pushed screens

    /** The thread of [parentMsgid] in the shown buffer, over the chat. */
    fun openThread(parentMsgid: String) {
        if (current == null) return
        thread = parentMsgid
    }

    fun closeThread() {
        thread = null
    }

    fun openSettings() {
        navigation.openSettings()
    }

    /** Edit Connection for [c]'s network: its `GET /api/networks` row, fetched first when not loaded yet. */
    fun editConnection(c: IrcClient) {
        val id = c.settings.networkId
        if (id.isEmpty()) return
        manager.networkInfos.value.firstOrNull { it.id == id }?.let { return navigation.editNetwork(it) }
        scope.launch {
            api.networks().fold(
                onSuccess = { infos ->
                    if (tornDown) return@fold
                    infos.firstOrNull { it.id == id }?.let(navigation.editNetwork)
                },
                onFailure = { showError("Couldn't load ${c.settings.networkName}", it) },
            )
        }
    }

    /** A network was reconnected, disconnected, deleted or saved: fresh network rows and clients. */
    fun networksChanged() {
        refreshNetworks()
        syncNetworks()
    }

    // endregion

    // region Buffers

    private fun resolve(k: BufferKey): Pair<IrcClient, IrcBuffer>? {
        val c = clients.firstOrNull { IrcSessionManager.networkKey(it) == k.network } ?: return null
        val b = c.buffer(k.buffer) ?: return null
        return c to b
    }

    /** The buffer in the chat. */
    val shownBuffer: BufferKey? get() = current?.let { BufferKey.of(it.client, it.buffer) }

    /**
     * Shows [buffer] in the chat: starts it at its unread rows and marks it read (when it reads automatically). A
     * pick by the user also records history and becomes the buffer to restore next launch. Picking the buffer already shown returns to its chat (a thread closes).
     * The composer keeps each buffer's draft in [IrcBuffer.draft] itself.
     */
    fun show(buffer: IrcBuffer, client: IrcClient, userInitiated: Boolean = true, recordHistory: Boolean = true) {
        if (userInitiated) {
            hub.hide(BufferKey.of(client, buffer).string, false)
            hub.remember(stripKey(client), buffer.name)
            if (buffer.kind == IrcBufferKind.QUERY && stores.archiveList.isArchived(client.settings.networkId, buffer.name)) {
                setArchived(false, client, buffer)
            }
            messenger = null
            userPicked = true
            restorePending = false
            onShown?.invoke(client, buffer)
        }
        val cur = current
        if (cur != null && cur.buffer === buffer) {
            if (userInitiated) thread = null
            return
        }
        var switched = false
        if (cur != null && recordHistory && userInitiated) {
            history.visit(BufferKey.of(cur.client, cur.buffer))
            switched = true
        }
        showingFallback = false
        thread = null
        val since = if (buffer.unreadCount > 0) buffer.readMarker else null
        current = ShownBuffer(client, buffer, since)
        updateMenuState()
        val k = BufferKey.of(client, buffer)
        if (messenger == null && (userInitiated || !restorePending)) sessionPrefs.edit().putString(KEY_LAST_BUFFER, k.string).apply()
        if (buffer.kind != IrcBufferKind.SERVER) shareTargets.noteRecent(k.network, k.buffer)
        scheduleShareTargets()
        refreshMembers()
        if (switched) showTip(FirstRunTip.TWO_FINGER)
    }

    /** Shows [t] at the top of the chat for 2.5 s unless it was shown before on this install. */
    fun showTip(t: FirstRunTip) {
        if (sessionPrefs.getBoolean(t.key, false)) return
        sessionPrefs.edit().putBoolean(t.key, true).apply()
        tip = t
    }

    /** The first-run tip showing now ([ShellScreen] clears it after 2.5 s). */
    var tip by mutableStateOf<FirstRunTip?>(null)

    /**
     * What the shown chat's composer should do next (the composer slot applies it, then calls
     * [consumeComposerRequest]): a mention from the member sheet, a reply-to-sender from a double tap, an edit or a
     * focus from the message menu.
     */
    var composerRequest by mutableStateOf<ComposerRequest?>(null)
        private set

    fun requestComposer(r: ComposerRequest) {
        composerRequest = r
    }

    /** The composer applied [r]; a newer request stays. */
    fun consumeComposerRequest(r: ComposerRequest) {
        if (composerRequest === r) composerRequest = null
    }

    /** A search result for the shown chat to scroll to and flash ([BufferScreen] applies it, then [consumeReveal]). */
    var reveal by mutableStateOf<IrcLine?>(null)
        private set

    /** Search picked [line] in the shown buffer: back to the buffer's chat, scrolled to it. */
    fun reveal(line: IrcLine) {
        thread = null
        reveal = line
    }

    fun consumeReveal(line: IrcLine) {
        if (reveal === line) reveal = null
    }

    /**
     * The buffer to open while the user hasn't picked one: the last session's buffer once it exists, else the
     * first channel, else (until one appears) the first client's server buffer.
     */
    private fun restoreSelection() {
        if (!started || userPicked) return
        val k = restoreKey
        if (restorePending && k != null) {
            resolve(k)?.let { (c, b) ->
                restorePending = false
                show(b, c, userInitiated = false, recordHistory = false)
                return
            }
        }
        if (current != null && !showingFallback) return
        val c = clients.firstOrNull { cl -> cl.buffers.any { it.kind == IrcBufferKind.CHANNEL } }
        val b = c?.buffers?.firstOrNull { it.kind == IrcBufferKind.CHANNEL }
        if (c != null && b != null) {
            show(b, c, userInitiated = false, recordHistory = false)
        } else if (current == null) {
            val first = clients.firstOrNull() ?: return
            show(first.serverBuffer, first, userInitiated = false, recordHistory = false)
            showingFallback = true
        }
    }

    /**
     * The shown buffer went away (left, closed, network removed): back to the previous buffer, else the client's
     * (or the first client's) server buffer.
     */
    private fun showReplacement(client: IrcClient) {
        current = null
        thread = null
        var target: Pair<IrcClient, IrcBuffer>? = null
        while (target == null) {
            val k = history.popBack() ?: break
            target = resolve(k)
        }
        if (target == null) {
            val c = clients.firstOrNull { it === client } ?: clients.firstOrNull()
            if (c != null) target = c to c.serverBuffer
        }
        val (c, b) = target ?: return
        show(b, c, userInitiated = false, recordHistory = false)
    }

    /** Opens [link]; one naming a network or buffer that isn't here yet waits for it. */
    fun open(link: BufferLink) {
        if (!started || current == null) {
            pendingLink = link
            return
        }
        pendingLink = resolveLink(link)
    }

    /** Follows [link] as far as it can; returns what is still to wait for (null: done, or nothing to wait for). */
    private fun resolveLink(link: BufferLink): BufferLink? = when (link) {
        is BufferLink.Buffer -> if (openBuffer(link.networkId, link.name)) null else link
        is BufferLink.Key -> {
            val k = BufferKey.parse(link.id)
            if (k == null) null else if (openBuffer(k.network, k.buffer)) null else link
        }
        is BufferLink.Join -> {
            // Same client rule as every other link kind: a join for server B never lands on server A.
            val c = routeClient(clients, link.networkId)
            if (c == null) {
                link
            } else {
                val name = if (link.channel.startsWith("#") || link.channel.startsWith("&")) link.channel else "#${link.channel}"
                if (c.buffer(name)?.joined != true && c.canAutoJoin(name)) c.joinChannel(name)
                val b = c.buffer(name)
                if (b == null) link else { show(b, c); null }
            }
        }
        is BufferLink.Web -> {
            val route = WebBufferRoute.parse(link.url)
            if (route == null) {
                null
            } else {
                val c = clients.firstOrNull { it.settings.networkName.equals(route.networkName, ignoreCase = true) }
                when {
                    c == null -> link
                    route.buffer == null -> { show(c.serverBuffer, c); null }
                    openBuffer(IrcSessionManager.networkKey(c), route.buffer) -> null
                    else -> link
                }
            }
        }
        is BufferLink.Irc -> resolveIrcLink(link)
    }

    private fun resolveIrcLink(link: BufferLink.Irc): BufferLink? {
        val route = IrcLinkRoute.parse(link.url) ?: return null
        if (!manager.networksLoaded.value) return link
        val info = manager.networkInfos.value.firstOrNull { it.host?.equals(route.host, ignoreCase = true) == true }
        if (info == null) {
            navigation.addNetwork(NetworkPrefill(route.host, route.port, route.tls))
            return null
        }
        val c = routeClient(clients, info.id) ?: return link
        val first = route.channels.firstOrNull()
        if (first == null) {
            show(c.serverBuffer, c)
            return null
        }
        for (name in route.channels.drop(1)) if (c.buffer(name)?.joined != true) c.joinChannel(name)
        return resolveLink(BufferLink.Join(info.id, first))
    }

    /** Selects the buffer; an unknown nick gets a new conversation. */
    private fun openBuffer(network: String, name: String): Boolean {
        val c = routeClient(clients, network) ?: return false
        val isChannel = name.startsWith("#") || name.startsWith("&")
        val b = c.buffer(name) ?: when {
            !isChannel -> c.queryBuffer(name)
            BufferKey(stripKey(c), name).string.lowercase() in hub.hidden -> c.channelBuffer(name)
            else -> return false
        }
        show(b, c)
        return true
    }

    /** HIGHLIGHT when another buffer has unread highlights, else UNREAD when one has unread messages. */
    fun updateMenuState() {
        var state = MenuState.NONE
        scan@ for (c in clients) {
            for (b in c.buffers) {
                if (b === current?.buffer) continue
                if (b.highlightCount > 0) {
                    state = MenuState.HIGHLIGHT
                    break@scan
                }
                if (b.unreadCount > 0) state = MenuState.UNREAD
            }
        }
        menuState = state
    }

    // endregion

    // region Drawer model and keyboard navigation

    /** The drawer's rows ([BufferListModel.rows]) for the current clients and account layout. */
    fun drawerRows(): List<BufferRow> {
        val cs = clients
        return BufferListModel.rows(
            clients = cs.map { cl -> BufferListClient(cl.settings.networkId,
                if (hub.hidden.isEmpty()) cl.buffers else cl.buffers.filterNot { hidden(cl, it) }) },
            pins = visiblePins(null),
            archived = stores.archiveList.keys.value.toSet(),
            collapsed = stores.networkLayout.collapsed.value,
            networkOrder = stores.networkLayout.networkOrder.value,
            expandedArchives = expandedArchives,
            connected = cs.map { it.state == IrcState.CONNECTED },
        )
    }

    /** The client and buffer a row stands for: the buffer itself, or a network's server buffer. */
    fun target(row: BufferRow): Pair<IrcClient, IrcBuffer>? {
        val cs = clients
        return when (row) {
            is BufferRow.Pinned -> cs.getOrNull(row.client)?.let { it to row.buffer }
            is BufferRow.Buffer -> cs.getOrNull(row.client)?.let { it to row.buffer }
            is BufferRow.Archived -> cs.getOrNull(row.client)?.let { it to row.buffer }
            is BufferRow.Network -> cs.getOrNull(row.client)?.let { it to it.serverBuffer }
            else -> null
        }
    }

    /** The buffers of the drawer's rows, top to bottom, each once (a pinned buffer at its pin). */
    fun navigationOrder(): List<Pair<IrcClient, IrcBuffer>> {
        val seen = HashSet<Int>()
        return drawerRows().mapNotNull(::target).filter { seen.add(System.identityHashCode(it.second)) }
    }

    fun quickSwitchEntries(friends: List<com.kevinpostal.fiberirc.data.people.Friend> = emptyList()): List<QuickSwitchEntry> {
        val order = navigationOrder().toMutableList()
        val listed = order.mapTo(HashSet()) { it.second }
        for (c in clients) for (b in c.buffers) if (listed.add(b)) order.add(c to b)
        val entries = order.mapNotNullTo(ArrayList()) { (c, b) ->
            if (b.kind == IrcBufferKind.SERVER || hidden(c, b)) return@mapNotNullTo null
            val label = when {
                b.kind == IrcBufferKind.CHANNEL && !b.joined -> "Left"
                stores.archiveList.isArchived(c.settings.networkId, b.name) -> "Closed"
                else -> ""
            }
            QuickSwitchEntry(c, b, b.name, label)
        }
        friends.mapNotNull { f ->
            val c = routeClient(clients, f.networkId) ?: return@mapNotNull null
            if (c.buffer(f.nick) != null || stores.blockList.isBlocked(f.nick) ||
                BufferKey(f.networkId, f.nick).string.lowercase() in hub.hidden) return@mapNotNull null
            QuickSwitchEntry(c, null, f.nick, if (c.presence(f.nick) == true) "Online friend" else "Friend")
        }.sortedByDescending { it.client.presence(it.name) == true }.let(entries::addAll)
        return entries
    }

    /** Shows the buffer [delta] rows away in the drawer order (the nearest unread one with [unreadOnly]). */
    fun step(delta: Int, unreadOnly: Boolean) {
        val order = navigationOrder()
        var i = order.indexOfFirst { it.second === current?.buffer }.takeIf { it >= 0 } ?: if (delta > 0) -1 else order.size
        repeat(order.size) {
            i += delta
            if (unreadOnly) i = Math.floorMod(i, order.size)
            val e = order.getOrNull(i) ?: return
            if (!unreadOnly || e.second.unreadCount > 0 || e.second.highlightCount > 0) {
                show(e.second, e.first)
                return
            }
        }
    }

    fun markChannelRead() {
        val cur = current ?: return
        cur.client.markRead(cur.buffer)
        updateMenuState()
    }

    fun markAllChannelsRead() {
        for (c in clients) for (b in c.buffers) c.markRead(b)
        updateMenuState()
    }

    fun toggleArchives(networkId: String) {
        expandedArchives = if (networkId in expandedArchives) expandedArchives - networkId else expandedArchives + networkId
    }

    // endregion

    // region Drawer row actions (BufferListViewController context menus)

    /** Collapses or expands [c]'s network (the row's chevron and long-press item); no-op without a network id. */
    fun toggleCollapsed(c: IrcClient) {
        val id = c.settings.networkId
        if (id.isEmpty()) return
        val collapsed = id in stores.networkLayout.collapsed.value
        val name = c.settings.networkName
        run(if (collapsed) "Couldn't expand $name" else "Couldn't collapse $name", refreshNetworks = false) {
            stores.networkLayout.setCollapsed(!collapsed, id)
        }
    }

    fun canDisconnect(client: IrcClient): Boolean {
        val info = manager.networkInfos.value.singleOrNull { it.id == client.settings.networkId } ?: return false
        return info.systemManaged != true && !info.host.orEmpty().trimEnd('.').equals("irc.ircfiber.com", true)
    }

    fun reconnectNetwork(c: IrcClient) = run("Couldn't reconnect ${c.settings.networkName}") {
        show(c.serverBuffer, c)
        api.reconnectNetwork(c.settings.networkId).getOrThrow()
        manager.refreshNetworks()
    }

    fun disconnectNetwork(c: IrcClient) = run("Couldn't disconnect ${c.settings.networkName}") {
        check(canDisconnect(c)) { "This connection is managed by IRC Fiber." }
        api.disconnectNetwork(c.settings.networkId).getOrThrow()
    }

    fun setPinned(pinned: Boolean, c: IrcClient, b: IrcBuffer) =
        run(if (pinned) "Couldn't pin ${b.name}" else "Couldn't unpin ${b.name}", refreshNetworks = false) {
            stores.pinList.setPinned(pinned, c.settings.networkId, b.name)
        }

    fun setArchived(archived: Boolean, c: IrcClient, b: IrcBuffer) =
        run(if (archived) "Couldn't archive ${b.name}" else "Couldn't unarchive ${b.name}", refreshNetworks = false) {
            if (archived) shelve(c, b)
            else stores.archiveList.unarchive(c.settings.networkId, b.name)
        }

    internal suspend fun shelve(c: IrcClient, b: IrcBuffer) {
        stores.archiveList.archive(c.settings.networkId, b.name)
        if (current?.buffer === b && stores.archiveList.isArchived(c.settings.networkId, b.name)) show(c.serverBuffer, c)
    }

    internal fun clearHistory(c: IrcClient, b: IrcBuffer) {
        prompt = ShellPrompt.Confirm("Clear backlog?", "Remove saved history for ${b.name.ifEmpty { c.settings.networkName }} on every device?", "Clear") {
            run("Couldn't clear backlog", false) { c.clearBacklog(api, b) }
        }
    }

    internal fun dismissRefusal(c: IrcClient, b: IrcBuffer) {
        if (!b.joined && c.lastJoinRefusal(b) != null) c.partBuffer(b)
        updateMenuState()
    }

    /** Leave asks first: through the bouncer the PART leaves on every device. The channel stays, parted. */
    fun confirmLeave(c: IrcClient, b: IrcBuffer) {
        val message = if (c.settings.viaBouncer) {
            "You'll leave ${b.name} on every device signed in to your account."
        } else {
            "You'll leave ${b.name}."
        }
        prompt = ShellPrompt.Confirm("Leave ${b.name}?", message, "Leave") { c.partBuffer(b) }
    }

    fun confirmDelete(c: IrcClient, b: IrcBuffer) {
        val message = if (b.kind == IrcBufferKind.QUERY) {
            "The conversation with ${b.name} is removed from the list."
        } else {
            "${b.name} is removed from the list."
        }
        val warning = if (b.joined && b.kind == IrcBufferKind.CHANNEL) " You will also leave the channel." else ""
        prompt = ShellPrompt.Confirm("Delete ${b.name}?", "$message$warning This won't clear saved history.", "Delete") {
            hub.hide(BufferKey.of(c, b).string, true)
            c.close(b)
            current?.let { onShown?.invoke(it.client, it.buffer) }
        }
    }

    fun confirmDeleteNetwork(c: IrcClient) {
        if (!canDisconnect(c)) return
        val name = c.settings.networkName
        val id = c.settings.networkId
        prompt = ShellPrompt.Confirm(
            "Delete $name?",
            "The network, its channels and its history are removed from your account.",
            "Delete",
        ) { run("Couldn't delete $name") { api.deleteNetwork(id).getOrThrow() } }
    }

    /** The account's networks in drawer order, for Reorder Connections. */
    fun networkItems(): List<Pair<String, String>> = drawerRows().mapNotNull { row ->
        val c = (row as? BufferRow.Network)?.let { clients.getOrNull(it.client) } ?: return@mapNotNull null
        if (c.settings.networkId.isEmpty()) null else c.settings.networkId to c.settings.networkName
    }

    fun reorderConnections() {
        navigation.reorder("Reorder Connections", networkItems()) { stores.networkLayout.setNetworkOrder(it) }
    }

    internal fun visiblePins(network: String?): List<String> = stores.pinList.keys.value.filter { raw ->
        val key = BufferKey.parse(raw) ?: return@filter false
        (network == null || key.network == network) && raw.lowercase() !in hub.hidden &&
            !stores.archiveList.isArchived(key.network, key.buffer) && routeClient(clients, key.network)?.buffer(key.buffer) != null
    }

    fun reorderPins() {
        val visible = visiblePins(pinScope)
        navigation.reorder("Reorder Pins", visible.map { it to it.substringAfter(':') }) { ordered ->
            val current = stores.pinList.keys.value
            val subset = ordered.filter { it in current && it in visible }.toSet()
            val replacement = subset.iterator()
            stores.pinList.setOrder(current.map { if (it in subset) replacement.next() else it })
        }
    }

    /** Runs a save; a failure shows [failureTitle]. Network calls then refresh the network rows and clients. */
    private fun run(failureTitle: String, refreshNetworks: Boolean = true, work: suspend () -> Unit) {
        scope.launch {
            try {
                work()
                if (refreshNetworks) networksChanged()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                showError(failureTitle, e)
            }
        }
    }

    fun showError(title: String, e: Throwable) {
        prompt = ShellPrompt.Error(title, e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
    }

    // endregion

    // region Prompts (Prompts.swift)

    /** Join a Channel: on [preferred] when given, else the only network, else after asking which one. */
    fun promptJoinChannel(preferred: IrcClient? = null) = chooseNetwork(preferred) { prompt = ShellPrompt.JoinChannel(it) }

    /** Send a Message: a nickname on [preferred] (or the chosen network); opens that conversation. */
    fun promptSendMessage(preferred: IrcClient? = null) = chooseNetwork(preferred) { prompt = ShellPrompt.SendMessage(it) }

    /** Invite to Channel: asks for a nickname; the server's answer shows in the channel. */
    fun promptInvite(client: IrcClient, channel: IrcBuffer) {
        prompt = ShellPrompt.Invite(client, channel)
    }

    private fun chooseNetwork(preferred: IrcClient?, next: (IrcClient) -> Unit) {
        if (preferred != null) return next(preferred)
        val cs = clients
        if (cs.size <= 1) {
            cs.firstOrNull()?.let(next)
            return
        }
        prompt = ShellPrompt.ChooseNetwork(cs, next)
    }

    /** The Join dialog's Join: a key joins here first, since a [BufferLink.Join] carries none. */
    fun join(client: IrcClient, name: String, key: String) {
        if (name.isEmpty()) return
        val channel = if (name.startsWith("#") || name.startsWith("&")) name else "#$name"
        if (client.buffer(channel)?.joined != true) client.joinChannel(channel, key.ifBlank { null })
        open(BufferLink.Buffer(IrcSessionManager.networkKey(client), channel))
    }

    // endregion

    // region Share targets

    private fun scheduleShareTargets() {
        if (tornDown) return
        shareTargets.schedule {
            clients.filter { it.settings.networkId.isNotEmpty() }.flatMap { c ->
                c.buffers.filter { it.kind != IrcBufferKind.SERVER }.map { b ->
                    ShareTarget(
                        networkId = c.settings.networkId,
                        networkName = c.settings.networkName,
                        buffer = b.name,
                        kind = if (b.kind == IrcBufferKind.CHANNEL) ShareTarget.CHANNEL else ShareTarget.QUERY,
                    )
                }
            }
        }
    }

    // endregion

    // region Account and networks

    /** Back in the foreground (`willEnterForeground`): account, networks and the shown channel's members. */
    fun onForeground() {
        if (tornDown || !started) return
        refreshAccount(syncing = true)
        refreshNetworks()
        refreshMembers()
    }

    /**
     * Pins, ignores, per-channel settings and highlight words changed on the web; with
     * [syncing], also networks added or removed there. On failure the last values stay.
     */
    private fun refreshAccount(syncing: Boolean) {
        scope.launch {
            val me = api.me().getOrNull() ?: return@launch
            if (tornDown) return@launch
            stores.reloadFromMe(me)
            migrateLegacyChatScale()
            if (syncing) syncNetworks(me)
        }
    }

    /** Moves the pre-sync local Font Size onto this device's display prefs, once. A failed save is dropped. */
    private suspend fun migrateLegacyChatScale() {
        deviceSettings.takeLegacyChatScalePct()?.let { pct ->
            runCatching { stores.accountSettings.updateDisplay { it.copy(chatScalePct = pct) } }
        }
    }

    private fun refreshNetworks() {
        scope.launch {
            manager.refreshNetworks()
            if (tornDown) return@launch
            pendingLink?.let(::open)
        }
    }

    /** Real names, accounts and hosts of the shown channel's members (the bouncer's names list has nicks only). */
    private fun refreshMembers() {
        val cur = current ?: return
        if (cur.buffer.kind != IrcBufferKind.CHANNEL || cur.client.settings.networkId.isEmpty()) return
        val c = cur.client
        val b = cur.buffer
        scope.launch {
            val rows = api.channelMembers(c.settings.networkId, b.name).getOrNull()
            if (rows.isNullOrEmpty() || tornDown) return@launch
            b.applyDetails(rows)
            onMembersUpdated(c, b)
        }
    }

    /** Brings the clients in line with the account's networks (after an add, edit or delete, and on foreground). */
    fun syncNetworks() {
        scope.launch {
            val me = api.me().getOrNull() ?: return@launch
            syncNetworks(me)
        }
    }

    private suspend fun syncNetworks(me: Me) {
        if (tornDown) return
        val removed = manager.syncNetworks(me)
        if (tornDown) return
        val cur = current
        if (cur != null && removed.any { it === cur.client }) showReplacement(cur.client)
        failed = failed.filterTo(HashSet()) { f -> removed.none { it === f } }
        pendingLink?.let(::open)
        restoreSelection()
        updateMenuState()
        scheduleShareTargets()
        manager.refreshNetworks()
    }

    // endregion

    // region IrcClientListener

    /** Bumped when [current]'s members change, so the member drawer recomposes. */
    var membersRevision by mutableStateOf(0)
        private set

    override fun onStateChanged(client: IrcClient, state: IrcState, error: Throwable?) {
        failed = when {
            state == IrcState.DISCONNECTED && error != null -> failed + client
            state != IrcState.DISCONNECTED -> failed - client
            else -> failed
        }
    }

    override fun onBufferAdded(client: IrcClient, buffer: IrcBuffer) {
        restoreSelection()
        pendingLink?.let(::open)
        updateMenuState()
        scheduleShareTargets()
    }

    override fun onBufferRemoved(client: IrcClient, buffer: IrcBuffer) {
        if (current?.buffer === buffer) showReplacement(client)
        updateMenuState()
        scheduleShareTargets()
    }

    override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
        if (buffer.kind == IrcBufferKind.QUERY && line.kind in setOf(com.kevinpostal.fiberirc.data.irc.IrcLineKind.MESSAGE,
                com.kevinpostal.fiberirc.data.irc.IrcLineKind.ACTION) && !line.sender.equals(client.nick, true) &&
            (!client.settings.viaBouncer || client.attachSynced) && !stores.blockList.matchesIdentity(line.sender.orEmpty(), line.senderMask)) {
            if (stores.archiveList.isArchived(client.settings.networkId, buffer.name)) setArchived(false, client, buffer)
            if (stores.accountSettings.arrival.value != "badge" && !buffer.foregroundTail && !hidden(client, buffer) &&
                !client.serviceIdentity(buffer.name, line.senderMask?.substringAfter('@').orEmpty())) {
                val key = BufferKey.of(client, buffer)
                arrival = key
                scope.launch {
                    kotlinx.coroutines.delay(3000)
                    if (arrival === key) arrival = null
                }
            }
        }
        if (buffer.kind == IrcBufferKind.QUERY && line.kind == com.kevinpostal.fiberirc.data.irc.IrcLineKind.NOTICE &&
            (!client.settings.viaBouncer || client.attachSynced) && !line.sender.equals(client.nick, true) &&
            line.sender != null && !line.text.startsWith('\u0001') && !stores.blockList.matchesIdentity(line.sender, line.senderMask)) {
            notice = Triple(client, buffer, line.id)
        }
        if (buffer !== current?.buffer) updateMenuState()
    }

    override fun onMembersUpdated(client: IrcClient, buffer: IrcBuffer) {
        if (buffer === current?.buffer) membersRevision++
    }

    override fun onBufferUpdated(client: IrcClient, buffer: IrcBuffer) {
        updateMenuState()
    }

    override fun onAttachReplayFinished(client: IrcClient) {
        finishedReplay.add(client)
        if (clients.all { it in finishedReplay }) restorePending = false
    }

    // endregion

    companion object {
        const val PREFS_FILE = "session"
        const val KEY_LAST_BUFFER = "session.lastBuffer"
    }
}
