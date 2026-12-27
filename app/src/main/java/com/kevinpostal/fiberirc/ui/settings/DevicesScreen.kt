package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.Instant

@Serializable
private class Devices(val devices: List<MeDevice>, val now: Long)

@Serializable
private class DeviceEvent(val kind: String, val atMs: Long, val ip: String = "", val ua: String = "",
                          val via: String = "", val actor: String = "", val detail: String = "")
@Serializable
private class Events(val events: List<DeviceEvent>)

@Composable
internal fun DevicesScreen(api: SiteApi, refreshCurrent: (Me) -> Unit, onBack: () -> Unit) {
    val path = remember { listOf("api", "me", "devices") }
    val scope = rememberCoroutineScope()
    val errors = rememberAlertState()
    var devices by remember { mutableStateOf<Devices?>(null) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var history by remember { mutableStateOf<Pair<String, List<DeviceEvent>>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Confirmation?>(null) }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { errors.show("Devices", e) }
            finally { busy = false }
        }
    }
    suspend fun load() {
        val result = api.getJson(path).decodeAs(Devices.serializer()).getOrThrow()
        check(result.devices.all { it.ref.isNotBlank() } && result.devices.distinctBy { it.ref }.size == result.devices.size)
        devices = result
        history = null
    }
    fun update(d: MeDevice, rename: String?) = run {
        val result = api.request("POST", path + d.ref + if (rename == null) "reset" else "rename",
            body = rename?.let { buildJsonObject { put("name", it) } }).decodeAs(MeDevice.serializer()).getOrThrow()
        check(result.ref == d.ref)
        editing = null
        note = if (rename == null) "Device reset to defaults." else "Device name saved."
        if (d.current && rename == null) refreshCurrent(api.me().getOrThrow())
        load()
    }
    LaunchedEffect(api) { run { load() } }
    SettingsScaffold("Devices", onBack, refreshing = busy, onRefresh = { run { load() } }) {
        item { TextButton(onClick = { run { load() } }, enabled = !busy) { Text("Refresh devices") } }
        note?.let { item { Text(it) } }
        val result = devices ?: return@SettingsScaffold
        if (result.devices.isEmpty()) item { Text("No registered devices.") }
        for (d in result.devices) {
            val title = d.name.ifBlank { d.autoName.ifBlank { d.model.ifBlank { d.kind } } }
            item(key = d.ref) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(if (d.current) "$title · This device" else title)
                    Text(listOf(d.kind, d.model, d.osVersion, d.appVersion, d.lastIp).filter { it.isNotBlank() }.joinToString(" · "))
                    if (d.lastSeenAt > 0) Text("Last seen ${Instant.ofEpochMilli(d.lastSeenAt)}")
                    if (d.createdAt > 0) Text("First seen ${Instant.ofEpochMilli(d.createdAt)}")
                    if (d.updatedAt > 0) Text("Settings updated ${Instant.ofEpochMilli(d.updatedAt)}")
                    Text("Push: ${pushStatus(d.push)}")
                    d.bouncer?.let { b -> Text((if (b.online) "Online" else "Offline") + " · " +
                        b.networks.joinToString { it.networkName.ifBlank { it.networkId } + " (#${it.cursor})" }) }
                    if (editing == d.ref) {
                        OutlinedTextField(draft, { if (it.length <= 64 && it.none(Char::isISOControl)) draft = it },
                            label = { Text("Name (empty for automatic)") }, singleLine = true, enabled = !busy)
                        Row {
                            TextButton(onClick = { update(d, draft.trim()) }, enabled = !busy) { Text("Save") }
                            TextButton(onClick = { editing = null }, enabled = !busy) { Text("Cancel") }
                        }
                    }
                    val shown = history?.first == d.ref
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(enabled = !busy, onClick = { editing = d.ref; draft = d.name }) { Text("Rename") }
                        TextButton(enabled = !busy, onClick = { confirm = Confirmation("Reset $title to defaults?",
                            "This replaces this device’s settings with the defaults for new devices.", "Reset") { update(d, null) } }) { Text("Reset to defaults") }
                        TextButton(enabled = !busy, onClick = {
                            if (shown) history = null else run {
                                history = d.ref to api.getJson(path + d.ref + "events").decodeAs(Events.serializer()).getOrThrow().events
                            }
                        }) { Text(if (shown) "Hide history" else "History") }
                        TextButton(enabled = !busy, onClick = {
                            confirm = Confirmation("Remove $title?", "Forget its settings and stop its push notifications. This does not sign it out.", "Remove") {
                                run {
                                    val removed = api.request("DELETE", path + d.ref).getOrThrow().jsonObject
                                    check(removed["removed"] == JsonPrimitive(true)) { "This device was not removed." }
                                    note = if (d.current) "Removed this profile. This device may register again on its next request."
                                        else "Device removed. Push registrations removed: ${removed["pushDevicesRemoved"] ?: 0}."
                                    editing = null
                                    if (d.current) refreshCurrent(api.me().getOrThrow())
                                    load()
                                }
                            }
                        }) { Text("Remove") }
                    }
                    if (shown) {
                        val events = history?.second.orEmpty()
                        if (events.isEmpty()) Text("No recorded activity.")
                        events.forEach { e -> Text(listOf(Instant.ofEpochMilli(e.atMs).toString(), e.kind, e.ip, e.ua, e.via, e.actor, e.detail)
                            .filter { it.isNotBlank() }.joinToString(" · "), Modifier.padding(vertical = 6.dp)) }
                    }
                }
            }
        }
    }
    ConfirmDialog(confirm) { confirm = null }
    ErrorDialog(errors)
}
