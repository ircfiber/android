package com.kevinpostal.fiberirc.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.SnackbarHost
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcEncryptionConfig
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.ShareTargetsStore
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.voice.LiveKitVideoRenderer
import com.kevinpostal.fiberirc.ui.voice.VoiceMiniPlayer
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomScreen
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomsScreen
import com.kevinpostal.fiberirc.ui.voice.fiberVoiceClient
import com.kevinpostal.fiberirc.ui.actions.ModerationDialogs
import com.kevinpostal.fiberirc.ui.actions.rememberModerationController
import com.kevinpostal.fiberirc.ui.activity.ActivityScreen
import com.kevinpostal.fiberirc.ui.people.PeopleScreen
import com.kevinpostal.fiberirc.ui.people.PersonScreen
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.abs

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
 * The hub (the pitch's tab bar + server strip, replacing the sliding drawer): the four tabs in rail order,
 * each with its own back stack, over [manager]. A row's first tap previews it, its second tap opens the
 * thread ([BufferScreen] with ‹ back); a link or switcher pick opens the thread too. The bottom bar badges
 * the DMs and Activity tabs ([HubBadges]) and dots the Voice tab while in a room.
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
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val manager = controller.manager
    val router = remember(manager) { HubRouter() }
    val moderation = rememberModerationController(api, stores.blockList)
    var switcherOpen by rememberSaveable { mutableStateOf(false) }
    var membersFor by remember(manager) { mutableStateOf<Pair<IrcClient, IrcBuffer>?>(null) }
    val showMemberPrefixes by stores.accountSettings.showMemberPrefixes.collectAsState()

    // User-driven shows (row taps, switcher picks, links) open their thread; restores don't.
    DisposableEffect(controller, router) {
        controller.onShown = { client, buffer -> router.openThread(BufferKey.of(client, buffer)) }
        onDispose { controller.onShown = null }
    }

    // Links from intents, notifications and other screens.
    val pending by AppRouter.pending.collectAsState()
    LaunchedEffect(pending) {
        val link = pending ?: return@LaunchedEffect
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

    /** Opens a buffer's thread: pushes the route, then shows it (history, restore point, read marker). */
    fun openThread(client: IrcClient, buffer: IrcBuffer) {
        router.openThread(BufferKey.of(client, buffer))
        controller.show(buffer, client)
    }

    /** A list row tap: the first tap previews, tapping the preview opens its thread. */
    fun onRowTap(client: IrcClient, buffer: IrcBuffer) {
        if (router.previewTap(BufferKey.of(client, buffer))) openThread(client, buffer)
    }

    // Tab switches move the shown buffer; a dead route (a buffer that went away) pops.
    val tab = router.tab
    val top = router.top()
    LaunchedEffect(tab, top) {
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

    // Tab badges over every buffer, muted never badging (ports `hubCounts.ts`); background pushes' noted
    // per-server counts fold in until the gateway recount replaces them.
    val peopleRevision = manager.revision.collectAsState().value
    val clients by manager.clients.collectAsState()
    val toasts = remember(people, calls) { HubToasts() }
    stores.bufferPrefs.values.collectAsState().value
    stores.archiveList.keys.collectAsState().value
    val pendingCounts by pendingBadges.collectAsState()
    val folded = HubBadges.withPending(
        clients.flatMap { cl ->
            cl.buffers.map { b ->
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
    val voiceLive = voiceState.session?.ownedByThisClient == true || voiceState.pending
    val recentCalls by calls.recent.collectAsState()
    val unseenMissed = recentCalls.count {
        it.direction == com.kevinpostal.fiberirc.data.calls.CallDirection.INCOMING &&
            it.endReason == "missed" && !it.seen
    }
    val peopleBadge = HubBadges.format(HubBadges.peopleBadge(flags, unseenMissed))
    val activityBadge = HubBadges.format(HubBadges.activityBadge(folded))

    val preview = router.preview()
    val goUp: () -> Unit = { if (!router.pop()) switcherOpen = true }
    val density = LocalDensity.current

    Column(
        modifier
            .fillMaxSize()
            .background(c.background)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || switcherOpen || controller.prompt != null) return@onPreviewKeyEvent false
                shortcut(controller, e.key, e.isCtrlPressed, e.isShiftPressed, e.isAltPressed) { switcherOpen = true }
            },
    ) {
        Box(
            Modifier.weight(1f).fillMaxSize()
                // Edge-to-edge: tab roots start below the status bar; the thread screen pads its own top bar.
                .then(if (top is HubRoute.Thread) Modifier else Modifier.statusBarsPadding())
                .twoFingerSwipe(with(density) { 60.dp.toPx() }) { back -> controller.twoFingerSwipe(back) },
        ) {
            when {
                top is HubRoute.Thread -> BufferScreen(
                    controller = controller,
                    stores = stores,
                    deviceSettings = deviceSettings,
                    moderation = moderation,
                    slots = slots,
                    onQuickSwitch = { switcherOpen = true },
                    onNavigateUp = goUp,
                    onShowMembers = {
                        controller.current?.let { membersFor = it.client to it.buffer }
                    },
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
                    HubTab.HOME -> HubHomeTab(controller, stores, router, preview, currentKey, ::onRowTap, pendingCounts)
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
                                onQuickSwitch = { switcherOpen = true },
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
                                onOpenPerson = { key -> router.push(HubRoute.Person(key)) },
                            )
                        }
                    }
                    HubTab.ACTIVITY -> ActivityScreen(controller, stores, people, router)
                    HubTab.VOICE -> VoiceRoomsScreen(
                        owner = voice,
                        onOpenRoom = { roomId -> router.push(HubRoute.Room(roomId)) },
                    )
                }
            }
            membersFor?.let { (client, buffer) ->
                controller.membersRevision
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))
                            .clickable(interactionSource = null, indication = null) { membersFor = null },
                    )
                    Box(
                        Modifier.align(Alignment.CenterEnd).width(280.dp).fillMaxHeight().background(c.drawerBackground),
                    ) {
                        MembersDrawer(
                            client = client,
                            buffer = buffer,
                            showMemberPrefixes = showMemberPrefixes,
                            moderation = moderation,
                            onWhois = { cl, nick ->
                                membersFor = null
                                controller.navigation.whois(cl, nick)
                            },
                            onSendMessage = { cl, nick ->
                                membersFor = null
                                controller.open(BufferLink.Buffer(IrcSessionManager.networkKey(cl), nick))
                            },
                            onMention = { nick ->
                                membersFor = null
                                controller.requestComposer(ComposerRequest.Mention(nick))
                            },
                            modifier = Modifier.fillMaxSize(),
                            onEncryption = if (controller.manager.e2ee == null) null else ({ cl, nick ->
                                if (cl.encryption is IrcEncryptionConfig.Encrypted && cl.settings.networkId.isNotEmpty()) {
                                    membersFor = null
                                    // The conversation's encryption without opening one: a detached buffer names the peer.
                                    controller.navigation.conversationEncryption(cl, cl.buffer(nick) ?: IrcBuffer(nick, IrcBufferKind.QUERY))
                                }
                            }),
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
                        modifier = Modifier.padding(top = 12.dp).padding(horizontal = 16.dp),
                    )
                }
            }
            // Toasts sit at the bottom of the content area, above the Live pill and navigation bar.
            SnackbarHost(hostState = toasts.host, modifier = Modifier.align(Alignment.BottomCenter))
        }
        // The pitch's persistent Live pill: the same owned session on every tab, with mute/leave from any
        // tab (leaving kills the one session everywhere). The Voice tab keeps its dot too. Call rooms
        // retitle it and swap Leave for End call.
        if (voiceLive) {
            VoiceLivePill(owner = voice, onOpen = { router.select(HubTab.VOICE) }, calls = calls)
        // Remote video subscribes while joined: the Room route shows the room screen, everywhere else the
        // mini player overlay covers the tab, so one of the two always shows video while a session lives.
        // Autosubscribe stays off; screen share is view-only.
        LaunchedEffect(voiceLive) { voice.setVideoVisible(voiceLive) }
        // The mini player: joined, not on the room screen, ≥1 live remote video track, not dismissed.
        if (voiceLive && top !is HubRoute.Room && voiceState.videoTracks.any { it.live && !it.local }) {
            VoiceMiniPlayer(
                visible = true,
                tracks = voiceState.videoTracks,
                speaking = voiceState.speakers.toList(),
                video = { key ->
                    LiveKitVideoRenderer(voice, key.sessionId, key.source, mirror = false)
                },
                onOpen = {
                    val roomId = voiceState.session?.roomId
                    router.select(HubTab.VOICE)
                    if (roomId != null) router.push(HubRoute.Room(roomId))
                },
            )
        }
        }
        NavigationBar {
            for (t in HubTab.values()) {
                val badge = when (t) {
                    HubTab.HOME -> null
                    HubTab.PEOPLE -> peopleBadge
                    HubTab.ACTIVITY -> activityBadge
                    HubTab.VOICE -> null
                }
                val dot = t == HubTab.VOICE && voiceLive
                NavigationBarItem(
                    selected = tab == t,
                    onClick = { router.select(t) },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (badge != null) Badge { Text(badge) } else if (dot) Badge()
                            },
                        ) {
                            Icon(
                                when (t) {
                                    HubTab.HOME -> Icons.Filled.Home
                                    HubTab.PEOPLE -> Icons.AutoMirrored.Filled.Chat
                                    HubTab.ACTIVITY -> Icons.Filled.Notifications
                                    HubTab.VOICE -> Icons.Filled.Call
                                },
                                contentDescription = null,
                            )
                        }
                    },
                    label = { Text(t.title) },
                    modifier = Modifier.testTag(t.testTag),
                )
            }
        }
    }

    LaunchedEffect(calls) {
        calls.toasts.collect { text -> toasts.show(text) }
    }

    if (switcherOpen) {
        QuickSwitcher(
            entries = remember { controller.quickSwitchEntries() },
            onPick = { cl, b ->
                openThread(cl, b)
                switcherOpen = false
            },
            onDismiss = { switcherOpen = false },
        )
    }
    ShellPrompts(controller)
    ModerationDialogs(moderation)
}

/**
 * IRCCloud's shortcuts (`SessionViewController.keyCommands`), Ctrl standing in for ⌘: Ctrl+K jump to channel,
 * Ctrl+↑/↓ previous/next channel, Ctrl+Shift+↑/↓ or Alt(+Shift)+↑/↓ previous/next unread, Ctrl+R mark channel read,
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
        ctrl && !shift && !alt && key == Key.K -> openSwitcher()
        ctrl && !shift && !alt && up -> controller.step(-1, unreadOnly = false)
        ctrl && !shift && !alt && down -> controller.step(1, unreadOnly = false)
        ((ctrl && shift && !alt) || (alt && !ctrl)) && up -> controller.step(-1, unreadOnly = true)
        ((ctrl && shift && !alt) || (alt && !ctrl)) && down -> controller.step(1, unreadOnly = true)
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
