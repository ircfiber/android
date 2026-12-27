package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.DisplaySettingsStore
import com.kevinpostal.fiberirc.data.prefs.NotificationPolicyStore
import com.kevinpostal.fiberirc.data.prefs.NotificationPrefsStore
import com.kevinpostal.fiberirc.data.update.AppUpdates
import com.kevinpostal.fiberirc.data.update.AvailableRelease
import com.kevinpostal.fiberirc.data.update.UpdateChannel
import com.kevinpostal.fiberirc.data.update.UpdateState
import com.kevinpostal.fiberirc.ui.components.Switch
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.encryption.EncryptionSettingsScreen
import com.kevinpostal.fiberirc.ui.shell.SessionActions
import com.kevinpostal.fiberirc.ui.theme.Appearance
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.FiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.update.UpdateTexts
import java.text.Normalizer
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Every Settings screen, for [SettingsFlow]'s back stack. */
enum class SettingsRoute { ROOT, ACCOUNT, CHANGE_PASSWORD, SESSIONS, DEVICES, BOUNCER, THIS_DEVICE, DISPLAY, CHAT, NOTIFICATIONS, HIGHLIGHTS, BLOCKED, ENCRYPTION, SERVICES, IRC_ACCOUNT, MESSENGER }

/**
 * Gear → Settings as one self-contained flow: the root list and every screen it pushes, with Back popping
 * (system back included). [onClose] leaves Settings from the root. Notifications opens the v2 policy screen when the
 * server has a notification policy, else the v1 screen (older servers).
 */
@Composable
fun SettingsFlow(
    api: SiteApi,
    baseUrl: String,
    accountSettings: AccountSettingsStore,
    deviceSettings: DeviceSettingsStore,
    displaySettings: DisplaySettingsStore,
    notificationPrefs: NotificationPrefsStore,
    notificationPolicy: NotificationPolicyStore,
    blockList: BlockListStore,
    sessionActions: SessionActions,
    /** Shared app-update checker: Check for updates runs a manual check; the root notice host shows its result. */
    appUpdates: AppUpdates,
    onClose: () -> Unit,
    /** The first screen: Settings' root, or one screen pushed over it (Back still returns to the root). */
    start: SettingsRoute = SettingsRoute.ROOT,
    manager: com.kevinpostal.fiberirc.data.irc.IrcSessionManager? = null,
    bufferPrefs: com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore? = null,
) {
    var stack by rememberSaveable { mutableStateOf(if (start == SettingsRoute.ROOT) listOf(start) else listOf(SettingsRoute.ROOT, start)) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    val push: (SettingsRoute) -> Unit = { section = null; stack = stack + it }
    val pop: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) else onClose() }
    val openLinksInApp = { deviceSettings.settings.value.openLinksInApp }
    val policyView by notificationPolicy.view.collectAsStateWithLifecycle()
    when (stack.last()) {
        SettingsRoute.ROOT -> SettingsScreen(
            api, baseUrl, accountSettings, deviceSettings, displaySettings, notificationPrefs, notificationPolicy, blockList,
            sessionActions, appUpdates, onNavigate = push, onClose = pop,
            onJump = { route, label -> push(route); section = label },
        )
        SettingsRoute.ACCOUNT -> AccountScreen(api, sessionActions, onChangePassword = { push(SettingsRoute.CHANGE_PASSWORD) },
            onSessions = { push(SettingsRoute.SESSIONS) }, onBack = pop)
        SettingsRoute.CHANGE_PASSWORD -> ChangePasswordScreen(api, baseUrl, openLinksInApp(), onBack = pop)
        SettingsRoute.SESSIONS -> LoginSessionsScreen(api, onDevices = { push(SettingsRoute.DEVICES) }, onBack = pop)
        SettingsRoute.DEVICES -> DevicesScreen(api, { me ->
            accountSettings.clientProfile?.replaceFromServer(me)
            accountSettings.load(me)
            notificationPrefs.load(me)
            notificationPolicy.load(me)
        }, onBack = pop)
        SettingsRoute.BOUNCER -> BouncerScreen(api, onBack = pop, manager = manager, startSection = section)
        SettingsRoute.SERVICES, SettingsRoute.IRC_ACCOUNT -> ServicesScreen(api, manager, stack.last() == SettingsRoute.IRC_ACCOUNT, pop)
        SettingsRoute.THIS_DEVICE -> ThisDeviceScreen(api, onBack = pop)
        SettingsRoute.DISPLAY -> DisplaySettingsScreen(displaySettings, accountSettings, deviceSettings, onBack = pop, startSection = section)
        SettingsRoute.CHAT -> DisplaySettingsScreen(displaySettings, accountSettings, deviceSettings, onBack = pop, startSection = "Chat & embeds")
        SettingsRoute.NOTIFICATIONS -> if (policyView != null) {
            val highlightWords by accountSettings.highlightWords.collectAsStateWithLifecycle()
            NotificationPolicyScreen(
                notificationPolicy,
                api = api,
                highlightWordCount = highlightWords.size,
                baseUrl = baseUrl,
                openLinksInApp = openLinksInApp(),
                onOpenHighlightWords = { push(SettingsRoute.HIGHLIGHTS) },
                bufferPrefs = bufferPrefs,
                onOpenSessions = { push(SettingsRoute.SESSIONS) },
                startSection = section,
                onBack = pop,
            )
        } else {
            NotificationSettingsScreen(notificationPrefs, onBack = pop)
        }
        SettingsRoute.MESSENGER -> MessengerSettings(api, accountSettings, deviceSettings, pop)
        SettingsRoute.HIGHLIGHTS -> HighlightWordsScreen(accountSettings, notificationPolicy, onBack = pop)
        SettingsRoute.BLOCKED -> BlockedUsersScreen(blockList, onBack = pop)
        SettingsRoute.ENCRYPTION -> EncryptionSettingsScreen(sessionActions.e2ee, api, deviceSettings, onBack = pop)
    }
}

