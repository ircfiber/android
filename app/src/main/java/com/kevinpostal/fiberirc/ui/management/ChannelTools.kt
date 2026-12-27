package com.kevinpostal.fiberirc.ui.management

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import com.kevinpostal.fiberirc.ui.actions.serviceInput
import kotlinx.coroutines.delay

@Composable internal fun ChannelTools(api: SiteApi, client: IrcClient, buffer: IrcBuffer, close: () -> Unit) {
    var status by remember { mutableStateOf("") }
    var modes by remember { mutableStateOf(buffer.channelModes) }
    var pending by remember { mutableStateOf<Char?>(null) }
    var rename by remember { mutableStateOf(false) }
    var avatar by remember { mutableStateOf(false) }
    val epoch = remember { client.connectionEpoch }
    val name = remember { buffer.name }
    fun current() = client.channelOperator(buffer) && buffer.name == name && client.connectionEpoch == epoch
    val supported = client.isupport["CHANMODES"].orEmpty().replace(",", "")
    LaunchedEffect(pending) {
        val mode = pending ?: return@LaunchedEffect
        repeat(40) {
            delay(250)
            if (current() && (mode in modes) != (mode in buffer.channelModes)) {
                modes = buffer.channelModes; pending = null; status = "Mode change confirmed."; return@LaunchedEffect
            }
        }
        pending = null; modes = buffer.channelModes; status = "Not confirmed. Check current modes before retrying."
        client.refreshChannelModes(buffer)
    }
    if (avatar) {
        ImageEditor(api, null, "Channel avatar", onClose = { avatar = false }) { url ->
            status = if (current() && client.setChannelMetadata(buffer, "avatar", url)) "Avatar submitted; check the channel for confirmation." else "Channel or permissions changed."
            avatar = false
        }
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text("Edit $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (status.isNotBlank()) Text(status)
            Text("Live modes: +$modes")
            for ((mode, label) in mapOf('t' to "Topic lock", 'n' to "No external messages", 'i' to "Invite only", 'm' to "Moderated",
                'p' to "Private", 's' to "Secret", 'k' to "Channel key", 'l' to "Member limit")) {
                if (mode !in supported) continue
                val add = mode !in modes
                val argument = when {
                    mode == 'k' -> serviceInput(if (add) "New key" else "Current key", secret = true)
                    mode == 'l' && add -> serviceInput("New limit")
                    else -> null
                }
                val ready = argument == null || argument.isNotBlank() && argument.none { it.isWhitespace() || it.isISOControl() } &&
                    (mode != 'l' || (argument.toIntOrNull() ?: 0) > 0)
                ServiceButton("${if (add) "Enable" else "Disable"} $label ($mode)", pending == null && ready) {
                    if (!current() || modes != buffer.channelModes) { status = "Channel or modes changed. Reopen the editor."; return@ServiceButton }
                    pending = mode; status = "Waiting for server echo…"
                    client.setMode((if (add) "+" else "-") + mode, listOfNotNull(argument), buffer)
                }
            }
            if (client.supportsCommand("draft/metadata-2")) {
                val display = serviceInput("Display name (blank clears)")
                ServiceButton("Save display name") {
                    status = if (current() && client.setChannelMetadata(buffer, "display-name", display.trim())) "Name submitted." else "Cannot change display name."
                }
                ServiceButton("Change avatar") { avatar = true }
                ServiceButton("Remove avatar") {
                    status = if (current() && client.setChannelMetadata(buffer, "avatar", "")) "Removal submitted." else "Cannot remove avatar."
                }
            }
            if (client.supportsCommand("draft/channel-rename")) {
                val destination = serviceInput("New channel name", name)
                val reason = serviceInput("Reason (optional)")
                LaunchedEffect(destination, reason) { rename = false }
                ServiceButton(if (rename) "Move everyone to $destination" else "Rename channel…", destination != name) {
                    if (!rename) rename = true else {
                        rename = false
                        if (current() && client.renameChannel(name, destination, reason)) close()
                        else status = "Check name, length, prefix and channel permissions."
                    }
                }
            }
        }
    }, confirmButton = { ServiceButton("Done", onClick = close) })
}
