package com.kevinpostal.fiberirc.data.prefs

import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.ui.theme.TextSizePreset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Only keys with an Android implementation belong to this install's profile. Other keys remain untouched. */
internal fun DeviceSettings.clientKeys() = buildJsonObject {
    put("textSize", textSize.name.lowercase())
    put("compactMode", compactSpacing)
    put("showHolidayThemes", showHolidayThemes)
    put("sidebarLeft", sidebarLeft)
    put("liquidGlass", liquidGlass)
    put("liquidGlassControls", liquidGlassControls)
    put("peopleSort", peopleSort)
    put("messageLayout", if (nicknamesOnSeparateLine) messageLayout.takeUnless { it == "inline" } ?: "separate" else "inline")
    put("markAwayWhenInactive", markAwayWhenInactive)
    put("awayAfterMinutes", awayAfterMinutes)
    put("groupConsecutiveMessages", groupMessages)
    put("inlineImages", embedExternalMedia)
    put("inlineVideos", embedVideos)
    put("autoplayMedia", autoplayMedia)
    put("inlineTweets", inlineTweets)
    put("inlinePastes", embedPastes)
    put("linkPreviewSize", previewSize)
    put("typingIndicator", shareTyping)
    put("showOthersTyping", showTyping)
    put("blurUnrecognizedLinks", blurExternal)
    put("removeTrackers", removeTrackers)
    put("messengerMessageSound", messengerMessageSound)
    put("messengerPresenceSound", messengerPresenceSound)
}

internal fun DeviceSettings.applyingProfile(profile: JsonObject): DeviceSettings {
    fun b(key: String, default: Boolean) = (profile[key] as? JsonPrimitive)?.booleanOrNull ?: default
    fun text(key: String) = (profile[key] as? JsonPrimitive)?.contentOrNull
    val layout = text("messageLayout")
    return copy(
        textSize = TextSizePreset.decode(text("textSize")),
        compactSpacing = b("compactMode", false),
        showHolidayThemes = b("showHolidayThemes", true),
        sidebarLeft = b("sidebarLeft", true),
        liquidGlass = b("liquidGlass", true),
        liquidGlassControls = b("liquidGlassControls", true),
        peopleSort = text("peopleSort")?.takeIf { it in listOf("recent", "name", "online") } ?: "recent",
        messageLayout = layout?.takeIf { it in listOf("separate", "inline", "comfortable", "compact") } ?: "separate",
        nicknamesOnSeparateLine = layout != "inline",
        markAwayWhenInactive = b("markAwayWhenInactive", false),
        awayAfterMinutes = (profile["awayAfterMinutes"] as? JsonPrimitive)?.intOrNull ?: 15,
        groupMessages = b("groupConsecutiveMessages", true),
        embedExternalMedia = b("inlineImages", true), embedVideos = b("inlineVideos", true), embedPastes = b("inlinePastes", true),
        autoplayMedia = b("autoplayMedia", false),
        inlineTweets = b("inlineTweets", true),
        previewSize = text("linkPreviewSize")?.takeIf { it in listOf("small", "medium", "large") } ?: "medium",
        shareTyping = b("typingIndicator", true), showTyping = b("showOthersTyping", true),
        blurExternal = b("blurUnrecognizedLinks", false), removeTrackers = b("removeTrackers", false),
        messengerMessageSound = b("messengerMessageSound", true), messengerPresenceSound = b("messengerPresenceSound", false),
    )
}

class ClientProfile(private val api: SiteApi, private val device: DeviceSettingsStore) {
    internal var themes: DisplaySettingsStore? = null

    internal fun changeTheme(appearance: com.kevinpostal.fiberirc.ui.theme.Appearance) {
        themes?.setAppearance(appearance)
        if (owner.isEmpty()) return
        if (appearance == com.kevinpostal.fiberirc.ui.theme.Appearance.SYSTEM) {
            pending.remove("theme")
            return
        }
        pending["theme"] = JsonPrimitive(appearance.name.lowercase())
        retry()
    }
    private val scope = MainScope()
    private var owner = ""
    private var version = -1L
    private var generation = 0L
    private var lastRemoval = 0L
    private var job: Job? = null
    private val pending = mutableMapOf<String, JsonElement>()
    private val lock = Mutex()
    private val failure = MutableStateFlow(false)
    val failed = failure.asStateFlow()

