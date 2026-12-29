package com.kevinpostal.fiberirc.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcEncryptionConfig
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.ShareTargetsStore
import com.kevinpostal.fiberirc.data.prefs.railGroups
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.actions.ModerationDialogs
import com.kevinpostal.fiberirc.ui.actions.rememberModerationController
import com.kevinpostal.fiberirc.ui.activity.ActivityScreen
import com.kevinpostal.fiberirc.ui.components.FloatingTabBar
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.LocalGlassBackdrop
import com.kevinpostal.fiberirc.ui.components.LocalLastPress
import com.kevinpostal.fiberirc.ui.components.LocalScreenBackdrop
import com.kevinpostal.fiberirc.ui.components.TabBarHeight
import com.kevinpostal.fiberirc.ui.components.TabItem
import com.kevinpostal.fiberirc.ui.components.ToastPill
import com.kevinpostal.fiberirc.ui.components.glassBackdrop
import com.kevinpostal.fiberirc.ui.components.rememberGlassBackdrop
import com.kevinpostal.fiberirc.ui.components.trackPress
import com.kevinpostal.fiberirc.ui.people.PeopleScreen
import com.kevinpostal.fiberirc.ui.people.PersonScreen
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.voice.LiveKitVideoRenderer
import com.kevinpostal.fiberirc.ui.voice.VoiceMiniPlayer
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomScreen
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomsScreen
import com.kevinpostal.fiberirc.ui.voice.fiberVoiceClient
import com.kevinpostal.fiberirc.ui.voice.voiceWindowIsLow
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The signed-in session's controller over [manager], created once per composition of the session: starts
 * listening and picks the first buffer; stops listening when it leaves composition. Connecting and stopping
 * [manager] (sign-in, sign-out, rejected credentials) is the session owner's job ([com.kevinpostal.fiberirc.data.Deps]).
 */
@Composable
fun rememberShellController(
    manager: IrcSessionManager,
    api: SiteApi,
    stores: AccountStores,
    deviceSettings: DeviceSettingsStore,
    shareTargets: ShareTargetsStore,
    navigation: ShellNavigation,
): ShellController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(manager) {
        ShellController(context, manager, api, stores, deviceSettings, shareTargets, scope, navigation)
    }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.tearDown() }
    }
    return controller
}

/**
 * The hub (iOS `HubTabBarController`): the four tabs in rail order, each with its own back stack in [router], under a
 * floating glass tab bar the content scrolls beneath ([LocalBottomBarInset]). A row tap, link or switcher pick opens the
 * thread ([BufferScreen]); the channel's members and [pushed] screens open over it with the tab bar still there. The
 * bar badges Home, People and Activity ([HubBadges]) and dots Voice while in a room.
 */
