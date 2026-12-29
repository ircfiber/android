package com.kevinpostal.fiberirc.data.prefs

import android.content.SharedPreferences
import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable
data class HubFolder(val id: String, val name: String, val networkIds: List<String>, val expanded: Boolean = true)

internal val railGroups = listOf(listOf("home", "dms", "activity", "agentbot"), listOf("fund", "settings", "voice"))

@Serializable
internal data class HubLayout(
    val footer: List<String> = listOf("fund"),
    val rail: List<String> = railGroups.flatten(),
    val folders: List<HubFolder> = emptyList(),
) {
    fun ordered(group: List<String>) = (rail + group).distinct().filter { it in group }
}

/** Account mirror. Only native presentation state is kept off the wire. */
internal class HubPrefs(private val prefs: SharedPreferences) {
    var layout by mutableStateOf(prefs.getString("hub.layout", null)?.let {
        runCatching { SiteJson.decodeFromString<HubLayout>(it) }.getOrNull()
    } ?: HubLayout())
        private set
    var saving by mutableStateOf(false)
        private set
    var folded by mutableStateOf(prefs.getStringSet("hub.folds", emptySet()).orEmpty())
        private set
    var hidden by mutableStateOf(prefs.getStringSet("hub.hidden", emptySet()).orEmpty())
        private set
    var dismissed by mutableStateOf(prefs.getStringSet("hub.dismissed", emptySet()).orEmpty())
        private set
    fun dismiss(keys: Set<String>) {
        dismissed = keys.filterTo(mutableSetOf()) {
            (it.substringAfterLast(':').toLongOrNull() ?: 0L) >= System.currentTimeMillis() - 30L * 86400000L
        }
        prefs.edit().putStringSet("hub.dismissed", dismissed).apply()
    }
    var chips by mutableStateOf(prefs.getStringList("hub.chips").orEmpty())
        private set
    fun retain(chats: List<String>) {
        chips = chats.distinct()
        prefs.edit().putStringList("hub.chips", chips).apply()
    }
    fun toggle(section: String) {
        folded = if (section in folded) folded - section else folded + section
        prefs.edit().putStringSet("hub.folds", folded).apply()
    }
    fun hide(key: String, value: Boolean) {
        val id = key.lowercase()
        if ((id in hidden) == value) return
        hidden = if (value) hidden + id else hidden - id
        prefs.edit().putStringSet("hub.hidden", hidden).apply()
    }
    fun last(network: String) = prefs.getString("hub.last.$network", null)
    fun remember(network: String, buffer: String) {
        prefs.edit().putString("hub.last.$network", buffer).apply()
    }
    fun load(me: Me) {
        if (saving) return
        val defaults = HubLayout()
        apply(HubLayout(me.hubFooter ?: defaults.footer, me.hubRailOrder ?: defaults.rail, me.hubFolders.orEmpty()))
    }
    fun reset() {
        layout = HubLayout(); folded = emptySet(); hidden = emptySet(); chips = emptyList(); dismissed = emptySet()
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("hub.") }.forEach { edit.remove(it) }
        edit.apply()
    }
    private fun apply(next: HubLayout) {
        if (next == layout) return
        layout = next
        prefs.edit().putString("hub.layout", SiteJson.encodeToString(next)).apply()
    }
    suspend fun save(api: SiteApi, next: HubLayout, reset: Boolean) {
        if (saving) return
        saving = true
        try {
            suspend fun post(path: String, field: String, value: JsonElement) {
                api.postJson("api/me/hub-$path", buildJsonObject { put(field, value) }).getOrThrow()
            }
            if (reset || next.footer != layout.footer) {
                post("footer", "footer", if (reset) JsonNull else SiteJson.encodeToJsonElement(next.footer))
                apply(layout.copy(footer = next.footer))
            }
            if (reset || next.rail != layout.rail) {
                post("rail-order", "order", if (reset) JsonNull else SiteJson.encodeToJsonElement(next.rail))
                apply(layout.copy(rail = next.rail))
            }
            if (next.folders != layout.folders) {
                post("folders", "folders", SiteJson.encodeToJsonElement(next.folders))
                apply(layout.copy(folders = next.folders))
            }
        } finally { saving = false }
    }
}