private enum class Destination(val title: String, val icon: ImageVector, val route: SettingsRoute) {
    SESSIONS("Login Sessions", Icons.Filled.Devices, SettingsRoute.SESSIONS),
    DEVICES("Manage devices", Icons.Filled.Devices, SettingsRoute.DEVICES),
    BOUNCER("Bouncer", Icons.Filled.SettingsInputAntenna, SettingsRoute.BOUNCER),
    SERVICES("Services", Icons.Filled.SettingsInputAntenna, SettingsRoute.SERVICES),
    IRC_ACCOUNT("IRC account", Icons.Filled.Lock, SettingsRoute.IRC_ACCOUNT),
    THIS_DEVICE("This Device", Icons.Filled.PhoneAndroid, SettingsRoute.THIS_DEVICE),
    ENCRYPTION("Encryption", Icons.Filled.Lock, SettingsRoute.ENCRYPTION),
    DISPLAY("Display", Icons.Filled.FormatSize, SettingsRoute.DISPLAY),
    MESSENGER("Messenger", Icons.Filled.NotificationsActive, SettingsRoute.MESSENGER),
    NOTIFICATIONS("Notifications", Icons.Filled.NotificationsActive, SettingsRoute.NOTIFICATIONS),
    HIGHLIGHTS("Highlight Words", Icons.Filled.BorderColor, SettingsRoute.HIGHLIGHTS),
    BLOCKED("Blocked Users", Icons.Filled.PanTool, SettingsRoute.BLOCKED);

    fun tint(c: FiberIrcColors): Color = when (this) {
        SESSIONS, DEVICES -> c.accent
        BOUNCER, SERVICES, IRC_ACCOUNT -> c.violet
        THIS_DEVICE -> c.submitGreen
        ENCRYPTION -> c.online
        DISPLAY -> c.fiber
        NOTIFICATIONS -> c.error
        MESSENGER -> c.fiber
        HIGHLIGHTS -> Brand.amber
        BLOCKED -> Brand.teal
    }

    val glyph: Color get() = if (this == DISPLAY) Color(0xFF06222A) else Color.White
}

private enum class FooterItem(val title: String, val icon: ImageVector?) {
    GETTING_STARTED("Getting started", Icons.AutoMirrored.Filled.HelpOutline),
    SHORTCUTS("Keyboard shortcuts and commands", Icons.AutoMirrored.Filled.HelpOutline),
    SUPPORT("Help & Feedback", Icons.AutoMirrored.Filled.HelpOutline),
    FUND("Community fund", Icons.AutoMirrored.Filled.Article),
    TERMS("Terms of Use", Icons.AutoMirrored.Filled.Article),
    PRIVACY("Privacy Policy", Icons.Filled.PrivacyTip),
    DIAGNOSTICS("Export Diagnostics", Icons.Filled.IosShare),
    CHANGELOG("Changelog", Icons.AutoMirrored.Filled.Article),
    VERSION("Version", null),
    CHECK_FOR_UPDATES(UpdateTexts.CHECK_TITLE, Icons.Filled.SystemUpdate),
    UPDATE_AUTOMATICALLY(UpdateTexts.AUTOMATIC_TITLE, null),
}