@Composable
fun HubScaffold(
    controller: ShellController,
    api: SiteApi,
    stores: AccountStores,
    deviceSettings: DeviceSettingsStore,
    slots: ChatSlots,
    voice: VoiceRoomOwner,
    apiBaseUrl: String,
    pendingBadges: StateFlow<Map<BufferKey, PendingCounts>>,
    people: com.kevinpostal.fiberirc.data.people.PeopleStore,
    calls: com.kevinpostal.fiberirc.data.calls.CallCenter,
    router: HubRouter,
    /** The screen pushed over the current tab (settings, search, …); the tab bar stays, as on iOS. */
    pushed: (@Composable () -> Unit)?,
    /** The selected tab was tapped: drop what is pushed over it. */
    onPopToRoot: (HubTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val manager = controller.manager
    val moderation = rememberModerationController(api, stores.blockList)
    val agent = LocalAgentHome.current
    val agentEnabled = agent?.hub?.enabled == true
    LaunchedEffect(agentEnabled) { if (!agentEnabled) router.removeAgent() }
    var switcherOpen by rememberSaveable { mutableStateOf(false) }
    var shortcutsOpen by remember { mutableStateOf(false) }
    if (shortcutsOpen) CommandHelp("") { shortcutsOpen = false }
    var membersFor by remember(manager) { mutableStateOf<Pair<IrcClient, IrcBuffer>?>(null) }
    val showMemberPrefixes by stores.accountSettings.showMemberPrefixes.collectAsState()

    // User-driven shows (row taps, switcher picks, links) open their thread; restores don't.
    DisposableEffect(controller, router) {
        controller.onShown = { client, buffer ->
            membersFor = null
            if (router.tab != HubTab.HOME || !router.selectedNetwork.isNullOrEmpty()) router.selectNetwork(stripKey(client))
            onPopToRoot(router.tab)
            router.openThread(BufferKey.of(client, buffer))
        }
        onDispose { controller.onShown = null }
    }

    // Links from intents, notifications and other screens.
    val destination by AppRouter.pendingHub.collectAsState()
    LaunchedEffect(destination) {
        val page = destination ?: return@LaunchedEffect
        controller.messenger = null
        membersFor = null
        onPopToRoot(router.tab)
        controller.hubPage = null
        shortcutsOpen = page == "shortcuts"
        when (page) {
            "shortcuts" -> Unit
            "add-network" -> controller.navigation.addNetwork(null)
            "people", "activity" -> {
                val target = if (page == "people") HubTab.PEOPLE else HubTab.ACTIVITY
                router.popToRoot(target)
                router.select(target)
            }
            else -> controller.hubPage = page
        }
        AppRouter.pendingHub.compareAndSet(page, null)
    }
    val pending by AppRouter.pending.collectAsState()
    LaunchedEffect(pending) {
        val link = pending ?: return@LaunchedEffect
        if (router.tab == HubTab.AGENTBOT) router.select(HubTab.HOME)
        controller.open(link)
        AppRouter.consume(link)
    }

    // Missed-call taps: the person screen once the session is up.
    val pendingPerson by AppRouter.pendingPerson.collectAsState()
    LaunchedEffect(pendingPerson) {
        val person = pendingPerson ?: return@LaunchedEffect
        AppRouter.consumePerson(person)
        router.select(HubTab.PEOPLE)
        router.push(HubRoute.Person(com.kevinpostal.fiberirc.data.people.contactKey(person.first, person.second)))
    }

    // Answering here (or from the notification/activity) lands the call room: show it once joined.
    val answeredCall by calls.active.collectAsState()
    val callIntent by calls.localIntent.collectAsState()
    val callScope = rememberCoroutineScope()
    var shownCallRoom by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(answeredCall?.id) {
        val call = answeredCall
        if (call?.roomId != null && callIntent == call.id) {
            router.select(HubTab.VOICE)
            router.push(HubRoute.Room(call.roomId))
            shownCallRoom = call.roomId
        } else if (call == null) {
            // The call ended: its room is deleted, so its screen would only read "unavailable".
            shownCallRoom?.let { router.dropRoom(it) }
            shownCallRoom = null
        }
    }

    // Back in the foreground (not the launch itself): account, networks and members.
    DisposableEffect(controller) {
        var first = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (first) first = false else controller.onForeground()
            }
        }
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Prevent Auto-Lock while the session is on screen.
    val view = LocalView.current
    val device by deviceSettings.settings.collectAsState()
    DisposableEffect(view, device.preventAutoLock) {
        view.keepScreenOn = device.preventAutoLock
        onDispose { view.keepScreenOn = false }
    }

    /** Opens a buffer's thread: `onShown` pushes the route (history, restore point, read marker follow). */
    fun openThread(client: IrcClient, buffer: IrcBuffer) = controller.show(buffer, client)

    // Tab switches move the shown buffer; a dead route (a buffer that went away) pops.
    val tab = router.tab
    val top = router.top()
    val messenger = controller.messenger
    var underneath by remember(controller) { mutableStateOf<ShownBuffer?>(null) }
    LaunchedEffect(tab, top, messenger) {
        if (messenger != null) {
            if (underneath == null) underneath = controller.current
            val client = routeClient(controller.clients, messenger.network)
            val b = client?.buffer(messenger.buffer)
            if (client != null && b != null) controller.show(b, client, userInitiated = false, recordHistory = false)
            return@LaunchedEffect
        }
        val restore = underneath
        underneath = null
        if (restore != null && top !is HubRoute.Thread && restore.client in controller.clients && restore.buffer in restore.client.buffers) {
            controller.show(restore.buffer, restore.client, userInitiated = false, recordHistory = false)
        }
        val route = top as? HubRoute.Thread ?: return@LaunchedEffect
        val client = manager.client(route.key.network) ?: run { router.pop(); return@LaunchedEffect }
        val buffer = client.buffer(route.key.buffer) ?: run { router.pop(); return@LaunchedEffect }
        if (controller.current?.buffer !== buffer) {
            controller.show(buffer, client, userInitiated = false, recordHistory = false)
        }
    }
    val currentKey = controller.current?.let { BufferKey.of(it.client, it.buffer) }

    BackHandler(enabled = controller.thread != null || top != null || tab != HubTab.HOME) {
        if (controller.thread != null) controller.closeThread() else router.pop()
    }
    // Leaving the thread closes its members page with it.
    LaunchedEffect(top, tab) { if (top !is HubRoute.Thread) membersFor = null }

    // Tab badges over every buffer, muted never badging (ports `hubCounts.ts`); background pushes' noted
    // per-server counts fold in until the gateway recount replaces them.
    val peopleRevision = manager.revision.collectAsState().value
    val clients by manager.clients.collectAsState()
    val toasts = remember(people, calls) { HubToasts() }
    val bufferOverrides by stores.bufferPrefs.values.collectAsState()
    val notificationDefaults by stores.notificationPolicy.view.collectAsState()
    LaunchedEffect(bufferOverrides, notificationDefaults?.policy?.networks, clients) {
        for (client in clients) for (chat in client.buffers) {
            if (chat.highlightCount > 0 && client.isMuted(chat)) chat.highlightCount = 0
        }
    }
    stores.archiveList.keys.collectAsState().value
    val ignored by stores.blockList.masks.collectAsState()
    var previousIgnored by remember(stores) { mutableStateOf(ignored) }
    LaunchedEffect(ignored) {
        if (ignored != previousIgnored) {
            previousIgnored = ignored
            for (cl in clients) {
                for (b in cl.buffers) if (b.kind != IrcBufferKind.SERVER) cl.recomputeUnread(b)
                manager.onBufferUpdated(cl, cl.serverBuffer)
            }
        }
    }
    val pendingCounts by pendingBadges.collectAsState()
    val folded = HubBadges.withPending(
        clients.flatMap { cl ->
            cl.buffers.mapNotNull { b ->
                if (controller.hidden(cl, b)) return@mapNotNull null
                val muted = controller.effective(BufferPrefsStore.Key.MUTE, cl, b)
                KeyedHubBuffer(
                    BufferKey.of(cl, b),
                    HubBuffer(
                        isServer = b.kind == IrcBufferKind.SERVER,
                        isQuery = b.kind == IrcBufferKind.QUERY,
                        unread = b.unreadCount,
                        highlights = b.highlightCount,
                        // Web `showsUnreadCount`: the pref is on and the buffer is not muted.
                        showsUnread = controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, cl, b) && !muted,
                        archived = stores.archiveList.isArchived(cl.settings.networkId, b.name),
                    ),
                    muted,
                )
            }
        },
        pendingCounts,
    )
    val flags = folded.map { it.buffer }
    val voiceState by voice.state.collectAsState()
    val voiceLive = voicePillVisible(voiceState.session?.ownedByThisClient == true, voiceState.pending) || voiceState.recovery != null
    var lastChatTab by remember { mutableStateOf(HubTab.HOME) }
    var previousRoom by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab, top, voiceState.session?.id, voiceState.pending, voiceState.recovery) {
        if (tab != HubTab.VOICE && (top is HubRoute.Thread || top is HubRoute.Person)) lastChatTab = tab
        val current = voiceState.session?.takeIf { it.ownedByThisClient }?.roomId
        if (current == null && previousRoom != null && voiceState.recovery == null && !voiceState.pending &&
            tab == HubTab.VOICE && top is HubRoute.Room && top.roomId == previousRoom) {
            router.dropRoom(top.roomId); router.select(lastChatTab)
        }
        if (!voiceState.pending && voiceState.recovery == null) previousRoom = current
    }
    // The mini player and the dock open the room of the session.
    val openVoiceRoom = {
        router.select(HubTab.VOICE)
        voiceState.session?.roomId?.let { router.push(HubRoute.Room(it)) } ?: Unit
    }
    val recentCalls by calls.recent.collectAsState()
    val unseenMissed = recentCalls.count {
        it.direction == com.kevinpostal.fiberirc.data.calls.CallDirection.INCOMING &&
            it.endReason == "missed" && !it.seen
    }
    // Home sums each server's badge, as iOS does: a mention outranks unreads within its own server only.
    val homeBadge = HubBadges.format(folded.groupBy { it.key.network }.values.sumOf { net -> HubBadges.networkBadge(net.map { it.buffer }) })
    val peopleBadge = HubBadges.format(HubBadges.peopleBadge(flags, unseenMissed))
    val dismissed = controller.hub.dismissed
    val dismissedByBuffer = remember(dismissed) { dismissed.groupBy { it.substringBeforeLast(':') } }
    val dismissedUnread = if (dismissed.isEmpty()) 0 else folded.sumOf { item ->
        val flag = item.buffer
        if (item.muted || flag.archived || flag.isQuery || flag.isServer || flag.highlights == 0) return@sumOf 0
        val entries = dismissedByBuffer[item.key.string.lowercase()] ?: return@sumOf 0
        val marker = manager.client(item.key.network)?.buffer(item.key.buffer)?.readMarker?.toEpochMilli() ?: Long.MIN_VALUE
        entries.count { (it.substringAfterLast(':').toLongOrNull() ?: Long.MIN_VALUE) > marker }.coerceAtMost(flag.highlights)
    }
    val activityBadge = HubBadges.format(HubBadges.activityBadge(folded) - dismissedUnread)

    val density = LocalDensity.current
    // The keyboard covers the floating bars, as on iOS; the content then rests on the keyboard instead.
    val keyboard = WindowInsets.ime.getBottom(density) > 0
    val backdrop = rememberGlassBackdrop()
    var dockHeight by remember { mutableStateOf(0.dp) }
    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // A joined room in a low window (a phone on its side) lays its controls beside the stage and needs the whole
    // height: the floating bars go then too, and Back on the room brings them back.
    val lowRoom = top is HubRoute.Room && tab == HubTab.VOICE && voiceWindowIsLow() &&
        voiceState.session?.let { it.ownedByThisClient && it.roomId == top.roomId } == true
    val barsHidden = keyboard || lowRoom
    val barsHeight = when {
        keyboard -> 0.dp
        lowRoom -> systemBar
        else -> TabBarHeight + Grid.gutter * (if (voiceLive) 1 else 2) + systemBar + dockHeight
    }

    Box(
        modifier
            .fillMaxSize()
            .background(c.background)
            .trackPress(LocalLastPress.current)
            // Let editable controls consume a typed question mark before treating it as Help.
            .onKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.key == Key.Slash && e.isShiftPressed &&
                    !e.isCtrlPressed && !e.isMetaPressed && !e.isAltPressed &&
                    pushed == null && !switcherOpen && !shortcutsOpen && controller.prompt == null) {
                    shortcutsOpen = true
                    true
                } else false
            }
            .onPreviewKeyEvent { e ->
                if (tab == HubTab.AGENTBOT) return@onPreviewKeyEvent false
                if (e.type != KeyEventType.KeyDown || switcherOpen || controller.prompt != null) return@onPreviewKeyEvent false
                if (pushed != null || shortcutsOpen) return@onPreviewKeyEvent false
                val command = e.isCtrlPressed || e.isMetaPressed
                if (e.key == Key.Slash && command && !e.isAltPressed) {
                    shortcutsOpen = true
                    return@onPreviewKeyEvent true
                }
                if (command && !e.isShiftPressed && !e.isAltPressed && e.key == Key.Backslash && messenger == null) {
                    if (top is HubRoute.Thread) {
                        membersFor = null
                        controller.closeThread()
                        router.select(HubTab.HOME)
                        router.popToRoot()
                    } else if (currentKey != null) router.openThread(currentKey)
                    return@onPreviewKeyEvent true
                }
                if (command && e.isShiftPressed && e.key == Key.M && top is HubRoute.Thread) {
                    membersFor = if (membersFor == null) controller.current?.takeIf { it.buffer.kind == IrcBufferKind.CHANNEL }
                        ?.let { it.client to it.buffer } else null
                    return@onPreviewKeyEvent true
                }
                if (membersFor != null && !e.isShiftPressed && (e.key == Key.Slash || command && e.key == Key.K)) return@onPreviewKeyEvent false
                shortcut(controller, e.key, command, e.isShiftPressed, e.isAltPressed) { switcherOpen = true }
            },
    ) {
        val hub = remember(controller) { HubPeople(controller, people, calls, router, stores, toasts) }
        CompositionLocalProvider(LocalBottomBarInset provides barsHeight, LocalScreenBackdrop provides backdrop, LocalHubPeople provides hub) {
            Box(
                Modifier
                    .fillMaxSize()
                    .glassBackdrop(backdrop)
                    .twoFingerSwipe(with(density) { 60.dp.toPx() }) { back -> controller.twoFingerSwipe(back) },
            ) {
                when {
                    messenger != null -> MessengerPane(hub, messenger) { linked ->
                        BufferScreen(controller, stores, deviceSettings, moderation, slots, navigationBar = false,
                            linked = linked, active = pushed == null && !switcherOpen && controller.prompt == null && controller.profile == null)
                    }
                    top is HubRoute.Thread -> BufferScreen(
                        active = pushed == null && membersFor == null && !switcherOpen && !shortcutsOpen && controller.prompt == null,
                        controller = controller,
                        stores = stores,
                        deviceSettings = deviceSettings,
                        moderation = moderation,
                        slots = slots,
                        onNavigateUp = { router.pop() },
                        onQuickSwitch = { switcherOpen = true },
                        onShowMembers = { controller.current?.let { membersFor = it.client to it.buffer } },
                    )
                    top is HubRoute.Room && tab == HubTab.VOICE -> VoiceRoomScreen(
                        owner = voice,
                        baseUrl = apiBaseUrl,
                        roomId = top.roomId,
                        fiberClient = fiberVoiceClient(manager),
                        calls = calls,
                        onOpenThread = { client, buffer -> openThread(client, buffer) },
                        onBack = { router.pop() },
                    )
                    else -> when (tab) {
                        HubTab.HOME -> HubHomeTab(controller, stores, router, currentKey, ::openThread, pendingCounts)
                        HubTab.PEOPLE -> {
                            val personTop = top as? HubRoute.Person
                            val personBadges = folded.filter { it.buffer.isQuery }.associate {
                                com.kevinpostal.fiberirc.data.people.contactKey(it.key.network, it.key.buffer) to
                                    HubBadges.bufferBadge(it.buffer.unread, it.buffer.highlights, it.buffer.showsUnread)
                            }
                            if (personTop != null) {
                                PersonScreen(
                                    rowKey = personTop.rowKey,
                                    people = people,
                                    calls = calls,
                                    clients = clients,
                                    revision = peopleRevision,
                                    controller = controller,
                                    stores = stores,
                                    deviceSettings = deviceSettings,
                                    moderation = moderation,
                                    slots = slots,
                                    toasts = toasts,
                                    blockList = stores.blockList,
                                    onOpenChannel = { cl, b -> openThread(cl, b) },
                                    onBack = { router.pop() },
                                )
                            } else {
                                PeopleScreen(
                                    people = people,
                                    calls = calls,
                                    clients = clients,
                                    revision = peopleRevision,
                                    queryBadges = personBadges,
                                    toasts = toasts,
                                    blockList = stores.blockList,
                                    deviceSettings = deviceSettings,
                                    onOpenPerson = { key -> router.push(HubRoute.Person(key)) },
                                )
                            }
                        }
                        HubTab.ACTIVITY -> ActivityScreen(controller, stores, people, router)
                        HubTab.AGENTBOT -> { if (agentEnabled && agent != null) AgentWorkspace(agent) }
                        HubTab.VOICE -> VoiceRoomsScreen(
                            owner = voice,
                            onOpenRoom = { roomId -> router.push(HubRoute.Room(roomId)) },
                        )
                    }
                }
                if (controller.friendsOpen) FriendsSheet(hub)
                controller.card?.let { (cl, room, nick) -> androidx.compose.runtime.key(cl, room, nick) { PersonCard(hub, cl, room, nick) } }
                controller.profile?.let { key ->
                    com.kevinpostal.fiberirc.ui.components.PageSheet(onDismiss = { controller.profile = null }) {
                        PersonScreen(key.string, people, calls, clients, peopleRevision, controller, stores, deviceSettings,
                            moderation, slots, toasts, stores.blockList, { cl, b -> controller.profile = null; openThread(cl, b) },
                            { controller.profile = null }, about = true)
                    }
                }
                NoticeCard(controller)
                membersFor?.takeIf { top is HubRoute.Thread }?.let { (client, buffer) ->
                    controller.membersRevision
                    MembersScreen(
                        client = client,
                        buffer = buffer,
                        showMemberPrefixes = showMemberPrefixes,
                        showAway = controller.effective(BufferPrefsStore.Key.SHOW_AWAY, client, buffer),
                        moderation = moderation,
                        onBack = { membersFor = null },
                        onWhois = { cl, nick -> controller.navigation.whois(cl, nick) },
                        onSendMessage = { cl, nick ->
                            membersFor = null
                            controller.open(BufferLink.Buffer(IrcSessionManager.networkKey(cl), nick))
                        },
                        onMention = { nick ->
                            membersFor = null
                            controller.requestComposer(ComposerRequest.Mention(nick))
                        },
                        onEncryption = if (controller.manager.e2ee == null) null else ({ cl, nick ->
                            if (cl.encryption is IrcEncryptionConfig.Encrypted && cl.settings.networkId.isNotEmpty()) {
                                // The conversation's encryption without opening one: a detached buffer names the peer.
                                controller.navigation.conversationEncryption(cl, cl.buffer(nick) ?: IrcBuffer(nick, IrcBufferKind.QUERY))
                            }
                        }),
                    )
                }
                pushed?.invoke()
                HubDestinations(hub, voice, deviceSettings) { onPopToRoot(router.tab) }
            }
        }

        // The mini player: joined, not on the room screen, ≥1 live remote video track, not dismissed. Remote video
        // subscribes while joined, so one of the room screen and the mini player always shows it.
        if (voiceLive) {
            DisposableEffect(voice) {
                voice.setVideoVisible(true)
                onDispose { voice.setVideoVisible(false) }
            }
            if (top !is HubRoute.Room && voiceState.session?.ownedByThisClient == true) {
                VoiceMiniPlayer(voice, apiBaseUrl, openVoiceRoom,
                    fiberClient = fiberVoiceClient(manager),
                    modifier = Modifier.statusBarsPadding().padding(bottom = barsHeight))
            }
        }

        // The floating bars: toasts, the voice dock of the owned session on every tab, then the tab bar.
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop.takeIf { device.liquidGlassControls }) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                SnackbarHost(toasts.host, Modifier.padding(bottom = Grid.gutter)) { ToastPill(it) }
                if (!barsHidden) {
                    Box(Modifier.onSizeChanged { dockHeight = with(density) { it.height.toDp() } }) {
                        if (voiceLive) VoiceLivePill(owner = voice, onOpen = openVoiceRoom, calls = calls)
                    }
                    val layout = controller.hub.layout
                    val tabs = remember(layout, agentEnabled) {
                        (railGroups.flatMap(layout::ordered).mapNotNull {
                            when (it) {
                                "home" -> HubTab.HOME
                                "dms" -> HubTab.PEOPLE
                                "activity" -> HubTab.ACTIVITY
                                "agentbot" -> HubTab.AGENTBOT.takeIf { agentEnabled }
                                "voice" -> HubTab.VOICE
                                else -> null
                            }
                        } + visibleHubTabs(agentEnabled)).distinct()
                    }
                    FloatingTabBar(
                        items = tabs.map { t ->
                            TabItem(
                                title = com.kevinpostal.fiberirc.ui.settings.appLabel(t.title),
                                badgeDescription = if (t == HubTab.AGENTBOT) agent?.hub?.attention?.takeIf { it > 0 }?.let {
                                    if (it == 1L) "1 session needs you" else "$it sessions need you"
                                } else null,
                                icon = when (t) {
                                    HubTab.HOME -> Icons.Outlined.Home
                                    HubTab.PEOPLE -> Icons.Outlined.People
                                    HubTab.ACTIVITY -> Icons.Outlined.Notifications
                                    HubTab.AGENTBOT -> Icons.Outlined.SmartToy
                                    HubTab.VOICE -> Icons.Outlined.Phone
                                },
                                selectedIcon = when (t) {
                                    HubTab.HOME -> Icons.Filled.Home
                                    HubTab.PEOPLE -> Icons.Filled.People
                                    HubTab.ACTIVITY -> Icons.Filled.Notifications
                                    HubTab.AGENTBOT -> Icons.Filled.SmartToy
                                    HubTab.VOICE -> Icons.Filled.Phone
                                },
                                badge = when (t) {
                                    HubTab.HOME -> homeBadge
                                    HubTab.PEOPLE -> peopleBadge
                                    HubTab.ACTIVITY -> activityBadge
                                    HubTab.AGENTBOT -> agent?.hub?.attention?.takeIf { it > 0 }?.toString()
                                    HubTab.VOICE -> "".takeIf { voiceLive }
                                },
                                testTag = t.testTag,
                            )
                        },
                        selectedIndex = tabs.indexOf(tab).coerceAtLeast(0),
                        onSelect = { i ->
                            val t = tabs[i]
                            controller.messenger = null
                            if (t == tab) {
                                if (t == HubTab.HOME) router.selectNetwork("")
                                membersFor = null
                                onPopToRoot(t)
                                router.popToRoot(t)
                                if (t == HubTab.AGENTBOT) agent?.selected = null
                            } else {
                                router.select(t)
                            }
                        },
                        modifier = Modifier.padding(top = if (voiceLive) 0.dp else Grid.gutter, bottom = Grid.gutter).navigationBarsPadding(),
                    )
                }
            }
        }

        // Foreground ringing: the in-app incoming card over the current tab (the notification covers
        // the background; the full-screen activity covers the lock screen).
        val incomingCall by calls.incoming.collectAsState()
        val ringing = incomingCall
        if (ringing != null) {
            val roomName = voiceState.session?.roomId?.let { rid ->
                voiceState.snapshot?.rooms?.firstOrNull { it.id == rid }?.name
            }
            // Centered: the system heads-up for the same call sits at the top of the screen.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                com.kevinpostal.fiberirc.ui.calls.IncomingCallCard(
                    call = ringing,
                    currentRoomName = roomName,
                    onAccept = {
                        callScope.launch { runCatching { calls.answer(ringing.id) } }
                    },
                    onDecline = {
                        callScope.launch { runCatching { calls.decline(ringing.id) } }
                    },
                    onQuickReply = { text ->
                        callScope.launch {
                            com.kevinpostal.fiberirc.data.calls.CallQuickReplies.declineAndReply(
                                calls,
                                send = { net, target, body ->
                                    val client = clients.firstOrNull { it.settings.networkId == net }
                                    val buffer = client?.let {
                                        it.buffer(target) ?: it.queryBuffer(target)
                                    }
                                    if (client != null && buffer != null) client.sendInput(body, buffer)
                                },
                                callId = ringing.id,
                                networkId = ringing.networkId,
                                nick = ringing.nick,
                                text = text,
                            )
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }

    LaunchedEffect(calls) {
        calls.toasts.collect { text -> toasts.show(text) }
    }

    if (switcherOpen) {
        QuickSwitcher(
            entries = controller.quickSwitchEntries(people.friends.collectAsState().value),
            onPopup = { cl, b -> controller.openMessenger(cl, b) },
            onPick = { cl, b ->
                openThread(cl, b)
                switcherOpen = false
            },
            onDismiss = { switcherOpen = false },
        )
    }
    BackupNudge(controller)
    controller.versions?.let { (client, channel) -> Versions(controller, client, channel) }
    LaunchedEffect(controller.showRoster) {
        if (controller.showRoster) {
            controller.showRoster = false
            membersFor = controller.current?.let { it.client to it.buffer }
        }
    }
    LayoutControls(controller)
    ShellPrompts(controller)
    ModerationDialogs(moderation)
}

/**
 * Ctrl or Meta + K jumps to a channel. Alt+↑/↓ previous/next channel,
 * Ctrl+Shift+↑/↓ or Alt+Shift+↑/↓ previous/next unread, Ctrl+R mark channel read,
 * Ctrl+Shift+R mark all read, Ctrl+, Settings.
 */
private fun shortcut(
    controller: ShellController,
    key: Key,
    ctrl: Boolean,
    shift: Boolean,
    alt: Boolean,
    openSwitcher: () -> Unit,
): Boolean {
    val up = key == Key.DirectionUp
    val down = key == Key.DirectionDown
    when {
        ctrl && !alt && key == Key.K -> openSwitcher()
        alt && !ctrl && up -> controller.step(-1, unreadOnly = shift)
        alt && !ctrl && down -> controller.step(1, unreadOnly = shift)
        ctrl && shift && !alt && up -> controller.step(-1, unreadOnly = true)
        ctrl && shift && !alt && down -> controller.step(1, unreadOnly = true)
        ctrl && !shift && !alt && key == Key.R -> controller.markChannelRead()
        ctrl && shift && !alt && key == Key.R -> controller.markAllChannelsRead()
        ctrl && !shift && !alt && key == Key.Comma -> controller.openSettings()
        else -> return false
    }
    return true
}

/**
 * Two-finger horizontal swipes (IRCCloud): past [thresholdPx], [onSwipe] with `back = true` for a swipe right.
 * While two or more fingers are down their events are consumed, so the chat's scrolling stays single-finger
 * (iOS `maximumNumberOfTouches = 1`).
 */
private fun Modifier.twoFingerSwipe(thresholdPx: Float = 60f, onSwipe: (back: Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var start: Offset? = null
        var fired = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size < 2) {
                if (start != null) break   // a finger lifted: the two-finger gesture is over
                continue
            }
            var sum = Offset.Zero
            for (p in pressed) sum += p.position
            val centroid = sum / pressed.size.toFloat()
            val origin = start ?: centroid.also { start = it }
            event.changes.forEach { it.consume() }
            val d = centroid - origin
            if (!fired && abs(d.x) > thresholdPx && abs(d.x) > abs(d.y)) {
                fired = true
                onSwipe(d.x > 0)
            }
        }
    }
}
