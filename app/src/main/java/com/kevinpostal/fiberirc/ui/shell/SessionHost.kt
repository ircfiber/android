package com.kevinpostal.fiberirc.ui.shell

import android.content.Context
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.api.NetworkInfo
import com.kevinpostal.fiberirc.data.irc.artLineBudget
import com.kevinpostal.fiberirc.data.irc.InlineMedia
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.irc.MediaItem
import com.kevinpostal.fiberirc.data.irc.MediaLinks
import com.kevinpostal.fiberirc.data.media.MediaNetwork
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.ui.actions.Uploads
import com.kevinpostal.fiberirc.ui.chat.BufferSearchScreen
import com.kevinpostal.fiberirc.ui.chat.ChatLink
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.encryption.ConversationEncryptionScreen
import com.kevinpostal.fiberirc.ui.encryption.EncryptionSessionHost
import com.kevinpostal.fiberirc.ui.management.ChannelInfoScreen
import com.kevinpostal.fiberirc.ui.management.ChannelListScreen
import com.kevinpostal.fiberirc.ui.management.ChannelModeListScreen
import com.kevinpostal.fiberirc.ui.management.ConversationCleanupScreen
import com.kevinpostal.fiberirc.ui.management.DisplayOptionsScreen
import com.kevinpostal.fiberirc.ui.management.NetworkEditorScreen
import com.kevinpostal.fiberirc.ui.management.ReorderScreen
import com.kevinpostal.fiberirc.ui.management.WhoisScreen
import com.kevinpostal.fiberirc.ui.media.ImageViewerScreen
import com.kevinpostal.fiberirc.ui.media.InlineMediaCard
import com.kevinpostal.fiberirc.ui.media.MediaTap
import com.kevinpostal.fiberirc.ui.media.mediaTap
import com.kevinpostal.fiberirc.ui.settings.BlockedUsersScreen
import com.kevinpostal.fiberirc.ui.settings.SettingsFlow
import com.kevinpostal.fiberirc.ui.settings.SettingsRoute
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomScreen
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomsScreen
import com.kevinpostal.fiberirc.ui.voice.fiberVoiceClient

/** A screen over the shell: pushed on the current tab under the tab bar, or presented as a [PageSheet] when [isSheet]. */
private sealed interface SessionRoute {
    /** iOS presents these modally; the others it pushes. */
    val isSheet: Boolean
        get() = when (this) {
            is Network, is BrowseChannels, is Whois, is DisplayOptions, ConversationCleanup, is ChannelInfo, is Reorder,
            is ConversationEncryption -> true
            is Settings, is BanList, is Search, BlockedUsers, is Audio -> false
        }

    data class Settings(val start: SettingsRoute = SettingsRoute.ROOT) : SessionRoute
    data class Network(val info: NetworkInfo?, val prefill: NetworkPrefill?) : SessionRoute
    data class BrowseChannels(val client: IrcClient) : SessionRoute
    data class Whois(val client: IrcClient, val nick: String) : SessionRoute
    data class DisplayOptions(val client: IrcClient, val buffer: IrcBuffer) : SessionRoute
    data object ConversationCleanup : SessionRoute
    data class ChannelInfo(val client: IrcClient, val buffer: IrcBuffer) : SessionRoute
    class Reorder(val title: String, val items: List<Pair<String, String>>, val save: suspend (List<String>) -> Unit) :
        SessionRoute
    data class BanList(val client: IrcClient, val buffer: IrcBuffer) : SessionRoute
    data class Search(val client: IrcClient, val buffer: IrcBuffer, val initial: String = "") : SessionRoute
    data object BlockedUsers : SessionRoute
    data class ConversationEncryption(val client: IrcClient, val buffer: IrcBuffer) : SessionRoute
    data class Audio(val roomId: String? = null) : SessionRoute
}

/** A [SessionRoute] and the tab it was opened on: a pushed screen belongs to that tab's stack. */
private class OpenRoute(val route: SessionRoute, val tab: HubTab)

/**
 * The signed-in session (ports `SessionViewController`'s ownership of the chat and the screens it presents): the
 * [HubScaffold] over [manager], with the chat's composer and inline media supplied through [ChatSlots], every
 * [ShellNavigation] screen pushed on its tab or presented as a sheet (Back closes either), and this install's push
 * registration refreshed on each resume.
 * Leaving (sign-out, rejected credentials) is [sessionActions]' and the activity's job: they stop [manager].
 */
