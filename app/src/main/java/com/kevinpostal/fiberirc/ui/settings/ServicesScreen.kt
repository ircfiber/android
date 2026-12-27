package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import com.kevinpostal.fiberirc.ui.actions.ServiceDialog
import com.kevinpostal.fiberirc.ui.actions.serviceInput
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private val coreNames = listOf("NickServ", "ChanServ", "BotServ", "MemoServ", "HostServ", "OperServ", "Global").associateBy { it.lowercase() }
private val allNames = coreNames + ("groupserv" to "GroupServ")

@Composable internal fun ServicesScreen(api: SiteApi, manager: IrcSessionManager?, account: Boolean, back: () -> Unit) {
    var rows by remember { mutableStateOf<List<NetworkInfo>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<NetworkInfo?>(null) }
    var managed by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        manager?.refreshNetworks()
        rows = api.networks().getOrNull()
        failed = rows == null
    }
    SettingsScaffold(if (account) "IRC account" else "Services", onBack = back) {
        if (account) settingsSection("managed", rows = listOf({
            SettingsRow("IRC Fiber account", subtitle = "Registration, password and held nicknames", onClick = { managed = true })
        }))
        if (failed) item { ServiceButton("Cannot load networks. Retry") { reload++ } }
        rows?.let { networks ->
            if (networks.isEmpty()) item { Text("Add a network to manage its services.") }
            else settingsSection("networks", header = "Choose network", rows = networks.map { info ->
                { SettingsRow(info.name, subtitle = if (account) "Account overview" else "Services connection · ${info.services?.provider ?: "unavailable"}",
                    onClick = { selected = info }) }
            })
        }
    }
    if (managed) ManagedAccount(api) { managed = false }
    selected?.let { info ->
        val client = manager?.client(info.id)
        val close = { selected = null; reload++; Unit }
        if (account && client != null) ServiceDialog(api, client, "account", onDismiss = close)
        else if (account) AlertDialog(onDismissRequest = close, title = { Text("Connect to ${info.name} first") }, confirmButton = { ServiceButton("Close", onClick = close) })
        else ServicesSetup(api, info, client, close)
    }
}

@Composable internal fun ServicesSetup(api: SiteApi, info: NetworkInfo, client: IrcClient?, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val session = remember(client) { client?.let { ServiceSession(api, it) } }
    DisposableEffect(session) { onDispose { session?.close() } }
    val base = info.services
    if (base == null) {
        AlertDialog(onDismissRequest = close, title = { Text("Services configuration unavailable") },
            text = { Text("Refresh the network list before editing ${info.name}.") },
            confirmButton = { ServiceButton("Close", onClick = close) })
        return
    }
    var provider by remember { mutableStateOf(base.provider) }
    var server by remember { mutableStateOf(base.server) }
    val names = if (provider == "atheme" || provider == "auto") allNames else coreNames
    val original = remember(base) { allNames.mapValues { (key, value) -> base.pins[key]?.nick ?: if (key == "groupserv") "" else value } }
    var nicks by remember { mutableStateOf(original) }
    var result by remember { mutableStateOf<ServiceView?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var choice by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<NetworkServices?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    val managed = info.systemManaged == true || info.host.equals("irc.ircfiber.com", true)
    val dirty = provider != base.provider || server != base.server || names.keys.any { nicks[it] != original[it] }
    fun draft(approval: Boolean): NetworkServices {
        val host = if (approval) choice else server.trim()
        val entries = buildMap {
            for ((key, default) in names) {
                val nick = nicks.getValue(key).trim()
                val old = base.pins[key]
                val candidate = result?.data?.obj("services")?.obj(key)
                when {
                    approval && key in selected && candidate != null -> put(key, ServicePin(candidate.str("nick"), candidate.str("ident"), candidate.str("host")))
                    old != null && old.nick == nick && host == base.server && provider == base.provider -> put(key, old)
                    nick.isNotEmpty() && (key == "groupserv" || nick != default) -> put(key, ServicePin(nick))
                }
            }
        }
        return NetworkServices(provider, host, entries)
    }
    fun save(configuration: NetworkServices) {
        if (busy || managed || review !== configuration) return
        val approval = !dirty
        review = null; busy = true
        scope.launch {
            try {
                val before = api.networks().getOrNull()?.singleOrNull { it.id == info.id }
                ensureServices(before != null && before.services == info.services && before.host == info.host && before.systemManaged != true,
                    "Stored services changed. Close and reopen to review.")
                if (approval) {
                    val source = result ?: throw ServiceFailure("Check services again.")
                    ensureServices(source.current())
                    val fresh = source.session.read(Inquiry.discover)
                    ensureServices(fresh.data == source.data && source.current(), "Service identity changed. Check again.")
                    source.consume()
                }
                val body = fields("services" to Json { encodeDefaults = true }.encodeToJsonElement(NetworkServices.serializer(), configuration))
                ensureServices(api.request("PUT", listOf("api", "networks", info.id), body = body).isSuccess,
                    "Save unconfirmed. Reload before trying again.")
                val after = api.networks().getOrNull()?.singleOrNull { it.id == info.id }
                ensureServices(after?.services == configuration, "Stored settings differ. Close and refresh.")
                client?.services = configuration
                saved = true
                status = "Saved and verified."
                if (approval && client != null) {
                    val verify = ServiceSession(api, client)
                    try {
                        val seen = verify.read(Inquiry.discover).data
                        ensureServices(selected.all { seen.obj("services").obj(it).str("pin") == "verified" }, "Saved. Live identity not yet verified. Check services again.")
                        status = "Identities saved and verified."
                    } finally { verify.close() }
                }
            } catch (e: ServiceFailure) { status = e.message.orEmpty(); result = null }
            finally { busy = false }
        }
    }
    val pending = review
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Services connection · ${info.name}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (status.isNotEmpty()) Text(status)
            if (busy) Text("Checking…")
            if (pending != null) {
                Text("Review ${pending.provider} · ${pending.server}")
                for ((key, pin) in pending.pins) Text("$key: ${pin.nick}!${pin.ident}@${pin.host}")
                for ((key, pin) in base.pins) if (pin.ident.isNotEmpty() && pending.pins[key] != pin) Text("Approval will be removed: $key")
            } else if (!saved && !busy) {
                if (managed) Text("Managed by IRC Fiber · ${base.provider} · ${base.server}")
                else {
                    PopUpRow("Provider", listOf("auto", "anope", "atheme", "disabled"), provider,
                        { when (it) { "auto" -> "Automatic"; "disabled" -> "Off"; else -> it.replaceFirstChar(Char::uppercase) } }) { provider = it; result = null }
                    OutlinedTextField(server, { server = it; result = null }, label = { Text("Services server") }, singleLine = true)
                }
                for ((key, label) in names) {
                    if (!managed) OutlinedTextField(nicks.getValue(key), { nicks = nicks + (key to it); result = null }, label = { Text(label) }, singleLine = true)
                    if (key == "groupserv" && provider == "auto") Text("Set a nickname to check for GroupServ on Atheme.")
                    base.trusted(key)?.let { Text("${it.nick}!${it.ident}@${it.host}") }
                }
                if (!managed && dirty) {
                    ServiceButton("Review changes") { review = draft(false) }
                    ServiceButton("Discard changes") {
                        provider = base.provider; server = base.server; nicks = original; result = null
                    }
                } else if (!managed && session != null && provider != "disabled") {
                    ServiceButton("Check services") {
                        busy = true; status = ""; selected = emptySet(); result = null
                        scope.launch {
                            try {
                                val check = session.read(Inquiry.discover)
                                ensureServices(check.data.str("provider") == provider && check.data.str("approvedServer") == server)
                                result = check; choice = server
                            } catch (e: ServiceFailure) { status = e.message.orEmpty() } finally { busy = false }
                        }
                    }
                    val candidates = result?.data?.obj("services")
                    if (candidates != null) {
                        for (host in candidates.values.filterIsInstance<JsonObject>().filter { it.flag("present") }.map { it.str("server") }.distinct()) {
                            if (host.isNotBlank()) ServiceButton(if (choice == host) "Selected: $host" else host) { choice = host; selected = emptySet() }
                        }
                        for ((key, _) in names) {
                            if (key == "groupserv" && provider == "auto" && nicks[key].isNullOrBlank()) continue
                            val row = candidates.obj(key)
                            val expected = nicks.getValue(key).ifBlank { names.getValue(key) }
                            val eligible = row.flag("present") && choice.isNotBlank() && row.str("server") == choice &&
                                row.str("nick").equals(expected, true) && row.str("ident").isNotBlank() && row.str("host").isNotBlank()
                            if (row.isNotEmpty()) ServiceButton("${if (key in selected) "Selected: " else ""}${row.str("nick")}!${row.str("ident")}@${row.str("host")} · ${row.str("pin")}", eligible) {
                                selected = if (key in selected) selected - key else selected + key
                            }
                        }
                        ServiceButton("Review approvals", selected.isNotEmpty()) { review = draft(true) }
                    }
                }
            }
        }
    }, confirmButton = { if (pending != null) ServiceButton("Confirm and save") { save(pending) } },
        dismissButton = { ServiceButton(if (pending == null) "Close" else "Cancel", !busy) { if (pending == null) close() else review = null } })
}

