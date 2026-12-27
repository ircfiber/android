package com.kevinpostal.fiberirc.ui.management

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.net.URI

internal fun NetworkForm.normalized(): NetworkForm {
    val raw = host.trim()
    val scheme = raw.substringBefore("://", "").lowercase()
    if (scheme !in listOf("irc", "ircs", "")) return this
    val parsed = runCatching { URI(if (scheme.isEmpty()) "irc://$raw" else raw) }.getOrNull() ?: return this
    val server = parsed.host?.removeSurrounding("[", "]") ?: return this
    val route = parsed.path.orEmpty().trim('/').ifEmpty { parsed.fragment.orEmpty() }
    return copy(host = server, tls = if (scheme.isEmpty()) tls else scheme == "ircs",
        port = when { parsed.port >= 0 -> parsed.port.toString(); scheme == "irc" -> "6667"; scheme == "ircs" -> "6697"; else -> port },
        autoJoin = if (route.isNotEmpty() && autoJoin.isBlank()) route else autoJoin)
}

@Composable internal fun NetworkCatalog(api: SiteApi, managed: NetworkInfo?, username: String, draft: NetworkForm,
                                        update: (NetworkForm) -> Unit, connectFiber: () -> Unit) {
    var presets by remember { mutableStateOf<List<JsonObject>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(api) {
        val result = api.getJson("api/network-presets").getOrNull() as? JsonObject
        failed = result == null
        presets = result?.rows("presets")?.filterNot { it.str("host").trimEnd('.').equals("irc.irccloud.com", true) }.orEmpty()
    }
    Column(Modifier.padding(16.dp)) {
        ServiceButton(if (managed?.connected == true) "Open IRC Fiber" else "Connect IRC Fiber", onClick = connectFiber)
        OutlinedTextField(query, { query = it }, label = { Text("Find network, host or channel") }, singleLine = true)
        if (failed) Text("Catalog unavailable. You can still add a custom server.")
        val matches = presets.orEmpty().filter { preset ->
            listOf("name", "host", "description").any { preset.str(it).contains(query, true) } || preset.strings("channels").any { it.contains(query, true) }
        }
        for (row in if (expanded) matches else matches.take(5)) {
            val server = row.str("host")
            ServiceButton("${row.str("name")} · $server") {
                update(NetworkForm(name = row.str("name"), host = server, port = row["port"].toString(), tls = row.str("tls") != "disabled",
                    storedTLS = row.str("tls"), nick = draft.nick.ifBlank { username }, autoJoin = row.strings("channels").joinToString(", ")))
            }
        }
        if (matches.size > 5) ServiceButton(if (expanded) "Show fewer" else "Show all networks") { expanded = !expanded }
        for (room in presets?.firstOrNull { it.str("host") == draft.host }?.strings("channels").orEmpty()) {
            val selected = NetworkForm.channels(draft.autoJoin)
            ServiceButton(if (room in selected) "Remove $room" else "Start in $room") {
                update(draft.copy(autoJoin = (if (room in selected) selected - room else selected + room).joinToString(", ")))
            }
        }
        ServiceButton("Add a custom server") { update(NetworkForm(nick = draft.nick.ifBlank { username })) }
    }
}

@Composable internal fun NetworkRouting(api: SiteApi, network: NetworkInfo?, form: NetworkForm, locked: Boolean, change: (JsonObject) -> Unit) {
    val host = form.normalized().host
    var context by remember(host) { mutableStateOf<JsonObject?>(null) }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(16.dp)) {
        ServiceButton("Connection routing") { expanded = !expanded }
        if (!expanded) return@Column
        LaunchedEffect(host) {
            delay(350)
            context = api.getJson("api/egress", buildMap { if (host.isNotBlank()) put("host", host); network?.let { put("networkId", it.id) } }).getOrNull() as? JsonObject
        }
        val policy = context
        if (policy == null) { Text("Routing policy unavailable. Existing settings will not change."); return@Column }
        val observed = policy.obj("routingStatus")
        if (observed.flag("authoritative")) Text("${policy.str("serverId")} · ${observed.str("activeRoute")} · ${observed.str("localIp")} → ${observed.str("peerIp")}\n" +
            "${observed.str("activeEgressLabel")} ${observed.str("activeEgressLocation")} ${observed.str("routingFallbackReason")}")
        if (locked || policy.flag("firstPartyDirectOnly")) { Text("IRC Fiber uses a direct connection."); return@Column }
        val routes = linkedMapOf("ipv6" to "Native IPv6", "mullvad" to "Mullvad", "nordvpn" to "NordVPN", "direct" to "Shared server IP", "digitalocean" to "DigitalOcean (last resort)")
        val saved = form.routing
        val inherit = saved == null || saved["order"] == JsonNull
        val order = if (inherit) policy.strings("defaultOrder") else saved?.strings("order").orEmpty()
        val preferred = saved?.str("preferredExit").orEmpty()
        val blocked = policy.strings("blockedRoutes")
        val supported = policy.strings("supportedRoutes") + policy.rows("engines").flatMap { it.strings("supportedRoutes") }
        val slots = policy.rows("slots")
        fun save(sequence: List<String>?, exit: String = preferred) {
            val basic = sequence?.filterNot { it == "digitalocean" }
            val final = if (!basic.isNullOrEmpty() && "digitalocean" in sequence.orEmpty()) basic + "digitalocean" else basic
            change(fields("order" to (final?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull), "preferredExit" to exit))
        }
        Text(if (inherit) "Inherited: ${order.joinToString()}" else if (order.isEmpty()) "No routes selected" else "Custom route order")
        ServiceButton(if (inherit) "Customize order" else "Inherit defaults") { save(if (inherit) order - blocked.toSet() else null) }
        if (!inherit) for (route in (order + routes.keys).distinct()) {
            if (route == "digitalocean" && route !in order && slots.none { it.str("provider") == route }) continue
            val unavailable = route in blocked || (route == "ipv6" || supported.isNotEmpty()) && route !in supported ||
                route == "digitalocean" && order.isEmpty()
            Row {
                ServiceButton("${if (route in order) "−" else "+"} ${routes[route]}${if (unavailable) " (blocked or unavailable)" else ""}",
                    !unavailable || route in order) { save(if (route in order) order - route else order + route) }
                val index = order.indexOf(route)
                if (index > 0 && route != "digitalocean") ServiceButton("Earlier") {
                    save(order.toMutableList().apply { removeAt(index); add(index - 1, route) })
                }
            }
        }
        Text("Preferred VPN exit: ${preferred.ifEmpty { "Automatic" }}")
        val eligible = slots.filter { it.str("provider") in order && it.str("provider") !in blocked && it.str("provider") in listOf("mullvad", "nordvpn") }
            .associateBy { it.str(if (it.flag("controllable")) "locationId" else "label") }
        if (preferred.isNotEmpty() && preferred !in eligible) Text("Preferred exit unavailable")
        ServiceButton("Automatic exit") { save(order.takeUnless { inherit }, "") }
        for ((id, slot) in eligible) if (id.isNotBlank()) ServiceButton("$id · ${slot.str("provider")}",
            slot.flag("healthy") || ((slot["checkedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0) == 0L) { save(order.takeUnless { inherit }, id) }
    }
}