private sealed interface Profile {
    data object Loading : Profile
    data object SignedOut : Profile
    data class SignedIn(val username: String, val email: String) : Profile
}

fun Appearance.title(): String = when (this) {
    Appearance.SYSTEM -> "System"
    Appearance.LIGHT -> "Light"
    Appearance.DARK -> "Original"
    Appearance.GRUVBOX -> "Gruvbox"
    Appearance.MONOKAI -> "Monokai"
    Appearance.DRACULA -> "Dracula"
    Appearance.MIRC -> "mIRC"
}

/** Case- and diacritic-insensitive "contains" (`.caseInsensitive, .diacriticInsensitive`). */
private val displaySearch = listOf(
    "Appearance" to "Theme Original Light Gruvbox Monokai Dracula mIRC", "Language" to "Display language Automatic",
    "Text size" to "Font scale reset", "Message layout" to "Inline Separate Compact Comfortable",
    "Messages" to "Timestamps grouping avatars member prefixes format colours monospace mode indicators",
    "Chat & embeds" to "Live messages update frequency speed images videos uploads autoplay pastes typing trackers blur privacy",
    "Typing & presence" to "Idle away preview size sidebar tooltips device defaults unread section reset hub layout",
    "Device" to "Liquid glass server icons hub controls landscape sidebar left",
    "Local history" to "Scrollback 24 hours preload", "Seasonal cards" to "Holiday themes", "Photo sharing" to "Image size",
)

internal fun foldedContains(text: String, query: String): Boolean = fold(text).contains(fold(query))