@Composable private fun ManagedAccount(api: SiteApi, close: () -> Unit) {
    var info by remember { mutableStateOf<JsonObject?>(null) }
    var status by remember { mutableStateOf("") }
    var release by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) { info = api.getJson("api/me/irc-account").getOrNull() as? JsonObject }
    fun post(path: String, body: JsonObject) {
        if (busy) return
        busy = true
        scope.launch {
            val response = api.postJson("api/me/$path", body)
            status = if (response.isSuccess) "Saved." else "Not confirmed. Check your credentials and refresh."
            busy = false; release = ""; reload++
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("IRC Fiber account") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(status)
            val current = info
            if (current == null) ServiceButton("Registration unavailable · Refresh") { reload++ }
            else if (current.str("status") != "ready") ServiceButton("Retry registration", !busy) { post("irc-account/retry", fields()) }
            else key(reload) {
                Text("${current.str("account")} · ${current.str("network")} · ${current.str("passwordMode")}")
                val hasSite = current.flag("hasSitePassword")
                val password = if (hasSite) serviceInput("Current website password", secret = true) else ""
                if (hasSite) ServiceButton("Use my IRC Fiber password", !busy && password.isNotEmpty()) {
                    post("irc-account/password", fields("mode" to "ircfiber", "currentPassword" to password))
                }
                val value = serviceInput("Custom password (8–50 bytes, no spaces)", secret = true)
                val repeat = serviceInput("Confirm password", secret = true)
                ServiceButton("Set custom password", !busy && (!hasSite || password.isNotEmpty()) && value == repeat &&
                    value.toByteArray().size in 8..50 && value.none { it.isWhitespace() || it.isISOControl() }) {
                    post("irc-account/password", fields("mode" to "custom", "password" to value, "currentPassword" to password))
                }
                for (entry in current.rows("heldNicks")) {
                    val name = entry.str("name")
                    if (release == name) ServiceButton("Confirm release of $name now", !busy) { post("previous-usernames/release", fields("name" to name)) }
                    else ServiceButton("Release $name now…", !busy) { release = name }
                }
            }
        }
    }, confirmButton = { ServiceButton("Close", !busy, close) })
}
