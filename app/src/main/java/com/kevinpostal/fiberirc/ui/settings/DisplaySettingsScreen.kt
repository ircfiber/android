package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.components.buttonShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettings
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.DisplayPrefs
import com.kevinpostal.fiberirc.data.prefs.DisplaySettingsStore
import com.kevinpostal.fiberirc.data.prefs.ModeIndicator
import com.kevinpostal.fiberirc.data.prefs.TimestampFormat
import com.kevinpostal.fiberirc.ui.theme.Appearance
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.TextSizePreset
import com.kevinpostal.fiberirc.ui.theme.chatTextSp
import com.kevinpostal.fiberirc.ui.theme.fiberIrcColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A switch over a [DeviceSettings] flag. */
private class DeviceToggle(val title: String, val get: (DeviceSettings) -> Boolean, val set: (DeviceSettings, Boolean) -> DeviceSettings)

/** A switch over an account display pref. */
private class AccountToggle(val title: String, val get: (DisplayPrefs) -> Boolean, val set: (DisplayPrefs, Boolean) -> DisplayPrefs)

private sealed interface DisplayRow {
    class Device(val toggle: DeviceToggle) : DisplayRow
    class Account(val toggle: AccountToggle) : DisplayRow
    data object MemberPrefixes : DisplayRow
    data object TimestampFormatRow : DisplayRow
    data object ModeIndicatorRow : DisplayRow
    data object OpenLinks : DisplayRow
    data object ImageSize : DisplayRow
}

private fun device(title: String, get: (DeviceSettings) -> Boolean, set: (DeviceSettings, Boolean) -> DeviceSettings) =
    DisplayRow.Device(DeviceToggle(title, get, set))

private fun account(title: String, get: (DisplayPrefs) -> Boolean, set: (DisplayPrefs, Boolean) -> DisplayPrefs) =
    DisplayRow.Account(AccountToggle(title, get, set))

private val messageLayoutRows: List<DisplayRow> = listOf(
    device("Group consecutive messages", { it.groupMessages }) { s, v -> s.copy(groupMessages = v) },
    device("Show Real Names", { it.showRealNames }) { s, v -> s.copy(showRealNames = v) },
    device("Right Hand Side Timestamps", { it.timestampsOnRight }) { s, v -> s.copy(timestampsOnRight = v) },
    account("Show Avatars", { it.showUserIcons }) { p, v -> p.copy(showUserIcons = v) },
    account("Show Timestamps", { it.showTimestamps }) { p, v -> p.copy(showTimestamps = v) },
    DisplayRow.TimestampFormatRow,
    device("Show Seconds", { it.showSeconds }) { s, v -> s.copy(showSeconds = v) },
    DisplayRow.ModeIndicatorRow,
    device("Compact Spacing", { it.compactSpacing }) { s, v -> s.copy(compactSpacing = v) },
    device("Colourise Nicknames", { it.colouriseNicknames }) { s, v -> s.copy(colouriseNicknames = v) },
    account("Colourise Mentions", { it.coloriseMentions }) { p, v -> p.copy(coloriseMentions = v) },
    device("Convert :emocodes: to Emoji", { it.convertEmoji }) { s, v -> s.copy(convertEmoji = v) },
    account("Enlarge Emoji Messages", { it.enlargeEmoji }) { p, v -> p.copy(enlargeEmoji = v) },
    account("Monospace Font", { it.monospaceFont }) { p, v -> p.copy(monospaceFont = v) },
    account("Format Colours", { it.formatColors }) { p, v -> p.copy(formatColors = v) },
    DisplayRow.MemberPrefixes,
)

