package com.kevinpostal.fiberirc.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.kevinpostal.fiberirc.data.api.SiteJson
import com.kevinpostal.fiberirc.data.irc.ComposeStyle
import com.kevinpostal.fiberirc.data.irc.ComposeStyleRecent
import com.kevinpostal.fiberirc.ui.theme.TextSizePreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlin.math.roundToInt

/**
 * Settings that stay on this phone, never synced (ports `DeviceSettings.swift`): message layout, chat & embeds,
 * device options and photo sharing. Account-synced chat settings are [AccountSettingsStore] and [BufferPrefsStore].
 */
data class DeviceSettings(
    // Message layout
    val nicknamesOnSeparateLine: Boolean = true,
    val showRealNames: Boolean = true,
    val timestampsOnRight: Boolean = true,
    val compactSpacing: Boolean = false,
    val messageLayout: String = "separate",
    val markAwayWhenInactive: Boolean = false,
    val awayAfterMinutes: Int = 15,
    val liveUpdateIntervalMs: Int = 0,
    val showSeconds: Boolean = false,
    val colouriseNicknames: Boolean = true,
    val convertEmoji: Boolean = true,
    // Chat & embeds
    /** Show joins, parts, quits where a buffer has no setting of its own. */
    val showJoinPartDefault: Boolean = true,
    /** Collapse joins, parts, quits where a buffer has no setting of its own. */
    val collapseJoinPart: Boolean = true,
    val embedUploads: Boolean = true,
    val embedExternalMedia: Boolean = true,
    val embedOnCellular: Boolean = true,
    val shareTyping: Boolean = true,
    val showTyping: Boolean = true,
    val showHolidayThemes: Boolean = true,
    val sidebarLeft: Boolean = true,
    val liquidGlass: Boolean = true,
    val liquidGlassControls: Boolean = true,
    val peopleSort: String = "recent",
    val groupMessages: Boolean = true,
    val embedVideos: Boolean = true,
    val autoplayMedia: Boolean = false,
    val inlineTweets: Boolean = true,
    val embedPastes: Boolean = true,
    val previewSize: String = "medium",
    val blurExternal: Boolean = false,
    val removeTrackers: Boolean = false,
    val messengerMessageSound: Boolean = true,
    val messengerPresenceSound: Boolean = false,
    val showDeletedMessages: Boolean = false,
    val clearFormattingAfterSending: Boolean = true,
    /** Outgoing-message styling picked in the composer's "Aa" sheet. */
    val composeStyle: ComposeStyle = ComposeStyle.Default,
    /** The style the "Aa" button last switched off, so re-opening the sheet starts from it. */
    val composeStyleLast: ComposeStyle = ComposeStyle.Default,
    /** Last-used styles, most recent first; at most [MAX_RECENTS]. */
    val composeStyleRecents: List<ComposeStyleRecent> = emptyList(),
    /**
     * The composer's encryption lock (Settings → Encryption). Off by default: most people never encrypt, and a stray
     * tap on the lock turned encryption on for new users. A conversation already encrypted keeps its lock.
     */
    val encryptionLockInComposer: Boolean = false,
    // Device
    /** Keeps the screen on in chat (`FLAG_KEEP_SCREEN_ON`; iOS `isIdleTimerDisabled`). */
    val preventAutoLock: Boolean = false,
    val autoCapitalization: Boolean = true,
    /** Links open in a Custom Tab (else the system browser). */
    val openLinksInApp: Boolean = true,
    val sidebarsInLandscape: Boolean = true,
    val askToPostSnippet: Boolean = true,
    val imagesInBrowser: Boolean = false,
    val videosInBrowser: Boolean = false,
    // Photo sharing
    val saveToCameraRoll: Boolean = true,
    /** Longest side of a shared photo in pixels; 0 sends the original. */
    val photoMaxDimension: Int = 1024,
    /** Device-local preset, applied on top of the per-install slider and Android's system font scale. */
    val textSize: TextSizePreset = TextSizePreset.M,
) {
    companion object {
        const val MAX_RECENTS = 8
    }
}