private fun fold(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

/**
 * Settings root (ports `SettingsViewController`): a search field, the profile row (→ Account once signed in), a
 * colour-coded grid of destination tiles, a footer list (Contact Support, Terms of Use, Privacy Policy, Export
 * Diagnostics, Version, Check for updates) and the destructive list (Sign Out, Delete Account…). Check for updates
 * only starts the shared manual check and shows its status; `UpdateNoticeHost` presents the outcome. An APK
 * installation that updates itself also has the switch Update automatically, and the check row turns into
 * Restart to update while an update is downloaded.
 */
@Composable
fun SettingsScreen(
    api: SiteApi,
    baseUrl: String,
    accountSettings: AccountSettingsStore,
    deviceSettings: DeviceSettingsStore,
    displaySettings: DisplaySettingsStore,
    notificationPrefs: NotificationPrefsStore,
    notificationPolicy: NotificationPolicyStore,
    blockList: BlockListStore,
    sessionActions: SessionActions,
    appUpdates: AppUpdates,
    onNavigate: (SettingsRoute) -> Unit,
    onClose: () -> Unit,
    onJump: (SettingsRoute, String) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    var profile by remember { mutableStateOf<Profile>(Profile.Loading) }
    var notificationsAllowed by remember { mutableStateOf<Boolean?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    val appearance by displaySettings.appearance.collectAsStateWithLifecycle()
    val highlightWords by accountSettings.highlightWords.collectAsStateWithLifecycle()
    val masks by blockList.masks.collectAsStateWithLifecycle()
    val updateChecking by appUpdates.checking.collectAsStateWithLifecycle()
    val updateState by appUpdates.state.collectAsStateWithLifecycle()
    val updateAutomatically by appUpdates.automatic.collectAsStateWithLifecycle()
    val updatesItself = remember(appUpdates) { appUpdates.updatesItself }

    // Re-read on appear and on return from system settings, where the user may have turned notifications on.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    LaunchedEffect(Unit) {
        profile = api.me().fold(
            onSuccess = { me ->
                accountSettings.load(me)
                notificationPrefs.load(me)
                notificationPolicy.load(me)
                Profile.SignedIn(me.username, me.email)
            },
            onFailure = { Profile.SignedOut },
        )
    }

    val e2eeState = sessionActions.e2ee?.state?.collectAsStateWithLifecycle()?.value

    fun value(d: Destination): String? = when (d) {
        Destination.DISPLAY -> appearance.title()
        Destination.NOTIFICATIONS -> notificationsAllowed?.let { if (it) "Allowed" else "Off" }
        Destination.HIGHLIGHTS -> highlightWords.size.toString()
        Destination.BLOCKED -> masks.size.toString()
        Destination.ENCRYPTION -> when (e2eeState) {
            is E2eeServiceState.Running -> if (e2eeState.status.locked) "Locked" else if (e2eeState.status.ready) "On" else "Setup"
            is E2eeServiceState.Unavailable, is E2eeServiceState.RecoveryRequired -> "Problem"
            else -> null
        }
        else -> null
    }

    fun openSite(path: String) = LinkOpener.open(context, "${baseUrl.trimEnd('/')}/$path", deviceSettings.settings.value.openLinksInApp)

    val hub = com.kevinpostal.fiberirc.ui.shell.LocalHubPeople.current
    fun select(item: FooterItem) {
        when (item) {
            FooterItem.SUPPORT -> if (hub != null) hub.shell.hubPage = "support" else openSite("support")
            FooterItem.FUND -> if (hub != null) hub.shell.hubPage = "fund"
            FooterItem.GETTING_STARTED -> { accountSettings.welcome.open(); onClose() }
            FooterItem.SHORTCUTS -> { com.kevinpostal.fiberirc.ui.shell.AppRouter.pendingHub.value = "shortcuts"; onClose() }
            FooterItem.TERMS -> openSite("terms")
            FooterItem.PRIVACY -> openSite("privacy")
            FooterItem.DIAGNOSTICS -> scope.launch {
                Diagnostics.export(context, Diagnostics.header(context, appearance, accountSettings.display.value.showUserIcons))
                    .onFailure { alerts.show("Couldn't export diagnostics", it) }
            }
            FooterItem.CHANGELOG -> openSite("changelog")
            FooterItem.VERSION -> Unit
            // The caller's scope only waits: the shared check outlives Settings and the root host shows the result.
            FooterItem.CHECK_FOR_UPDATES ->
                if (downloadedApk(updateState) != null) appUpdates.restartToUpdate() else scope.launch { appUpdates.check(manual = true) }
            FooterItem.UPDATE_AUTOMATICALLY -> appUpdates.setAutomatic(!updateAutomatically)
        }
    }

    val trimmed = query.trim()
    val searching = trimmed.isNotEmpty()
    fun matches(title: String) = !searching || foldedContains(title, trimmed)
    val destinations = mutableListOf<Destination>()
    for (item in Destination.entries) {
        if (item == Destination.ENCRYPTION && sessionActions.e2ee == null) continue
        val terms = when (item) {
            Destination.DISPLAY -> "Appearance Text size Theme Language Timestamp Chat Embeds " + appLabel("Language")
            Destination.MESSENGER -> "New message alerts Sign-on Sign-off Sound Away Friends"
            Destination.NOTIFICATIONS -> "Sound Push Quiet hours Snooze Email Privacy Channel network overrides Grouping Delivery test Why was I notified"
            Destination.HIGHLIGHTS -> "Mention Keyword Urgent"
            Destination.BLOCKED -> "Ignore Masks"
            Destination.SERVICES -> "Trust Approve service identity Anope Atheme GroupServ Advanced configuration"
            Destination.IRC_ACCOUNT -> "NickServ Register Identify Group nicknames Certificates Protection Privacy Hostname Auto-join My channels"
            Destination.ENCRYPTION -> "Unlock Passkey Safety number Identity Link device Backup Restore Recovery OpenPGP"
            Destination.SESSIONS -> "Sign out Revoke Devices"
            Destination.BOUNCER -> "Connections ZNC Password Network access Certificates Modules"
            else -> ""
        }
        if (matches(item.title) || matches(appLabel(item.title)) || matches(terms)) destinations.add(item)
    }
    val footerItems = FooterItem.entries.filter {
        (it != FooterItem.UPDATE_AUTOMATICALLY || updatesItself) && matches(it.title)
    }
    val signOutTitle = "Sign Out"
    val deleteTitle = "Delete Account…"
    val destructive = listOf(signOutTitle, deleteTitle).filter { matches(it) }
    val accountMatch = matches("Account Username Sign-in methods Password Profile Avatar Profile picture Chat history allowance") || matches(appLabel("Account"))
    val shortcuts = if (!searching) emptyList() else buildList<Pair<SettingsRoute, String>> {
        for ((name, terms) in displaySearch) if (matches("$name $terms") || matches(appLabel(name))) add(SettingsRoute.DISPLAY to name)
        if (notificationPolicy.view.value != null) for (panel in DeliveryPanel.entries) {
            if (matches(panel.label)) add(SettingsRoute.NOTIFICATIONS to panel.label)
        }
        for (label in bouncerDestinations) if (matches(label)) add(SettingsRoute.BOUNCER to label)
        if (matches("Set a password Change Password") || matches(appLabel("Password"))) add(SettingsRoute.CHANGE_PASSWORD to "Password")
    }.take(8)
    var cursor by remember(trimmed) { mutableStateOf(0) }
    fun choose() {
        val selected = shortcuts.getOrNull(cursor)
        if (selected != null) onJump(selected.first, selected.second)
        else if (accountMatch && profile is Profile.SignedIn) onNavigate(SettingsRoute.ACCOUNT)
        else destinations.firstOrNull()?.let { onNavigate(it.route) }
    }
    val noResults = searching && shortcuts.isEmpty() && !accountMatch && destinations.isEmpty() && footerItems.isEmpty() && destructive.isEmpty()

    SettingsScaffold(
        title = appLabel("Settings"),
        onBack = { if (searching) query = "" else onClose() },
        below = {
            SearchField(
                query,
                { query = it },
                appLabel("Search Settings"),
                modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter).onPreviewKeyEvent { event ->
                    if (!searching || event.type != KeyEventType.KeyDown) false else when (event.key) {
                        Key.Escape -> { query = ""; true }
                        Key.Enter -> { choose(); true }
                        Key.DirectionDown, Key.DirectionUp, Key.MoveHome, Key.MoveEnd -> {
                            if (shortcuts.isNotEmpty()) cursor = when (event.key) {
                                Key.DirectionDown -> (cursor + 1) % shortcuts.size
                                Key.DirectionUp -> (cursor + shortcuts.lastIndex) % shortcuts.size
                                Key.MoveHome -> 0
                                else -> shortcuts.lastIndex
                            }
                            shortcuts.isNotEmpty()
                        }
                        else -> false
                    }
                },
                onSearch = { if (searching) choose() },
            )
        },
        message = if (noResults) appLabel("No results") else null,
    ) {
        if (shortcuts.isNotEmpty()) settingsSection("matchingSections", header = "Jump to", rows = shortcuts.mapIndexed { i, (route, label) ->
            { SettingsRow(appLabel(label), titleColor = if (cursor == i) c.accent else null, onClick = { onJump(route, label) }) }
        })
        if (accountMatch) {
            settingsSection(
                key = "profile",
                rows = listOf {
                    val p = profile
                    SettingsRow(
                        title = when (p) {
                            Profile.Loading -> "…"
                            Profile.SignedOut -> "Not signed in"
                            is Profile.SignedIn -> p.username
                        },
                        subtitle = (p as? Profile.SignedIn)?.email?.takeIf { it.isNotEmpty() },
                        leading = (p as? Profile.SignedIn)?.let { { LetterAvatar(it.username, Grid.leadingColumn, shape = CircleShape) } },
                        onClick = if (p is Profile.SignedIn && !busy) ({ onNavigate(SettingsRoute.ACCOUNT) }) else null,
                        trailing = if (p is Profile.SignedIn) ({ Chevron() }) else null,
                    )
                },
            )
        }
        if (destinations.isNotEmpty()) {
            item(key = "destinations") {
                Column(Modifier.padding(top = Grid.section), verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                    for (row in destinations.chunked(3)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                            for (d in row) {
                                DestinationTile(
                                    title = appLabel(d.title),
                                    icon = d.icon,
                                    tint = d.tint(c),
                                    glyph = d.glyph,
                                    value = value(d),
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onNavigate(d.route) },
                                )
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
        if (footerItems.isNotEmpty()) {
            settingsSection(
                key = "footer",
                rows = footerItems.map { item ->
                    {
                        if (item == FooterItem.UPDATE_AUTOMATICALLY) {
                            SettingsRow(
                                title = item.title,
                                subtitle = UpdateTexts.automaticFooter(),
                                modifier = Modifier.testTag(UPDATE_AUTOMATICALLY_TAG),
                                onClick = if (busy) null else ({ select(item) }),
                            ) {
                                Switch(checked = updateAutomatically, onCheckedChange = { select(item) }, enabled = !busy)
                            }
                        } else if (item == FooterItem.CHECK_FOR_UPDATES) {
                            val checkingRow = updateChecking
                            val downloaded = downloadedApk(updateState)
                            SettingsRow(
                                title = if (downloaded != null) UpdateTexts.RESTART else item.title,
                                titleColor = if (checkingRow) c.textSecondary else null,
                                modifier = Modifier.testTag(CHECK_FOR_UPDATES_TAG),
                                leading = {
                                    Icon(
                                        Icons.Filled.SystemUpdate,
                                        contentDescription = null,
                                        tint = if (checkingRow) c.textSecondary else c.link,
                                    )
                                },
                                value = downloaded?.versionName ?: updateStatus(updateChecking, updateState),
                                // A running check disables only this action.
                                onClick = if (checkingRow || busy) null else ({ select(item) }),
                            )
                        } else {
                            SettingsRow(
                                title = item.title,
                                leading = item.icon?.let { icon -> { Icon(icon, contentDescription = null, tint = c.link) } },
                                value = when (item) {
                                    FooterItem.VERSION -> "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                                    FooterItem.SUPPORT -> hub?.shell?.supportUnread?.takeIf { it > 0 }?.let { "$it unread" }
                                    else -> null
                                },
                                onClick = if (item == FooterItem.VERSION || busy) null else ({ select(item) }),
                            )
                        }
                    }
                },
            )
        }
        if (destructive.isNotEmpty()) {
            settingsSection(
                key = "destructive",
                footer = "Permanently erases your account, networks, history and NickServ registration on every device.",
                rows = destructive.map { title ->
                    {
                        SettingsRow(
                            title = title,
                            titleColor = c.error,
                            centered = true,
                            onClick = if (busy) null else ({
                                if (title == signOutTitle) {
                                    // No touches while the server calls run (`isUserInteractionEnabled = false`); a
                                    // sign-out cancelled at the encryption-keys question gives the screen back.
                                    busy = true
                                    scope.launch {
                                        sessionActions.signOut()
                                        busy = false
                                    }
                                } else {
                                    confirmation = deleteConfirmation {
                                        busy = true
                                        scope.launch {
                                            sessionActions.deleteAccount().onFailure { alerts.show("Account not deleted", it) }
                                            busy = false
                                        }
                                    }
                                }
                            }),
                        )
                    }
                },
            )
        }
    }
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
}

/** Test tag of the Check for updates row (iOS `settings.checkForUpdates`). */
const val CHECK_FOR_UPDATES_TAG = "settings.checkForUpdates"
const val UPDATE_AUTOMATICALLY_TAG = "settings.updateAutomatically"

/** The downloaded update of an APK installation, which the check row then offers to install. */
private fun downloadedApk(state: UpdateState): AvailableRelease? =
    (state as? UpdateState.Downloaded)?.release?.takeIf { it.channel == UpdateChannel.APK }

/** The Check for updates row's status, from the shared update state (`SettingsViewController.updateStatus`). */
private fun updateStatus(checking: Boolean, state: UpdateState): String? = when {
    checking -> "Checking…"
    else -> when (state) {
        UpdateState.Checking -> "Checking…"
        UpdateState.UpToDate -> "Up to date"
        is UpdateState.Available -> "Update available"
        is UpdateState.Downloading -> state.progress?.let { "Downloading ${(it * 100).roundToInt()}%" } ?: "Downloading…"
        is UpdateState.Downloaded -> "Ready to install"
        is UpdateState.Installing -> "Installing…"
        is UpdateState.RequiresOs -> "Needs newer Android"
        UpdateState.Idle, UpdateState.Unavailable -> null
    }
}

/** A colour-coded destination tile: icon badge, title, current-state value. */
@Composable
private fun DestinationTile(
    title: String,
    icon: ImageVector,
    tint: Color,
    glyph: Color,
    value: String?,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .height(100.dp)
            .clip(shape)
            .background(c.groupedCell)
            .border(1.dp, c.border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(top = Grid.margin, start = Grid.unit * 2, end = Grid.unit * 2, bottom = Grid.unit),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(tint), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = glyph, modifier = Modifier.size(20.dp))
        }
        Text(
            title,
            color = c.chatText,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(top = Grid.unit * 2),
        )
        if (value != null) {
            Text(value, color = c.textSecondary, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun Chevron() {
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = LocalFiberIrcColors.current.textTertiary)
}