private val chatEmbedRows: List<DisplayRow> = listOf(
    device("Show Joins, Parts, Quits", { it.showJoinPartDefault }) { s, v -> s.copy(showJoinPartDefault = v) },
    device("Collapse Joins, Parts, Quits", { it.collapseJoinPart }) { s, v -> s.copy(collapseJoinPart = v) },
    device("Embed Uploaded Files", { it.embedUploads }) { s, v -> s.copy(embedUploads = v) },
    device("Inline images", { it.embedExternalMedia }) { s, v -> s.copy(embedExternalMedia = v) },
    device("Inline videos", { it.embedVideos }) { s, v -> s.copy(embedVideos = v) },
    device("Autoplay new videos muted", { it.autoplayMedia }) { s, v -> s.copy(autoplayMedia = v) },
    device("Inline X posts", { it.inlineTweets }) { s, v -> s.copy(inlineTweets = v) },
    device("Inline pastes", { it.embedPastes }) { s, v -> s.copy(embedPastes = v) },
    device("Remove trackers from sent URLs", { it.removeTrackers }) { s, v -> s.copy(removeTrackers = v) },
    device("Hide unfamiliar image previews until tapped", { it.blurExternal }) { s, v -> s.copy(blurExternal = v) },
    device("Embed Using Mobile Data", { it.embedOnCellular }) { s, v -> s.copy(embedOnCellular = v) },
    device("Share Typing Status", { it.shareTyping }) { s, v -> s.copy(shareTyping = v) },
    device("Show Typing Status", { it.showTyping }) { s, v -> s.copy(showTyping = v) },
    device("Show Deleted Messages", { it.showDeletedMessages }) { s, v -> s.copy(showDeletedMessages = v) },
    device("Clear Colours After Sending", { it.clearFormattingAfterSending }) { s, v -> s.copy(clearFormattingAfterSending = v) },
)

private val deviceRows: List<DisplayRow> = listOf(
    device("Prevent Auto-Lock", { it.preventAutoLock }) { s, v -> s.copy(preventAutoLock = v) },
    device("Auto-Capitalization", { it.autoCapitalization }) { s, v -> s.copy(autoCapitalization = v) },
    DisplayRow.OpenLinks,
    device("Show Sidebars In Landscape", { it.sidebarsInLandscape }) { s, v -> s.copy(sidebarsInLandscape = v) },
    device("Server sidebar on the left in landscape", { it.sidebarLeft }) { s, v -> s.copy(sidebarLeft = v) },
    device("Liquid glass server icons", { it.liquidGlass }) { s, v -> s.copy(liquidGlass = v) },
    device("Liquid glass hub controls", { it.liquidGlassControls }) { s, v -> s.copy(liquidGlassControls = v) },
    device("Ask To Post A Snippet", { it.askToPostSnippet }) { s, v -> s.copy(askToPostSnippet = v) },
    device("Open Images in Browser", { it.imagesInBrowser }) { s, v -> s.copy(imagesInBrowser = v) },
    device("Open Videos in Browser", { it.videosInBrowser }) { s, v -> s.copy(videosInBrowser = v) },
)

private val photoRows: List<DisplayRow> = listOf(
    device("Save to Camera Roll", { it.saveToCameraRoll }) { s, v -> s.copy(saveToCameraRoll = v) },
    DisplayRow.ImageSize,
)

private val photoSizes = listOf(512, 1024, 2048, 0)

internal fun TimestampFormat.title(): String = when (this) {
    TimestampFormat.AUTO -> "Automatic"
    TimestampFormat.TWELVE_HOUR -> "12-hour"
    TimestampFormat.TWENTY_FOUR_HOUR -> "24-hour"
}

internal fun ModeIndicator.title(): String = when (this) {
    ModeIndicator.DOTS -> "Colored dots"
    ModeIndicator.SYMBOLS -> "@ / + symbols"
    ModeIndicator.HIDDEN -> "Hidden"
}

internal fun photoSizeTitle(size: Int): String = when (size) {
    512 -> "Small"
    1024 -> "Medium"
    2048 -> "Large"
    else -> "Original"
}