/** `device_settings` SharedPreferences, keys `device.<name>` (the iOS UserDefaults names). Main-thread confined. */
class DeviceSettingsStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE)) {
        if (!prefs.contains(key("peopleSort"))) {
            val previous = context.getSharedPreferences("people", Context.MODE_PRIVATE)
            val sort = previous.getString("people_sort", null)?.lowercase()
            if (sort != null && sort in listOf("name", "online", "recent")) update { it.copy(peopleSort = sort) }
            previous.edit().remove("people_sort").apply()
        }
    }

    internal var onProfileChange: ((DeviceSettings, DeviceSettings) -> Unit)? = null
    internal fun bindProfile(id: String): Boolean {
        val owner = key("profileOwner")
        val last = prefs.getString(owner, null)
        if (last != id) prefs.edit().putString(owner, id).apply()
        return last != null && last != id
    }
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<DeviceSettings> = _settings.asStateFlow()

    /** Applies [change] (clamping dimension and recents) and saves it. */
    fun update(change: (DeviceSettings) -> DeviceSettings) {
        val next = normalized(change(_settings.value))
        if (next == _settings.value) return
        val old = _settings.value
        _settings.value = next
        write(next)
        onProfileChange?.invoke(old, next)
    }

    private fun normalized(s: DeviceSettings) = s.copy(
        photoMaxDimension = s.photoMaxDimension.coerceAtLeast(0),
        awayAfterMinutes = s.awayAfterMinutes.takeIf { it == 5 || it == 15 || it == 30 || it == 60 } ?: 15,
        liveUpdateIntervalMs = s.liveUpdateIntervalMs.takeIf { it == 250 || it == 500 || it == 1000 } ?: 0,
        composeStyleRecents = s.composeStyleRecents.take(DeviceSettings.MAX_RECENTS),
    )

    /** The pre-sync local Font Size (`device.chatFontScale`, a Double string), removed on read; null when absent or 100%. */
    internal fun monitored(network: String) = prefs.getStringSet(key("monitor.$network"), null).orEmpty()

    internal fun saveMonitored(network: String, nicks: Set<String>) {
        prefs.edit().putStringSet(key("monitor.$network"), nicks).apply()
    }

    fun takeLegacyChatScalePct(): Int? {
        val raw = prefs.getString(key("chatFontScale"), null) ?: return null
        prefs.edit().remove(key("chatFontScale")).apply()
        val pct = ((raw.toDoubleOrNull() ?: return null) * 10).roundToInt() * 10
        return pct.takeIf { it != 100 && it in DisplayPrefs.CHAT_SCALE_PCT_RANGE }
    }

    private fun read(): DeviceSettings {
        val d = DeviceSettings()
        fun b(name: String, fallback: Boolean) = if (prefs.contains(key(name))) prefs.getBoolean(key(name), fallback) else fallback
        return normalized(
            DeviceSettings(
                nicknamesOnSeparateLine = b("nicknamesOnSeparateLine", d.nicknamesOnSeparateLine),
                showRealNames = b("showRealNames", d.showRealNames),
                timestampsOnRight = b("timestampsOnRight", d.timestampsOnRight),
                compactSpacing = b("compactSpacing", d.compactSpacing),
                messageLayout = prefs.getString(key("messageLayout"), null) ?: if (b("nicknamesOnSeparateLine", d.nicknamesOnSeparateLine)) "separate" else "inline",
                markAwayWhenInactive = b("markAwayWhenInactive", false),
                awayAfterMinutes = prefs.getInt(key("awayAfterMinutes"), 15),
                liveUpdateIntervalMs = prefs.getInt(key("liveUpdateIntervalMs"), 0),
                showSeconds = b("showSeconds", d.showSeconds),
                colouriseNicknames = b("colouriseNicknames", d.colouriseNicknames),
                convertEmoji = b("convertEmoji", d.convertEmoji),
                showJoinPartDefault = b("showJoinPartDefault", d.showJoinPartDefault),
                collapseJoinPart = b("collapseJoinPart", d.collapseJoinPart),
                embedUploads = b("embedUploads", d.embedUploads),
                embedExternalMedia = b("embedExternalMedia", d.embedExternalMedia),
                embedOnCellular = b("embedOnCellular", d.embedOnCellular),
                shareTyping = b("shareTyping", d.shareTyping),
                showTyping = b("showTyping", d.showTyping),
                showHolidayThemes = b("showHolidayThemes", d.showHolidayThemes),
                sidebarLeft = b("sidebarLeft", d.sidebarLeft),
                liquidGlass = b("liquidGlass", d.liquidGlass),
                liquidGlassControls = b("liquidGlassControls", d.liquidGlassControls),
                peopleSort = prefs.getString(key("peopleSort"), null) ?: d.peopleSort,
                groupMessages = b("groupMessages", d.groupMessages),
                embedVideos = b("embedVideos", d.embedVideos),
                autoplayMedia = b("autoplayMedia", d.autoplayMedia),
                inlineTweets = b("inlineTweets", d.inlineTweets),
                embedPastes = b("embedPastes", d.embedPastes),
                previewSize = prefs.getString(key("previewSize"), d.previewSize) ?: d.previewSize,
                blurExternal = b("blurExternal", d.blurExternal),
                removeTrackers = b("removeTrackers", d.removeTrackers),
                messengerMessageSound = b("messengerMessageSound", d.messengerMessageSound),
                messengerPresenceSound = b("messengerPresenceSound", d.messengerPresenceSound),
                showDeletedMessages = b("showDeletedMessages", d.showDeletedMessages),
                clearFormattingAfterSending = b("clearFormattingAfterSending", d.clearFormattingAfterSending),
                composeStyle = json("composeStyle", ComposeStyle.serializer()) ?: d.composeStyle,
                composeStyleLast = json("composeStyleLast", ComposeStyle.serializer()) ?: d.composeStyleLast,
                composeStyleRecents = json("composeStyleRecents", RECENTS) ?: d.composeStyleRecents,
                encryptionLockInComposer = b("encryptionLockInComposer", d.encryptionLockInComposer),
                preventAutoLock = b("preventAutoLock", d.preventAutoLock),
                autoCapitalization = b("autoCapitalization", d.autoCapitalization),
                openLinksInApp = b("openLinksInApp", d.openLinksInApp),
                sidebarsInLandscape = b("sidebarsInLandscape", d.sidebarsInLandscape),
                askToPostSnippet = b("askToPostSnippet", d.askToPostSnippet),
                imagesInBrowser = b("imagesInBrowser", d.imagesInBrowser),
                videosInBrowser = b("videosInBrowser", d.videosInBrowser),
                saveToCameraRoll = b("saveToCameraRoll", d.saveToCameraRoll),
                photoMaxDimension = if (prefs.contains(key("photoMaxDimension"))) prefs.getInt(key("photoMaxDimension"), d.photoMaxDimension) else d.photoMaxDimension,
                textSize = TextSizePreset.decode(prefs.getString(key("textSize"), null)),
            ),
        )
    }

    private fun write(s: DeviceSettings) {
        val e = prefs.edit()
        fun b(name: String, v: Boolean) = e.putBoolean(key(name), v)
        b("nicknamesOnSeparateLine", s.nicknamesOnSeparateLine)
        b("showRealNames", s.showRealNames)
        b("timestampsOnRight", s.timestampsOnRight)
        b("compactSpacing", s.compactSpacing)
        e.putString(key("messageLayout"), s.messageLayout)
        b("markAwayWhenInactive", s.markAwayWhenInactive)
        e.putInt(key("awayAfterMinutes"), s.awayAfterMinutes)
        e.putInt(key("liveUpdateIntervalMs"), s.liveUpdateIntervalMs)
        b("showSeconds", s.showSeconds)
        b("colouriseNicknames", s.colouriseNicknames)
        b("convertEmoji", s.convertEmoji)
        b("showJoinPartDefault", s.showJoinPartDefault)
        b("collapseJoinPart", s.collapseJoinPart)
        b("embedUploads", s.embedUploads)
        b("embedExternalMedia", s.embedExternalMedia)
        b("embedOnCellular", s.embedOnCellular)
        b("shareTyping", s.shareTyping)
        b("showTyping", s.showTyping)
        b("showHolidayThemes", s.showHolidayThemes)
        b("sidebarLeft", s.sidebarLeft)
        b("liquidGlass", s.liquidGlass)
        b("liquidGlassControls", s.liquidGlassControls)
        e.putString(key("peopleSort"), s.peopleSort)
        b("groupMessages", s.groupMessages)
        b("embedVideos", s.embedVideos)
        b("autoplayMedia", s.autoplayMedia)
        b("inlineTweets", s.inlineTweets)
        b("embedPastes", s.embedPastes)
        b("blurExternal", s.blurExternal)
        b("removeTrackers", s.removeTrackers)
        b("messengerMessageSound", s.messengerMessageSound)
        b("messengerPresenceSound", s.messengerPresenceSound)
        e.putString(key("previewSize"), s.previewSize)
        b("showDeletedMessages", s.showDeletedMessages)
        b("clearFormattingAfterSending", s.clearFormattingAfterSending)
        e.putString(key("composeStyle"), SiteJson.encodeToString(ComposeStyle.serializer(), s.composeStyle))
        e.putString(key("composeStyleLast"), SiteJson.encodeToString(ComposeStyle.serializer(), s.composeStyleLast))
        e.putString(key("composeStyleRecents"), SiteJson.encodeToString(RECENTS, s.composeStyleRecents))
        b("encryptionLockInComposer", s.encryptionLockInComposer)
        b("preventAutoLock", s.preventAutoLock)
        b("autoCapitalization", s.autoCapitalization)
        b("openLinksInApp", s.openLinksInApp)
        b("sidebarsInLandscape", s.sidebarsInLandscape)
        b("askToPostSnippet", s.askToPostSnippet)
        b("imagesInBrowser", s.imagesInBrowser)
        b("videosInBrowser", s.videosInBrowser)
        b("saveToCameraRoll", s.saveToCameraRoll)
        e.putInt(key("photoMaxDimension"), s.photoMaxDimension)
        e.putString(key("textSize"), s.textSize.name)
        e.apply()
    }

    private fun <T> json(name: String, serializer: kotlinx.serialization.KSerializer<T>): T? =
        prefs.getString(key(name), null)?.let { runCatching { SiteJson.decodeFromString(serializer, it) }.getOrNull() }

    companion object {
        const val FILE = "device_settings"
        private val RECENTS = ListSerializer(ComposeStyleRecent.serializer())
        private fun key(name: String) = "device.$name"
    }
}
