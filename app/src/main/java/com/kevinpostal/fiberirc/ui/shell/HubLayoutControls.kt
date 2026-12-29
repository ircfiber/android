package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.prefs.*
import com.kevinpostal.fiberirc.ui.management.ImageEditor
import java.util.UUID

private val labels = mapOf("home" to "Home", "dms" to "Friends & DMs", "activity" to "Activity",
    "agentbot" to "AgentBot",
    "settings" to "Account Settings", "voice" to "Voice rooms", "fund" to "Community fund")

@Composable
internal fun HubRail(controller: ShellController, router: HubRouter, footer: Boolean = false) {
    val prefs = controller.hub
    val layout = prefs.layout
    val columns = if ("footer" in prefs.folded) emptyList() else layout.footer
    val enabled = LocalAgentHome.current?.hub?.enabled == true
    val ids = (if (footer) columns else railGroups.flatMap(layout::ordered).filterNot { it in columns })
        .filterNot { it == "agentbot" && !enabled }
    if (ids.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        ids.forEach { id ->
            TextButton(onClick = {
                when (id) {
                    "home" -> { router.selectNetwork(""); controller.current?.let { controller.show(it.buffer, it.client); router.selectNetwork("") } }
                    "settings" -> controller.openSettings()
                    "fund" -> controller.hubPage = "fund"
                    "dms" -> router.select(HubTab.PEOPLE)
                    "voice" -> router.select(HubTab.VOICE)
                    "activity" -> router.select(HubTab.ACTIVITY)
                    "agentbot" -> router.select(HubTab.AGENTBOT)
                }
            }) { Text(labels[id] ?: id) }
        }
    }
}

@Composable
internal fun HubDialog(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = body)
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}

@Composable
internal fun LayoutControls(controller: ShellController) {
    val prefs = controller.hub
    val layout = prefs.layout
    val folders = layout.folders
    fun save(next: List<HubFolder>) = controller.saveHub(layout.copy(folders = next.filter { it.networkIds.isNotEmpty() }))
    if (controller.hubPage == "layout") HubDialog("Hub layout", { controller.hubPage = null }) {
        for ((key, name) in listOf("footer" to "Sidebar footer", "unread" to "Unread section")) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(key !in prefs.folded, { prefs.toggle(key) }); Text(name)
            }
        }
        if (layout.footer.size >= 4) Text("Footer full. Move a control to the rail first.")
        if (prefs.saving) LinearProgressIndicator()
        for ((index, ids) in (listOf(layout.footer) + railGroups.map { layout.ordered(it) - layout.footer.toSet() }).withIndex()) {
            val footer = index == 0
            Text(listOf("Footer", "Hub rail · navigation", "Hub rail · utilities")[index], style = MaterialTheme.typography.titleSmall)
            ids.forEachIndexed { position, id ->
                Text(labels[id] ?: id)
                fun move(delta: Int) {
                    val other = ids[position + delta]
                    val order = (if (footer) layout.footer else railGroups.flatMap(layout::ordered)).map {
                        when (it) { id -> other; other -> id; else -> it }
                    }
                    controller.saveHub(if (footer) layout.copy(footer = order) else layout.copy(rail = order))
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { move(-1) }, enabled = !prefs.saving && position > 0) { Text(if (footer) "Left" else "Up") }
                    TextButton(onClick = { move(1) }, enabled = !prefs.saving && position < ids.lastIndex) { Text(if (footer) "Right" else "Down") }
                    TextButton(enabled = !prefs.saving && (footer || layout.footer.size < 4), onClick = {
                        controller.saveHub(layout.copy(footer = if (footer) layout.footer - id else layout.footer + id))
                    }) { Text(if (footer) "Move to rail" else "Move to footer") }
                }
            }
        }
        val defaults = HubLayout(folders = folders)
        TextButton(enabled = !prefs.saving && layout != defaults, onClick = { controller.saveHub(defaults, true) }) { Text("Reset hub layout") }
    }
    val c = controller.manageServer ?: return
    val id = c.settings.networkId
    val folder = folders.firstOrNull { id in it.networkIds }
    var name by remember(c, folder) { mutableStateOf(folder?.name.orEmpty()) }
    var icon by remember(c) { mutableStateOf(false) }
    fun close() { controller.manageServer = null }
    if (icon) {
        ImageEditor(controller.api, id, "Change icon", { icon = false }) { controller.networksChanged(); close() }
        return
    }
    HubDialog(c.settings.networkName, ::close) {
        val scope = rememberCoroutineScope()
        fun move(target: HubFolder?) {
            val rest = folders.map { it.copy(networkIds = it.networkIds - id) }
            save(if (target == null) rest else rest.filterNot { it.id == target.id } + target.copy(networkIds = (target.networkIds + id).distinct()))
            close()
        }
        TextButton(onClick = { controller.toggleCollapsed(c); close() }) { Text("Expand or collapse server") }
        TextButton(onClick = { controller.reorderConnections(); close() }) { Text("Reorder connections") }
        TextButton(onClick = { icon = true }) { Text("Change icon…") }
        TextButton(onClick = { scope.launch {
            controller.api.deletePath(listOf("api", "networks", id, "icon")).fold({ controller.networksChanged() }, { controller.showError("Couldn't remove icon", it) })
            close()
        } }) { Text("Remove icon") }
        OutlinedTextField(name, { name = it.take(64) }, label = { Text("Folder name") }, singleLine = true)
        TextButton(onClick = { move(HubFolder(UUID.randomUUID().toString(), name.trim(), listOf(id))) }, enabled = name.isNotBlank() && !prefs.saving) { Text("Move to new folder") }
        for (other in folders - listOfNotNull(folder).toSet()) TextButton(onClick = { move(other) }, enabled = !prefs.saving) { Text("Move to ${other.name.ifBlank { "Folder" }}") }
        if (folder != null) {
            TextButton(enabled = name.isNotBlank() && !prefs.saving, onClick = { save(folders.map { if (it == folder) it.copy(name = name.trim()) else it }); close() }) { Text("Rename folder") }
            TextButton(enabled = !prefs.saving, onClick = { move(null) }) { Text("Remove from folder") }
            TextButton(enabled = !prefs.saving, onClick = { save(folders - folder); close() }) { Text("Ungroup servers") }
            TextButton(onClick = {
                controller.clients.filter { it.settings.networkId in folder.networkIds }.forEach { cl -> cl.buffers.forEach { cl.markRead(it) } }
                controller.updateMenuState(); close()
            }) { Text("Mark folder as read") }
        }
    }
}