/** A miniature of each candidate, not the active theme, inside the existing leading icon slot. */
@Composable
private fun AppearancePreview(option: Appearance) {
    val c = fiberIrcColors(option, isSystemInDarkTheme())
    Canvas(Modifier.size(Grid.leadingColumn, 24.dp)) {
        val unit = size.height / 24
        fun bar(color: Color, x: Float, y: Float, w: Float, h: Float) =
            drawRect(color, Offset(x * unit, y * unit), Size(w * unit, h * unit))
        val row = CornerRadius((c.rowShape.topStart.toPx(size, this) / 6).coerceAtMost(2.5f * unit))
        val field = CornerRadius((c.inputShape.topStart.toPx(size, this) / 8).coerceAtMost(1.5f * unit))
        drawRect(c.navBar)
        bar(c.panel, 0f, 4f, 11f, 20f)
        drawRoundRect(c.selected, Offset(unit, 6 * unit), Size(9 * unit, 5 * unit), row)
        if (c.theme == Appearance.DRACULA) {
            drawRoundRect(c.accent, Offset(unit, 6 * unit), Size(9 * unit, 5 * unit), row, style = Stroke(unit))
        } else if (c.selectedEdge != Color.Transparent) {
            bar(c.selectedEdge, 1f, 6f, 1f, 5f)
        }
        bar(c.onSelected, 3f, 8f, 5f, 1f)
        bar(c.link, 1f, 13f, 1f, 4f)
        bar(c.bufferUnreadText, 3f, 14f, 6f, 2f)
        bar(c.background, 11f, 4f, 21f, 14f)
        bar(c.chatText, 13f, 6f, 12f, 2f)
        bar(c.rowHighlight, 11f, 10f, 21f, 6f)
        bar(c.mentionMark, 11f, 10f, 1f, 6f)
        bar(c.chatText, 13f, 12f, 15f, 2f)
        bar(c.inputArea, 11f, 18f, 21f, 6f)
        val origin = Offset(13 * unit, 19.5f * unit)
        val pill = Size(17 * unit, 3 * unit)
        drawRoundRect(c.inputPill, origin, pill, field)
        drawRoundRect(c.focus, origin, pill, field, style = Stroke(unit))
    }
}

/** "110%". */
internal fun percent(scale: Double): String = "${(scale * 100).roundToInt()}%"

internal fun snapFontScale(percentValue: Float): Double = ((percentValue.coerceIn(80f, 140f) / 5f).roundToInt() * 5) / 100.0

/**
 * Settings → Display (ports `DisplaySettingsViewController`), in IRCCloud's sections: this device's appearance,
 * message layout, chat & embeds, device options, font size and photo sharing. Rows bind to [DeviceSettingsStore]
 * (kept on this device), [DisplaySettingsStore] (appearance) or [AccountSettingsStore] (kept on the account under
 * this install's profile: POST /api/me/display-prefs, POST /api/me/show-member-prefixes); each saves at once (the
 * font size slider on release) and a failed account save puts the control back.
 */