@Composable
fun SessionHost(deps: Deps, manager: IrcSessionManager, sessionActions: SessionActions) {
    val context = LocalContext.current
    val router = remember(manager) { HubRouter(context.getSharedPreferences(ShellController.PREFS_FILE, Context.MODE_PRIVATE)) }
    val routes = remember(manager) { mutableStateListOf<OpenRoute>() }
    MessengerSounds(manager, deps)
    fun open(route: SessionRoute) {
        routes += OpenRoute(route, router.tab)
    }
    val pendingSettings by AppRouter.pendingSettings.collectAsState()
    LaunchedEffect(pendingSettings) {
        val requested = pendingSettings ?: return@LaunchedEffect
        if (AppRouter.pendingSettings.compareAndSet(requested, null)) {
            val start = if (requested == SettingsRoute.ENCRYPTION && sessionActions.e2ee == null) SettingsRoute.ROOT else requested
            open(SessionRoute.Settings(start))
        }
    }
    var viewer by remember(manager) { mutableStateOf<MediaTap.Viewer?>(null) }

    val navigation = remember(manager) {
        ShellNavigation(
            openSettings = { open(SessionRoute.Settings()) },
            appearance = { open(SessionRoute.Settings(SettingsRoute.DISPLAY)) },
            findSender = { client, buffer, nick -> open(SessionRoute.Search(client, buffer, "from:$nick")) },
            messengerSettings = { open(SessionRoute.Settings(SettingsRoute.MESSENGER)) },
            openHighlightWords = { open(SessionRoute.Settings(SettingsRoute.HIGHLIGHTS)) },
            addNetwork = { prefill -> open(SessionRoute.Network(null, prefill)) },
            editNetwork = { info -> open(SessionRoute.Network(info, null)) },
            browseChannels = { client -> open(SessionRoute.BrowseChannels(client)) },
            whois = { client, nick -> open(SessionRoute.Whois(client, nick)) },
            displayOptions = { client, buffer -> open(SessionRoute.DisplayOptions(client, buffer)) },
            conversationCleanup = { open(SessionRoute.ConversationCleanup) },
            channelInfo = { client, buffer -> open(SessionRoute.ChannelInfo(client, buffer)) },
            reorder = { title, items, save -> open(SessionRoute.Reorder(title, items, save)) },
            conversationEncryption = { client, buffer -> open(SessionRoute.ConversationEncryption(client, buffer)) },
            encryptionSettings = {
                if ((routes.lastOrNull()?.route as? SessionRoute.Settings)?.start != SettingsRoute.ENCRYPTION) {
                    open(SessionRoute.Settings(SettingsRoute.ENCRYPTION))
                }
            },
            voice = deps.voice,
            openAudio = { id -> open(SessionRoute.Audio(id)) },
        )
    }
    val controller = rememberShellController(
        manager, deps.api, deps.accountStores, deps.deviceSettings, deps.shareTargets, navigation,
    )

    val voiceState by deps.voice.state.collectAsState()
    LaunchedEffect(voiceState.openAudio) {
        if (voiceState.openAudio) { open(SessionRoute.Audio()); deps.voice.audioOpened() }
    }
    VoicePermissionHost(deps.voice)
    val voiceLink = remember(manager, router) {
        com.kevinpostal.fiberirc.ui.voice.VoiceChannel(manager) { id ->
            router.select(HubTab.VOICE); router.push(HubRoute.Room(id))
        }
    }
    com.kevinpostal.fiberirc.ui.voice.VoiceChannelLink(voiceLink, deps.voice, deps.apiBaseUrl)
    CompositionLocalProvider(com.kevinpostal.fiberirc.ui.voice.LocalChannel provides voiceLink,
        com.kevinpostal.fiberirc.ui.voice.LocalVoiceMessenger provides { client: IrcClient, buffer: IrcBuffer ->
            controller.openMessenger(client, buffer)
            if (controller.messenger == BufferKey.of(client, buffer)) {
                routes.removeAll { it.tab == router.tab && it.route is SessionRoute.Audio }
            }
        },
        com.kevinpostal.fiberirc.ui.voice.LocalVoiceDeps provides deps, LocalVoiceOverlay provides {
        VoiceDock(
            deps.voice,
            calls = deps.callCenter,
            open = { open(SessionRoute.Audio(deps.voice.state.value.session?.roomId)) },
            onCameraToggle = { deps.voice.perform { deps.voice.setCameraEnabled(deps.voice.state.value.session?.camera != true) } },
        )
    }) {
    // Pushes for the buffer on screen stay quiet; each resume (the first included) registers this install's token.
    val activity = context as? ComponentActivity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        deps.push.shownBuffer = { controller.visibleChat }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) deps.push.sessionStarted(activity)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            deps.push.shownBuffer = { null }
        }
    }
    // Showing a buffer reads it: its background-push counts stop badging (the live buffers take over).
    val shownKey = controller.visibleChat
    LaunchedEffect(shownKey) {
        shownKey?.let { deps.push.noteShown(it) }
    }

    val metered by remember(context) { MediaNetwork.get(context).isMetered }.collectAsState()
    val device by deps.deviceSettings.settings.collectAsState()
    LaunchedEffect(manager, device.markAwayWhenInactive, device.awayAfterMinutes) {
        manager.e2ee?.idlePolicy(device.markAwayWhenInactive, device.awayAfterMinutes)
    }
    val mediaLinks = remember(manager) { LruCache<String, List<MediaItem>>(MEDIA_CACHE_SIZE) }
    // The site the session's API talks to: inline previews' image proxy, snippet text and "is this a site upload".
    val siteBase = deps.apiBaseUrl
    val scope = rememberCoroutineScope()
    val uploads = remember(manager) { Uploads(deps.media, scope) }
    DisposableEffect(deps, uploads) {
        deps.uploadRunning = uploads::anyRunning
        onDispose { deps.uploadRunning = { false } }
    }
    val player = remember(manager) { com.kevinpostal.fiberirc.ui.media.ChatPlayer() }
    val mediaRoute by AppRouter.pendingMedia.collectAsState()

    val slots = ChatSlots(
        composer = { shown, thread ->
            BufferComposer(
                shown = shown,
                thread = thread,
                controller = controller,
                deps = deps,
                uploads = uploads,
                actions = BufferComposerActions(
                    banList = { c, b -> open(SessionRoute.BanList(c, b)) },
                    search = { c, b -> open(SessionRoute.Search(c, b)) },
                    ignoreList = { open(SessionRoute.BlockedUsers) },
                    signOut = sessionActions::signOut,
                ),
            )
        },
        media = { client, buffer, line ->
            val links = mediaLinks.get(line.text) ?: MediaLinks.items(line.text, siteBase).also { mediaLinks.put(line.text, it) }
            val policy = InlineMedia.Policy.of(
                images = device.embedExternalMedia && controller.effective(BufferPrefsStore.Key.INLINE_IMAGES, client, buffer),
                files = device.embedUploads && controller.effective(BufferPrefsStore.Key.INLINE_FILES, client, buffer),
                pastes = device.embedExternalMedia && device.embedPastes &&
                    controller.effective(BufferPrefsStore.Key.INLINE_PASTES, client, buffer),
                social = device.inlineTweets && controller.effective(BufferPrefsStore.Key.INLINE_SOCIAL, client, buffer),
                embedOnCellular = device.embedOnCellular,
                pathExpensive = metered,
                videos = device.embedVideos && deps.bufferPrefs.value(BufferPrefsStore.Key.INLINE_IMAGES, client.settings.networkId, buffer.name) != false,
            )
            val visible = InlineMedia.visible(links, siteBase, buffer.hiddenMedia, policy)
            if (device.embedExternalMedia) visible else visible.filterNot { it is MediaItem.Image }
        },
        mediaContent = { shown, row, textWidth ->
            val closed = LocalPreviewClosed.current
            InlineMediaCard(
                item = row.item,
                rowKey = row.parent.id + row.item.url,
                channel = shown.buffer.name,
                postedAt = row.parent.time.toEpochMilli(),
                autoplay = device.autoplayMedia,
                inlineText = device.embedExternalMedia && device.embedPastes,
                onClose = { shown.buffer.hiddenMedia.add(row.item.url); closed() },
                onGo = {
                    routes.clear()
                    controller.show(shown.buffer, shown.client)
                    controller.reveal(row.parent)
                },
                hideExternal = device.blurExternal,
                textWidth = textWidth * when (device.previewSize) { "small" -> 0.55f; "medium" -> 0.82f; else -> 1f },
                media = deps.media,
                onOpen = { item ->
                    when (val tap = mediaTap(item, device.imagesInBrowser, siteBase)) {
                        is MediaTap.Viewer -> viewer = tap
                        is MediaTap.Link -> if (!AppRouter.openAccount(tap.url, siteBase) && !AppRouter.openMedia(tap.url, siteBase)) {
                            LinkOpener.open(context, tap.url, device.openLinksInApp, device.removeTrackers)
                        }
                    }
                },
                siteBase = siteBase,
            )
        },
    )

    @Composable
    fun Screen(entry: OpenRoute) {
        val pop: () -> Unit = { routes.remove(entry) }
        key(entry) { RouteScreen(entry.route, deps, controller, sessionActions, pop, openVoiceRoom = { open(SessionRoute.Audio(it)) }) }
    }
    // A screen opened from a sheet stays on it, so everything from the first sheet up is presented.
    val firstSheet = routes.indexOfFirst { it.route.isSheet }.let { if (it < 0) routes.size else it }
    val pushed = routes.subList(0, firstSheet).lastOrNull { it.tab == router.tab }
    CompositionLocalProvider(com.kevinpostal.fiberirc.ui.media.LocalPlayer provides player) {
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    HubScaffold(
        controller, deps.api, deps.accountStores, deps.deviceSettings, slots, deps.voice, siteBase, deps.push.pendingBadges,
        deps.people, deps.callCenter, router,
        pushed = pushed?.let { entry ->
            {
                BackHandler { routes.remove(entry) }
                Surface(Modifier.fillMaxSize()) { Screen(entry) }
            }
        },
        onPopToRoot = { tab -> routes.removeAll { it.tab == tab && !it.route.isSheet } },
    )
        com.kevinpostal.fiberirc.ui.media.PlayerOverlay(player)
    }
    }
    com.kevinpostal.fiberirc.ui.media.TransferCenter(uploads)
    val styleRoute by AppRouter.pendingStyle.collectAsState()
    if (styleRoute) {
        val target = remember { controller.current }
        val seed = remember { target?.buffer?.draft.orEmpty().takeUnless { it.trimStart().startsWith('/') }.orEmpty() }
        com.kevinpostal.fiberirc.ui.chat.style.StyleStudioSheet(deps.deviceSettings, seed,
            target?.let { it.client.artLineBudget(it.buffer.name) } ?: 400) { AppRouter.pendingStyle.value = false }
    }
    mediaRoute?.let { route ->
        key(route) { com.kevinpostal.fiberirc.ui.media.LinkedViewer(deps.media, route) { AppRouter.pendingMedia.compareAndSet(route, null) } }
    }
    for (entry in routes.subList(firstSheet, routes.size).toList()) {
        key(entry) { PageSheet(onDismiss = { routes.remove(entry) }) { Screen(entry) } }
    }
    viewer?.let { v -> ImageViewerScreen(v.url, v.source, deps.media, onClose = { viewer = null }) }
    if (routes.isEmpty() && viewer == null) GettingStarted(deps.api, deps.accountSettings.welcome,
        onNetwork = { navigation.addNetwork(null) }, onVoice = { router.select(HubTab.VOICE) },
        onEncryption = if (sessionActions.e2ee != null) ({ navigation.encryptionSettings() }) else null)
    EncryptionSessionHost(
        manager = manager,
        controller = controller,
        api = deps.api,
        prefs = deps.bufferPrefs,
        sessionActions = sessionActions,
        openEncryptionSettings = { navigation.encryptionSettings() },
    )
    }
}

