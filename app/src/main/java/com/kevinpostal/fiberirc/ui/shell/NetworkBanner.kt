package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.ui.actions.*
import com.kevinpostal.fiberirc.ui.management.ImageEditor
import com.kevinpostal.fiberirc.ui.settings.ServicesSetup
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun NetworkBanner(controller: ShellController, shown: ShownBuffer) {
    val client = shown.client
    val buffer = shown.buffer
    val id = client.settings.networkId
    if (id.isBlank()) return
    controller.manager.revision.collectAsState().value
    val info = controller.manager.networkInfos.collectAsState().value.firstOrNull { it.id == id } ?: return
    val api = controller.api
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val close = { dialog = "" }
    val refusal = client.lastJoinRefusal(buffer)
    val server = buffer.kind == IrcBufferKind.SERVER
    val memo = buffer.kind == IrcBufferKind.QUERY && client.services?.trusted("memoserv")?.nick.equals(buffer.name, true)
    val preferred = info.nick.orEmpty()
    var keep by remember(client, client.connectionEpoch) { mutableStateOf(client.keptNicknameEpoch == client.connectionEpoch) }
    val mismatch = !keep && info.connected == true && client.upstreamConnected && client.connectionEpoch > 0 &&
        preferred.isNotEmpty() && !preferred.equals(client.nick, true)
    val pin = client.services?.trusted("nickserv")
    val prompt = if (pin != null) client.buffer(pin.nick)?.lines?.lastOrNull()?.takeIf {
        it.sender.equals(pin.nick, true) && it.senderMask.equals("${pin.ident}@${pin.host}", true) &&
            it.text.contains("identify", true) && it.time.toEpochMilli() >= client.connectionEpoch
    } else null
    var remaining by remember(prompt) { mutableLongStateOf(0L) }
    LaunchedEffect(prompt) {
        if (prompt != null) {
            val seconds = Regex("(\\d+) seconds?", RegexOption.IGNORE_CASE).find(prompt.text)?.groupValues?.get(1)?.toLongOrNull()
            if (seconds == null || seconds !in 1..3600) return@LaunchedEffect
            val expires = prompt.time.toEpochMilli() + seconds * 1000
            while (true) {
                remaining = (expires - System.currentTimeMillis()) / 1000
                if (remaining <= 0) break
                delay(1000)
            }
        }
    }
    if (message.isNotEmpty()) ServiceButton("$message · Dismiss") { message = "" }
    LazyRow {
        if (server) {
            item { ServiceButton("${info.status.orEmpty()} · Server log") { dialog = "log" } }
            item { ServiceButton("Edit…") { controller.editConnection(client) } }
            item { ServiceButton(if (info.connected == true) "Reconnect" else "Retry") { controller.reconnectNetwork(client) } }
            if (controller.canDisconnect(client) && (info.connected == true || info.status in listOf("connecting", "retrying")))
                item { ServiceButton(if (info.connected == true) "Disconnect" else "Stop retrying") { controller.disconnectNetwork(client) } }
            item { ServiceButton("Identify nickname…") { dialog = "account" } }
            item { ServiceButton("Services…") { dialog = "setup" } }
        }
        if (memo) item { ServiceButton("Open MemoServ inbox") { dialog = "memos" } }
        if (refusal != null) {
            item { Text(when (refusal) { "473" -> "Invite only"; "474" -> "Banned"; "475" -> "Key required"; "471" -> "Channel full"; else -> "Join refused" }) }
            item { ServiceButton(if (refusal == "475") "Enter key" else "Retry") {
                if (refusal == "475") dialog = "key" else controller.join(client, buffer.name, "")
            } }
            if (refusal in setOf("473", "474", "475") && client.services?.trusted("chanserv") != null) item {
                ServiceButton("Ask ChanServ to let me in") { dialog = "assist" }
            }
            item { ServiceButton("Dismiss") { client.partBuffer(buffer); message = "Automatic rejoin disabled" } }
        }
        if (remaining > 0) item { ServiceButton("NickServ · sign in ($remaining s) or change nick") { dialog = "account" } }
        if (mismatch) {
            item { ServiceButton("Reclaim $preferred") { dialog = "account" } }
            item { ServiceButton("Keep ${client.nick}") { client.keptNicknameEpoch = client.connectionEpoch; keep = true } }
        }
        if (info.failType.orEmpty().contains("sasl", true) || info.disconnectReason.orEmpty().contains("sasl", true)) item {
            ServiceButton("Fix SASL · ${info.disconnectReason.orEmpty()}") { controller.editConnection(client) }
        }
    }
    when (dialog) {
        "" -> Unit
        "setup" -> ServicesSetup(api, info, client) { close(); controller.syncNetworks() }
        "icon" -> ImageEditor(api, id, "Change server icon", close) { close(); controller.syncNetworks() }
        "key" -> AlertDialog(onDismissRequest = close, title = { Text("Join ${buffer.name}") }, text = {
            Column {
                val key = serviceInput("Channel key", secret = true)
                ServiceButton("Join", key.isNotBlank() && key.none(Char::isWhitespace)) { close(); controller.join(client, buffer.name, key) }
            }
        }, confirmButton = { ServiceButton("Cancel", onClick = close) })
        "clear" -> AlertDialog(onDismissRequest = close, title = { Text("Clear the server backlog?") }, confirmButton = {
            ServiceButton("Clear") {
                close(); scope.launch {
                    try { client.clearBacklog(api, buffer) }
                    catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; controller.showError("Backlog not cleared", e) }
                }
            }
        }, dismissButton = { ServiceButton("Cancel", onClick = close) })
        "log" -> {
            var staff by remember { mutableStateOf(false) }
            LaunchedEffect(id, client.connectionEpoch) {
                val session = ServiceSession(api, client)
                try {
                    for (request in listOf(Inquiry.operStats, Inquiry.akillList, Inquiry.hostWaiting, Inquiry.globalQueue)) {
                        if (client.services?.trusted(request.pin) == null) continue
                        val result = try { session.read(request) } catch (_: ServiceFailure) { continue }
                        val allowed = result.response.obj("capabilities").any { (key, value) ->
                            key in setOf("operStats", "akillList", "akillView", "akillAdd", "akillRemove", "hostWaiting", "hostActivate", "hostReject", "globalQueue", "globalSend") &&
                                (value as? kotlinx.serialization.json.JsonObject)?.str("state") == "allowed"
                        }
                        if (allowed && result.current()) {
                            staff = true; while (result.current()) delay(500); staff = false; break
                        }
                    }
                } finally { session.close() }
            }
            AlertDialog(onDismissRequest = close, title = { Text(info.name) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("${info.host}:${info.port} · TLS ${info.tls}\n${info.status.orEmpty()} ${info.disconnectReason.orEmpty()}")
                    ServiceButton("Join a channel…") { close(); controller.promptJoinChannel(client) }
                    ServiceButton("Channel list…") { close(); controller.navigation.browseChannels(client) }
                    if (staff) ServiceButton("Operator tools") { dialog = "operator" }
                    ServiceButton("Change icon") { dialog = "icon" }
                    if (!info.iconUrl.isNullOrBlank()) ServiceButton("Remove icon") {
                        close(); scope.launch {
                            api.deletePath(listOf("api", "networks", id, "icon")).fold({ controller.syncNetworks() }, { message = "Icon removal not confirmed" })
                        }
                    }
                    ServiceButton("Log preferences & notifications") { close(); controller.navigation.displayOptions(client, buffer) }
                    ServiceButton("Clear backlog…") { dialog = "clear" }
                    if (controller.canDisconnect(client)) ServiceButton("Delete network…") { close(); controller.confirmDeleteNetwork(client) }
                    var grouped by remember { mutableStateOf(true) }
                    LaunchedEffect(id) { grouped = api.me().getOrNull()?.bufferPrefs?.get("$id:_server")?.get("collapseDisconnects")?.bool ?: true }
                    ServiceButton("Group repeated disconnects: ${if (grouped) "on" else "off"}") {
                        val next = !grouped
                        scope.launch {
                            api.postJson("api/me/buffer-prefs", fields("network" to id, "channel" to "_server", "prefs" to fields("collapseDisconnects" to next)))
                                .fold({ grouped = next }, { message = "Preference not saved" })
                        }
                    }
                    val lines = client.serverBuffer.lines
                    for (category in listOf("ISUPPORT", "MOTD", "Notices", "Failed attempts")) {
                        var expanded by remember { mutableStateOf(false) }
                        ServiceButton(category) { expanded = !expanded }
                        if (expanded) {
                            if (category == "ISUPPORT") for ((key, value) in client.isupport) Text("$key: $value")
                            else {
                                val events = lines.filter { line -> when (category) {
                                    "MOTD" -> line.serverLogTag == "motd"
                                    "Notices" -> line.kind == IrcLineKind.NOTICE
                                    else -> line.kind == IrcLineKind.ERROR || line.text.contains("disconnect", true) || line.text.contains("failed", true)
                                } }
                                if (grouped && category == "Failed attempts") for ((text, count) in events.groupingBy { it.text }.eachCount()) Text("$count × $text")
                                else for (line in events) Text("${line.time} · ${line.text}")
                            }
                        }
                    }
                }
            }, confirmButton = { ServiceButton("Done", onClick = close) })
        }
        else -> ServiceDialog(api, client, dialog, if (dialog == "assist") buffer else null, onDismiss = close)
    }
}