@Composable
fun DisplaySettingsScreen(
    displaySettings: DisplaySettingsStore,
    accountSettings: AccountSettingsStore,
    deviceSettings: DeviceSettingsStore,
    onBack: () -> Unit,
    startSection: String? = null,
) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val appearance by displaySettings.appearance.collectAsStateWithLifecycle()
    val prefs by accountSettings.display.collectAsStateWithLifecycle()
    val language by accountSettings.language.collectAsStateWithLifecycle()
    var undoSize by remember { mutableStateOf<Pair<TextSizePreset, Int>?>(null) }
    LaunchedEffect(undoSize) {
        if (undoSize != null) { kotlinx.coroutines.delay(4000); undoSize = null }
    }
    val memberPrefixes by accountSettings.showMemberPrefixes.collectAsStateWithLifecycle()
    val tooltips by accountSettings.sidebarTooltips.collectAsStateWithLifecycle()
    val device by deviceSettings.settings.collectAsStateWithLifecycle()

    fun save(change: suspend () -> Unit) {
        scope.launch { runCatching { change() }.onFailure { if (it !is kotlinx.coroutines.CancellationException) alerts.show("Couldn't save setting", it) } }
    }

    @Composable
    fun row(r: DisplayRow) {
        when (r) {
            is DisplayRow.Device -> SettingsSwitchRow(appLabel(r.toggle.title), r.toggle.get(device)) { on ->
                deviceSettings.update { r.toggle.set(it, on) }
            }
            is DisplayRow.Account -> SettingsSwitchRow(appLabel(r.toggle.title), r.toggle.get(prefs)) { on ->
                save { accountSettings.updateDisplay { r.toggle.set(it, on) } }
            }
            DisplayRow.MemberPrefixes -> SettingsSwitchRow(appLabel("Member Prefixes"), memberPrefixes) { on ->
                save { accountSettings.setShowMemberPrefixes(on) }
            }
            DisplayRow.TimestampFormatRow -> PopUpRow(appLabel("Timestamp Format"), TimestampFormat.entries, prefs.timestampFormat, { it.title() }) { f ->
                save { accountSettings.updateDisplay { it.copy(timestampFormat = f) } }
            }
            DisplayRow.ModeIndicatorRow -> PopUpRow(appLabel("Mode Indicators"), ModeIndicator.entries, prefs.modeIndicator, { it.title() }) { m ->
                save { accountSettings.updateDisplay { it.copy(modeIndicator = m) } }
            }
            DisplayRow.OpenLinks -> PopUpRow(
                "Open Links In",
                listOf(true, false),
                device.openLinksInApp,
                { if (it) "In-App Browser" else "Browser" },
            ) { v -> deviceSettings.update { it.copy(openLinksInApp = v) } }
            DisplayRow.ImageSize -> PopUpRow(
                "Image Size",
                photoSizes,
                device.photoMaxDimension,
                ::photoSizeTitle,
                subtitle = { if (it > 0) "$it px" else null },
            ) { v -> deviceSettings.update { it.copy(photoMaxDimension = v) } }
        }
    }

    var defaults by remember { mutableStateOf<Confirmation?>(null) }
    ConfirmDialog(defaults) { defaults = null }
    val appearanceLabel = appLabel("Appearance")
    val languageLabel = appLabel("Language")
    val textSizeLabel = appLabel("Text Size")
    val layoutLabel = appLabel("Message layout")
    val messagesLabel = appLabel("Messages")
    val chatLabel = appLabel("Chat & embeds")
    val typingLabel = appLabel("Typing & presence")
    val holidayLabel = appLabel("Holiday themes")
    val sections = buildList {
        add(holidayLabel); add(appearanceLabel); add(languageLabel); add(layoutLabel); add(messagesLabel); add(chatLabel)
        if (accountSettings.clientProfile != null) add(typingLabel)
        if (accountSettings.scrollback != null) add("Local history")
        add("Device"); add(textSizeLabel); add("Photo sharing")
    }
    val start = when (startSection) {
        "Appearance" -> appearanceLabel; "Language" -> languageLabel; "Text size" -> textSizeLabel
        "Message layout" -> layoutLabel; "Messages" -> messagesLabel; "Chat & embeds" -> chatLabel
        "Typing & presence" -> typingLabel; "Seasonal cards" -> holidayLabel; else -> startSection
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(sections.indexOf(start.orEmpty()).coerceAtLeast(0))
    SettingsScaffold(title = appLabel("Display"), onBack = onBack, listState = listState, below = {
        PopUpRow(appLabel("On this page"), sections, sections[listState.firstVisibleItemIndex.coerceAtMost(sections.lastIndex)], { it }) { name ->
            scope.launch { listState.scrollToItem(sections.indexOf(name)) }
        }
    }) {
        settingsSection(key = "holidayThemes", header = holidayLabel, rows = listOf({
            SettingsSwitchRow(holidayLabel, device.showHolidayThemes) { next -> deviceSettings.update { it.copy(showHolidayThemes = next) } }
        }))
        settingsSection(
            key = "appearance",
            header = appearanceLabel,
            footer = "This device only.",
            rows = Appearance.entries.map { option ->
                {
                    val selected = option == appearance
                    SettingsRow(
                        option.title(),
                        leading = { AppearancePreview(option) },
                        onClick = { accountSettings.clientProfile?.changeTheme(option) ?: displaySettings.setAppearance(option) },
                        trailing = if (selected) ({
                            Icon(
                                Icons.Filled.Check, contentDescription = "Selected", tint = c.onAccent,
                                modifier = Modifier.background(c.accent, c.buttonShape).padding(2.dp).size(20.dp),
                            )
                        }) else null,
                    )
                }
            },
        )
        settingsSection(key = "language", header = languageLabel, rows = listOf({
            PopUpRow(appLabel("Display language"), AccountSettingsStore.languages.keys.toList(), language,
                { AccountSettingsStore.languages.getValue(it) }) { code -> save { accountSettings.changeLanguage(code) } }
        }), footer = "Account setting. Automatic follows your device. Untranslated text stays in English.")
        settingsSection(
            key = "layoutStyle", rows = listOf({
                PopUpRow(layoutLabel, listOf("compact", "comfortable", "separate", "inline"), device.messageLayout,
                    { it.replaceFirstChar(Char::uppercase) }) { next ->
                    deviceSettings.update { it.copy(messageLayout = next, nicknamesOnSeparateLine = next != "inline") }
                }
            }),
        )
        settingsSection(
            key = "messageLayout",
            header = messagesLabel,
            footer = "Message layout settings apply to this device only; the web and your other devices keep their own.",
            rows = messageLayoutRows.map { r -> { row(r) } },
        )
        settingsSection(
            key = "chatEmbeds",
            header = chatLabel,
            footer = "Per-chat settings take precedence. Unfamiliar image previews stay unloaded until you reveal them. Android doesn’t collect web usage analytics. Release builds can report crashes separately.",
            rows = buildList<@Composable () -> Unit> {
                add {
                    PopUpRow(appLabel("Update frequency"), listOf(0, 250, 500, 1000), device.liveUpdateIntervalMs,
                        { when (it) { 250 -> "4 times a second"; 500 -> "2 times a second"; 1000 -> "Once a second"; else -> "Fastest" } }) { ms ->
                        deviceSettings.update { it.copy(liveUpdateIntervalMs = ms) }
                    }
                }
                for (r in chatEmbedRows) add { row(r) }
            },
        )
        accountSettings.clientProfile?.let { profile ->
            item(key = "deviceProfile") {
                val failed by profile.failed.collectAsStateWithLifecycle()
                androidx.compose.foundation.layout.Column {
                    SettingsSwitchRow(appLabel("Sidebar tooltips"), tooltips) { on -> save { accountSettings.setSidebarTooltips(on) } }
                    com.kevinpostal.fiberirc.ui.shell.LocalHubPeople.current?.shell?.let { shell ->
                        SettingsSwitchRow(appLabel("Unread section"), "unread" !in shell.hub.folded) { shell.hub.toggle("unread") }
                        val defaults = com.kevinpostal.fiberirc.data.prefs.HubLayout(folders = shell.hub.layout.folders)
                        SettingsRow("Reset hub layout", onClick = if (shell.hub.saving || shell.hub.layout == defaults) null
                            else ({ shell.saveHub(defaults, true) }))
                    }
                    SettingsSwitchRow(appLabel("Mark away when inactive"), device.markAwayWhenInactive) { enabled ->
                        deviceSettings.update { it.copy(markAwayWhenInactive = enabled) }
                    }
                    if (device.markAwayWhenInactive) PopUpRow("Away after", listOf(5, 15, 30, 60), device.awayAfterMinutes,
                        { "$it minutes" }) { minutes -> deviceSettings.update { it.copy(awayAfterMinutes = minutes) } }
                    PopUpRow(appLabel("Link preview size"), listOf("small", "medium", "large"), device.previewSize,
                        { it.replaceFirstChar(Char::uppercase) }) { next -> deviceSettings.update { it.copy(previewSize = next) } }
                    if (failed) SettingsRow("Device settings not saved · Retry", onClick = profile::retry)
                    SettingsRow("Use as defaults for new devices", onClick = {
                        defaults = Confirmation("Use as defaults for new devices?", "New devices will start with this profile. Other existing devices won’t change.", "Save defaults") {
                            save { accountSettings.saveDefaults(); alerts.show("Defaults saved", "New devices will start with this profile.") }
                        }
                    })
                }
            }
        }
        accountSettings.scrollback?.let { store ->
            item(key = "historyPrivacy") {
                val consent by store.consent.collectAsStateWithLifecycle()
                if (consent.owner.isNotBlank()) {
                    androidx.compose.foundation.layout.Column {
                        SettingsSwitchRow("Keep recent scrollback on this device", consent.recent) { value ->
                            save { store.change(value, consent.warm) }
                        }
                        Text("Encrypted for up to 24 hours. Saved history is checked with the server before display.")
                        if (consent.mode != "off" || consent.warm) {
                            SettingsSwitchRow(appLabel("Preload channel history on this device"), consent.warm) { value ->
                                save { store.change(consent.recent, value) }
                            }
                            Text(if (consent.mode == "shadow") "Preload is being evaluated. No messages are downloaded."
                                else "While the app is active, joined channels are prepared in the background, pinned first.")
                        }
                        consent.error?.let { problem ->
                            SettingsRow(problem, onClick = { save { store.change(false, false) } })
                        }
                    }
                }
            }
        }
        settingsSection(
            key = "device",
            header = "Device",
            footer = "This device only.",
            rows = deviceRows.map { r -> { row(r) } },
        )
        settingsSection(
            key = "fontSize",
            header = textSizeLabel,
            footer = "Chat text on this device, on top of the system font size (Settings → Display → Font size).",
            rows = listOf(
                {
                    PopUpRow(
                        title = appLabel("Text Size"),
                        options = TextSizePreset.entries,
                        selected = device.textSize,
                        label = {
                            when (it) {
                                TextSizePreset.S -> "Small"
                                TextSizePreset.M -> "Medium"
                                TextSizePreset.L -> "Large"
                                TextSizePreset.XL -> "Extra Large"
                                TextSizePreset.XXL -> "Extra Extra Large"
                            }
                        },
                    ) { size ->
                        undoSize = device.textSize to prefs.chatScalePct
                        deviceSettings.update { it.copy(textSize = size) }
                    }
                },
                { FontScaleSlider(prefs.chatFontScale) { s ->
                    undoSize = device.textSize to prefs.chatScalePct
                    save { accountSettings.updateDisplay { it.copy(chatScalePct = (s * 100).roundToInt()) } }
                } },
                {
                    val undo = undoSize
                    SettingsRow(if (undo != null) appLabel("Undo") else appLabel("Reset text size"), onClick = {
                        undoSize = if (undo == null) device.textSize to prefs.chatScalePct else null
                        val size = undo?.first ?: TextSizePreset.M
                        val scale = undo?.second ?: 100
                        save {
                            accountSettings.updateDisplay { it.copy(chatScalePct = scale) }
                            deviceSettings.update { it.copy(textSize = size) }
                        }
                    })
                },
                {
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "The quick brown fox jumps over the lazy dog.",
                            color = c.chatText,
                            fontFamily = sampleFamily(prefs.monospaceFont),
                            fontSize = chatTextSp(15f, device.textSize, prefs.chatScalePct).sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(percent(prefs.chatFontScale), color = c.textSecondary, modifier = Modifier.padding(start = Grid.gutter))
                    }
                },
            ),
        )
        settingsSection(
            key = "photoSharing",
            header = "Photo Sharing",
            footer = "This device only. Image Size is the longest side of the photos you share.",
            rows = photoRows.map { r -> { row(r) } },
        )
    }
    ErrorDialog(alerts)
}