@Composable
private fun RouteScreen(
    route: SessionRoute,
    deps: Deps,
    controller: ShellController,
    sessionActions: SessionActions,
    pop: () -> Unit,
    openVoiceRoom: (String) -> Unit,
) {
    val context = LocalContext.current
    when (route) {
        is SessionRoute.Audio -> {
            val roomId = route.roomId ?: deps.voice.state.value.session?.roomId
                ?: deps.voice.state.value.snapshot?.defaultRoomId
            controller.manager.clients.collectAsState().value
            controller.manager.networkInfos.collectAsState().value
            if (roomId == null) {
                VoiceRoomsScreen(deps.voice, onOpenRoom = openVoiceRoom)
            } else {
                VoiceRoomScreen(
                    deps.voice, deps.apiBaseUrl, roomId, fiberVoiceClient(controller.manager), deps.callCenter,
                    onOpenThread = { client, buffer -> controller.show(buffer, client); pop() },
                    onBack = pop,
                )
            }
        }
        is SessionRoute.Settings -> SettingsFlow(
            manager = controller.manager,
            api = deps.api,
            baseUrl = deps.apiBaseUrl,
            accountSettings = deps.accountSettings,
            deviceSettings = deps.deviceSettings,
            displaySettings = deps.displaySettings,
            notificationPrefs = deps.notificationPrefs,
            notificationPolicy = deps.notificationPolicy,
            bufferPrefs = deps.bufferPrefs,
            blockList = deps.blockList,
            sessionActions = sessionActions,
            appUpdates = deps.appUpdates,
            onClose = pop,
            start = route.start,
        )
        is SessionRoute.Network -> NetworkEditorScreen(
            api = deps.api,
            network = route.info,
            onSaved = controller::networksChanged,
            onClose = pop,
            prefill = route.prefill,
            client = route.info?.id?.let(controller.manager::client),
        )
        is SessionRoute.BrowseChannels -> ChannelListScreen(route.client, onClose = pop)
        is SessionRoute.Whois -> WhoisScreen(
            route.client, route.nick, IrcSessionManager.networkKey(route.client), onClose = pop,
        )
        is SessionRoute.DisplayOptions -> DisplayOptionsScreen(
            route.client, route.buffer, deps.accountSettings, deps.bufferPrefs, deps.deviceSettings, onClose = pop,
        )
        SessionRoute.ConversationCleanup -> ConversationCleanupScreen(controller.clients, onClose = pop)
        is SessionRoute.ChannelInfo -> ChannelInfoScreen(
            route.client,
            route.buffer,
            api = deps.api,
            onClose = pop,
            onOpenLink = { link ->
                when (link) {
                    is ChatLink.Url -> if (!AppRouter.openAccount(link.url, deps.apiBaseUrl) && !AppRouter.openHub(link.url, deps.apiBaseUrl) &&
                        !AppRouter.openStyle(link.url, deps.apiBaseUrl) && !AppRouter.openMedia(link.url, deps.apiBaseUrl)) deps.deviceSettings.settings.value.let {
                        LinkOpener.open(context, link.url, it.openLinksInApp, it.removeTrackers)
                    }
                    is ChatLink.Channel -> controller.open(BufferLink.Join(route.client.settings.networkId, link.name))
                }
            },
        )
        is SessionRoute.Reorder -> ReorderScreen(route.title, route.items, onSave = route.save, onClose = pop)
        is SessionRoute.BanList -> ChannelModeListScreen(route.client, route.buffer, 'b', onBack = pop)
        is SessionRoute.Search -> BufferSearchScreen(
            initial = route.initial,
            api = deps.api,
            client = route.client,
            buffer = route.buffer,
            blockList = deps.blockList,
            accountSettings = deps.accountSettings,
            deviceSettings = deps.deviceSettings,
            onSelect = { line ->
                pop()
                controller.reveal(line)
            },
            onLive = { name ->
                val target = route.client.buffer(name)
                if (target == null) controller.prompt = ShellPrompt.Error("Channel unavailable", "Join $name before returning to live chat.")
                else { pop(); controller.show(target, route.client) }
            },
            onClose = pop,
        )
        SessionRoute.BlockedUsers -> BlockedUsersScreen(deps.blockList, onBack = pop)
        is SessionRoute.ConversationEncryption -> ConversationEncryptionScreen(
            service = controller.manager.e2ee,
            api = deps.api,
            prefs = deps.bufferPrefs,
            manager = controller.manager,
            client = route.client,
            buffer = route.buffer,
            onBack = pop,
        )
    }
}

/** Message texts whose link scan is kept (rows are rebuilt on every new line). */
private const val MEDIA_CACHE_SIZE = 512
