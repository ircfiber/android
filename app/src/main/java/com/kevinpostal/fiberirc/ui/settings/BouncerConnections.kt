package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import com.kevinpostal.fiberirc.ui.actions.serviceInput
import kotlinx.coroutines.launch

internal fun setupRecipe(b: Bouncer, app: String, network: BouncerNetwork, device: String, password: String): String {
    val account = b.username + if (device.isBlank()) "" else "@$device"
    val login = "$account/${network.slug}"
    val endpoint = "${b.host}/${b.port}"
    val tls = if (b.tls) "TLS on" else "TLS off"
    val server = "ircfiber-${network.slug}"
    return when (app) {
        "mIRC" -> "/server -u ${b.host} ${if (b.tls) "+" else ""}${b.port} $login:$password"
        "HexChat" -> "IRC Fiber (${network.name})\nServer: $endpoint\n$tls\nLogin method: Server password\nPassword: $login:$password"
        "WeeChat" -> "/server add $server $endpoint ${if (b.tls) "-tls" else "-notls"} -password=$login:$password\n/connect $server"
        "irssi" -> "/connect ${if (b.tls) "-tls " else ""}${b.host} ${b.port} $login:$password"
        "Halloy" -> "[servers.ircfiber]\nserver = \"${b.host}\"\nport = ${b.port}\nuse_tls = ${b.tls}\nnickname = \"${b.username}\"\npassword = \"$account:$password\""
        else -> "Server: ${b.host}\nPort: ${b.port}\n$tls\nUsername: ${if (app == "Generic") login else account}\nPassword: $password"
    }
}

@Composable internal fun BouncerSetup(b: Bouncer) {
    val context = LocalContext.current
    var app by remember { mutableStateOf("Generic") }
    var device by remember { mutableStateOf("") }
    var network by remember(b.networks) { mutableStateOf(b.networks.firstOrNull()) }
    var reveal by remember { mutableStateOf(false) }
    Column(Modifier.padding(12.dp)) {
        PopUpRow("Client", listOf("Generic", "mIRC", "HexChat", "WeeChat", "irssi", "Halloy", "Goguma", "senpai", "gamja"), app, { it }) { app = it; reveal = false }
        val net = network ?: return@Column
        val single = app in listOf("Generic", "mIRC", "HexChat", "WeeChat", "irssi")
        if (single) PopUpRow("Network", b.networks, net, { it.name }) { network = it }
        OutlinedTextField(device, { if (it.matches(Regex("[a-zA-Z0-9_.:-]{0,64}"))) device = it }, label = { Text("Device name (optional)") }, singleLine = true)
        val password = b.password
        if (password.isNullOrBlank()) Text("Generate a dedicated password above to copy setup.") else {
            val setup = setupRecipe(b, app, net, device, password)
            Text(if (reveal) setup else setupRecipe(b, app, net, device, "••••••••"))
            ServiceButton(if (reveal) "Hide" else "Reveal") { reveal = !reveal }
            ServiceButton("Copy setup") { copySensitive(context, "$app setup", setup) }
            val identity = b.username + (if (device.isNotBlank()) "@$device" else "") + (if (single) "/${net.slug}" else "")
            for ((label, value) in mapOf("server" to b.host, "port" to b.port.toString(), "username" to identity, "password" to password))
                ServiceButton("Copy $label") { copySensitive(context, label, value) }
        }
    }
}

@Composable internal fun BouncerIdentity(api: SiteApi, manager: IrcSessionManager?, b: Bouncer, network: BouncerNetwork, refresh: suspend () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var edit by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var reconnect by remember { mutableStateOf(false) }
    val login = connectionIdentity(b.username, network.slug)
    Column(Modifier.padding(12.dp)) {
        ServiceButton("Copy login: $login") { copySensitive(context, network.name, login) }
        if (network.managed) Text("Identity managed by IRC Fiber.") else ServiceButton(if (edit) "Cancel edit" else "Edit identity") { edit = !edit }
        if (edit) {
            val nick = serviceInput("Nickname", network.nick)
            val ident = serviceInput("Ident", network.ident)
            val real = serviceInput("Real name", network.realName)
            ServiceButton("Save identity", !busy && IrcClient.isValidNick(nick)) {
                if (busy) return@ServiceButton
                busy = true
                scope.launch {
                    val fields = fields("nick" to nick, "ident" to ident, "realName" to real)
                    api.request("PATCH", listOf("api", "networks", network.id), body = fields).fold({
                        val switched = nick == network.nick || manager?.client(network.id)?.switchNickname(nick) == true
                        status = if (switched) "Saved." else "Saved. Reconnect to apply nickname."
                        reconnect = !switched || ident != network.ident || real != network.realName
                        edit = false; refresh(); manager?.refreshNetworks()
                    }, { status = "Save not confirmed. Refresh before trying again." })
                    busy = false
                }
            }
        }
        if (reconnect) ServiceButton("Reconnect now", !busy) {
            busy = true
            scope.launch {
                api.reconnectNetwork(network.id).fold({ reconnect = false; status = "Reconnect requested." }, { status = "Reconnect not confirmed." })
                busy = false
            }
        }
        for (channel in network.detached) ServiceButton("Reattach $channel", !busy) {
            busy = true
            scope.launch {
                api.postJson("api/me/buffer-prefs", fields("network" to network.id, "channel" to channel, "prefs" to fields("bncDetached" to false)))
                    .fold({ status = "$channel attached."; refresh() }, { status = "Could not reattach $channel." })
                busy = false
            }
        }
        if (status.isNotBlank()) Text(status)
    }
}