/** 80–140 % in 10 % steps; dragging snaps, and releasing saves once ([onCommit]), so the sample row follows the save. */
@Composable
private fun FontScaleSlider(scale: Double, onCommit: (Double) -> Unit) {
    val c = LocalFiberIrcColors.current
    val range = DisplayPrefs.CHAT_SCALE_PCT_RANGE
    var dragging by remember { mutableStateOf(false) }
    var value by remember { mutableFloatStateOf((scale * 100).toFloat()) }
    var pending by remember { mutableDoubleStateOf(scale) }
    // Follows the saved value (a commit, a failed save putting it back, another device's change) except mid-drag.
    LaunchedEffect(scale) {
        if (!dragging) {
            value = (scale * 100).toFloat()
            pending = scale
        }
    }
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.TextDecrease, contentDescription = null, tint = c.textSecondary)
        Slider(
            value = value,
            onValueChange = { v ->
                dragging = true
                pending = snapFontScale(v)
                value = (pending * 100).toFloat()
            },
            onValueChangeFinished = {
                dragging = false
                if (pending != scale) onCommit(pending)
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = 11,
            modifier = Modifier.weight(1f).padding(horizontal = Grid.gutter),
        )
        Icon(Icons.Filled.TextIncrease, contentDescription = null, tint = c.textSecondary)
    }
}

/** The sample's font: the chat's (monospace when the account's Monospace Font is on). */
internal fun sampleFamily(monospace: Boolean): FontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