    fun reset() {
        generation++
        owner = ""
        lastRemoval = 0L
        job?.cancel()
        sleeping = false
        pending.clear()
        failure.value = false
        version = -1L
        device.onProfileChange = null
    }

    /** Consume a matching socket removal only with the authoritative profile, not a partial or older /me. */
    internal fun deviceRemoved(me: Me, removal: Long) {
        if (removal > lastRemoval) replaceFromServer(me, removal)
    }

    internal fun replaceFromServer(me: Me, removal: Long = lastRemoval) {
        if (me.id != owner || me.prefVersion < version || me.clientPrefs == null) return
        reset()
        owner = me.id
        version = me.prefVersion
        lastRemoval = removal
        device.update { it.applyingProfile(me.clientPrefs) }
        themes?.applyProfileTheme((me.clientPrefs["theme"] as? JsonPrimitive)?.contentOrNull, true)
    }

    fun load(me: Me) {
        if (owner != me.id) { reset(); owner = me.id }
        if (me.prefVersion < version || me.clientPrefs == null) return
        version = me.prefVersion
        device.onProfileChange = null
        val switched = device.bindProfile(owner)
        if (switched || me.clientPrefsSet || me.clientPrefs.isNotEmpty()) {
            val stored = JsonObject(me.clientPrefs + pending)
            device.update { it.applyingProfile(stored) }
            val theme = (stored["theme"] as? JsonPrimitive)?.contentOrNull
            if (switched || theme != null) themes?.applyProfileTheme(theme, switched)
        }
        device.onProfileChange = { before, after ->
            val old = before.clientKeys()
            for ((k, v) in after.clientKeys()) if (old[k] != v) pending[k] = v
            if (pending.isNotEmpty()) retry()
        }
        if (pending.isNotEmpty()) retry()
    }

    private var sleeping = false

    fun retry() {
        if (job?.isActive == true && !sleeping) return
        if (sleeping) job?.cancel()
        sleeping = false
        val token = generation
        job = scope.launch {
            delay(400)
            val backoff = longArrayOf(2_000, 5_000, 15_000, 60_000)
            var attempt = 0
            while (token == generation && pending.isNotEmpty()) {
                try { flush(token); return@launch }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (generation != token) return@launch
                    failure.value = true
                    val transient = e is java.io.IOException || e is com.kevinpostal.fiberirc.data.api.SiteApiError.Server && (e.code == 429 || e.code >= 500)
                    if (!transient || attempt == backoff.size) return@launch
                    sleeping = true
                    delay(backoff[attempt++])
                    sleeping = false
                }
            }
        }
    }

    private suspend fun flush(token: Long) = lock.withLock {
        while (pending.isNotEmpty() && generation == token) {
            val sent = pending.toMap()
            val response = api.postJson("api/me/client-prefs", JsonObject(sent)).getOrThrow().jsonObject
            if (generation != token) return@withLock
            val stored = response.getValue("clientPrefs").jsonObject
            val revision = response.getValue("prefVersion").jsonPrimitive.long
            check(revision >= version && sent.all { (k,v) -> stored[k] == v }) { "Device settings changed elsewhere. Retry." }
            version = revision
            for ((k,v) in sent) pending.remove(k,v)
        }
        if (generation == token) failure.value = false
    }

    suspend fun copyDefaults() {
        val token = generation
        check(owner.isNotEmpty()) { "Refresh this device before saving defaults." }
        pending.putAll(device.settings.value.clientKeys())
        themes?.appearance?.value?.takeUnless { it == com.kevinpostal.fiberirc.ui.theme.Appearance.SYSTEM }?.let {
            pending["theme"] = JsonPrimitive(it.name.lowercase())
        }
        flush(token)
        check(generation == token)
        val response = api.request("POST", listOf("api", "me", "device-defaults")).getOrThrow().jsonObject
        check(generation == token && response.getValue("prefVersion").jsonPrimitive.long >= version)
    }
}
