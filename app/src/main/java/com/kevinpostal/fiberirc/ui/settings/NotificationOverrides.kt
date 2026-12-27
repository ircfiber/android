package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.BufferPrefValue
import com.kevinpostal.fiberirc.data.api.NetworkInfo
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.ui.theme.Grid

internal data class NotificationOverride(val network: String, val networkName: String, val buffer: String?, val level: String) {
    val label get() = buffer ?: networkName
}

internal fun notificationOverrides(names: Map<String, String>, defaults: Map<String, String>, buffers: Map<String, Map<String, BufferPrefValue>>) = buildList {
    for ((id, value) in defaults) add(NotificationOverride(id, names[id] ?: id, null, value))
    for ((key, prefs) in buffers) {
        val i = key.indexOf(':')
        if (i < 1 || i == key.lastIndex || "mute" !in prefs && "notifyAll" !in prefs) continue
        val id = key.take(i)
        val chat = key.substring(i + 1)
        if (chat == "_server") continue
        val level = when {
            prefs["mute"]?.bool == true -> "muted"
            prefs["notifyAll"]?.bool == true -> "all"
            else -> "mentions"
        }
        add(NotificationOverride(id, names[id] ?: id, chat, level))
    }
}.sortedWith(compareBy<NotificationOverride> { it.buffer != null }.thenBy { it.label.lowercase() })

@Composable
internal fun NotificationOverrides(networks: List<NetworkInfo>, defaults: Map<String, String>, store: BufferPrefsStore,
                                  busy: Boolean, reset: (List<NotificationOverride>) -> Unit) {
    val prefs by store.values.collectAsState()
    val all = remember(networks, defaults, prefs) { notificationOverrides(networks.associate { it.id to it.name }, defaults, prefs) }
    var query by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Confirmation?>(null) }
    val visible = remember(all, query) { all.filter { it.label.contains(query.trim(), true) || it.networkName.contains(query.trim(), true) } }
    Column {
        OutlinedTextField(query, { query = it }, label = { Text("Filter by channel or network") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 8.dp))
        if (visible.isEmpty()) SettingsRow(if (all.isEmpty()) "No overrides" else "No matching overrides")
        for (entry in visible) {
            val level = when (entry.level) { "muted" -> "Muted"; "all" -> "All messages"; else -> "Mentions only" }
            SettingsRow(entry.label, subtitle = "${if (entry.buffer == null) "Network" else entry.networkName} · $level",
                value = "Reset", onClick = if (busy) null else ({ reset(listOf(entry)) }))
        }
        if (all.isNotEmpty()) SettingsRow("Reset all", onClick = if (busy) null else ({
            confirm = Confirmation("Reset all overrides?", "All ${all.size} channel and network overrides will be reset, including hidden results.", "Reset all") { reset(all) }
        }))
    }
    ConfirmDialog(confirm) { confirm = null }
}
