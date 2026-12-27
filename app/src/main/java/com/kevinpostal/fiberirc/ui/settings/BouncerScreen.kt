package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.kevinpostal.fiberirc.data.api.Bouncer
import com.kevinpostal.fiberirc.data.api.BouncerAction
import com.kevinpostal.fiberirc.data.api.BouncerActivity
import com.kevinpostal.fiberirc.data.api.BouncerModule
import com.kevinpostal.fiberirc.data.api.BouncerCertificates
import com.kevinpostal.fiberirc.data.api.BouncerClient
import com.kevinpostal.fiberirc.data.api.BouncerConfig
import com.kevinpostal.fiberirc.data.api.BouncerDevice
import com.kevinpostal.fiberirc.data.api.BouncerField
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.bouncer
import com.kevinpostal.fiberirc.data.api.bouncerAccessLabel
import com.kevinpostal.fiberirc.data.api.bouncerClients
import com.kevinpostal.fiberirc.data.api.bouncerCertificates
import com.kevinpostal.fiberirc.data.api.bouncerConfig
import com.kevinpostal.fiberirc.data.api.bouncerOutboundCert
import com.kevinpostal.fiberirc.data.api.bouncerSupportsCertificates
import com.kevinpostal.fiberirc.data.api.bouncerSupportsConfig
import com.kevinpostal.fiberirc.data.api.changedFields
import com.kevinpostal.fiberirc.data.api.clientKindLabel
import com.kevinpostal.fiberirc.data.api.cidrListProblem
import com.kevinpostal.fiberirc.data.api.confirmInboundCert
import com.kevinpostal.fiberirc.data.api.confirmPassword
import com.kevinpostal.fiberirc.data.api.connectionIdentity
import com.kevinpostal.fiberirc.data.api.bouncerEndpoint
import com.kevinpostal.fiberirc.data.api.createBouncerToken
import com.kevinpostal.fiberirc.data.api.disconnectBouncerClient
import com.kevinpostal.fiberirc.data.api.fieldEditText
import com.kevinpostal.fiberirc.data.api.fieldJsonValue
import com.kevinpostal.fiberirc.data.api.isConfigConflict
import com.kevinpostal.fiberirc.data.api.parseCidrList
import com.kevinpostal.fiberirc.data.api.removeInboundCert
import com.kevinpostal.fiberirc.data.api.resetBouncerDevice
import com.kevinpostal.fiberirc.data.api.revokeBouncerPassword
import com.kevinpostal.fiberirc.data.api.runBouncerAction
import com.kevinpostal.fiberirc.data.api.saveBouncerConfig
import com.kevinpostal.fiberirc.data.api.updateBouncerAccess
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.FieldCaption
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.Stepper
import com.kevinpostal.fiberirc.ui.components.Switch
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Rows the screen lists: everything but the IRC Fiber apps' own connections (`kind == "app"`; null reads as external). */
internal fun isExternal(kind: String?): Boolean = (kind ?: "external") != "app"

/** "WeeChat-laptop" / nick / "anonymous": the Connected row's title. */
internal fun clientName(c: BouncerClient): String = c.clientId.ifEmpty { c.nick.ifEmpty { "anonymous" } }

/** "libera · as nick · 1.2.3.4 · TLS · connected 5 min. ago · External · bouncer password". */
internal fun clientDetail(c: BouncerClient, connected: String): String {
    val network = c.networkName.ifEmpty { "bouncer" }
    var detail = "$network · as ${c.nick} · ${c.peer}"
    if (c.tls) detail += " · TLS"
    detail += " · connected $connected · ${clientKindLabel(c.kind)}"
    c.accessMethod?.let { detail += " · ${bouncerAccessLabel(it)}" }
    return detail
}

/** The Devices row's title: "<clientId>[ (no client id)][ · online]". */
internal fun deviceName(d: BouncerDevice): String {
    var name = if (d.anonymous) "${d.clientId} (no client id)" else d.clientId
    if (d.online) name += " · online"
    return name
}

/** "attach · Libera": the Activity row's title. */
internal fun activityTitle(a: BouncerActivity): String =
    listOf(a.event.ifEmpty { "event" }, a.networkName).filter { it.isNotEmpty() }.joinToString(" · ")

/** "laptop · 1.2.3.4 · bouncer password · 5 min. ago": the Activity row's detail. */
internal fun activityDetail(a: BouncerActivity, whenText: String): String =
    (listOf(a.clientId, a.ip) + listOfNotNull(a.accessMethod?.let(::bouncerAccessLabel)) + whenText)
        .filter { it.isNotEmpty() }.joinToString(" · ")

/**
 * Settings → Bouncer (ports `BouncerViewController`): the connect guide and account-wide bouncer password,
 * the access policy, sessions attached through the bouncer right now (disconnect one), the devices the bouncer
 * keeps a replay position for (reset one) and the recent event trail. External clients only — the app's own
 * connection uses its own per-device token and shows under This Device.
 *
 * On servers advertising `configVersion` an Advanced section edits the same typed per-scope contract the web
 * and IRC use (grouped account saves, per-field network/channel/device saves, module editors, server-offered
 * actions, conflict refresh); on `certificateVersion` a Certificates section manages client enrollments and the
 * per-network outbound identity. Older servers hide both panels. Nothing here echoes a secret to status text,
 * telemetry or logs; fingerprints are display-only.
 *
 * Calls: GET /api/me/bouncer + GET /api/me/bouncer/clients (load), POST /api/me/bouncer (generate/regenerate),
 * DELETE /api/me/bouncer (revoke, 204), POST /api/me/bouncer/clients/<sid>/disconnect,
 * DELETE /api/me/bouncer/devices/<clientId> (reset), POST /api/me/bouncer/settings (partial access patch),
 * GET+POST /api/me/bouncer/config (typed scope contract), GET+POST /api/me/bouncer/certificates.
 */
@Composable
fun BouncerScreen(api: SiteApi, onBack: () -> Unit, manager: com.kevinpostal.fiberirc.data.irc.IrcSessionManager? = null,
                  startSection: String? = null) {
    var activityFilter by remember { mutableStateOf("IRC apps") }
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    var bouncer by remember { mutableStateOf<Bouncer?>(null) }
    var clients by remember { mutableStateOf<List<BouncerClient>>(emptyList()) }
    var devices by remember { mutableStateOf<List<BouncerDevice>>(emptyList()) }
    var skew by remember { mutableStateOf(0L) }
    var enabled by remember { mutableStateOf(false) }
    var showsPassword by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>("Loading…") }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var passwordMenu by remember { mutableStateOf(false) }
    val advanced = rememberAdvancedUiState()
    val certsUi = rememberCertificatesUiState()
    // Access editors: null follows the server; a failed save keeps the draft and explains.
    var cidrDraft by remember { mutableStateOf<String?>(null) }
    var awayDraft by remember { mutableStateOf<String?>(null) }
    var accessBusy by remember { mutableStateOf(false) }

    suspend fun load() {
        val result = runCatching {
            coroutineScope {
                val b = async { api.bouncer().getOrThrow() }
                val a = async { api.bouncerClients().getOrThrow() }
                b.await() to a.await()
            }
        }
        result.fold(
            onSuccess = { (b, a) ->
                bouncer = b
                enabled = b.enabled
                devices = (b.devices ?: emptyList()).filter { isExternal(it.kind) }
                clients = a.clients.filter { isExternal(it.kind) }
                skew = System.currentTimeMillis() - a.now
                message = if (enabled) null else "The bouncer is off for this account."
            },
            onFailure = {
                if (it is kotlinx.coroutines.CancellationException) throw it
                enabled = false
                message = it.message
            },
        )
        refreshing = false
    }
    LaunchedEffect(Unit) { load() }

    fun confirm(title: String, message: String, button: String, failure: String, perform: suspend () -> Result<*>) {
        confirmation = Confirmation(title, message, button) {
            scope.launch {
                perform().fold(onSuccess = { load() }, onFailure = { alerts.show(failure, it) })
            }
        }
    }

    /** Immediate controls (switches, steppers): success reloads, failure reverts to the server's value. */
    fun updateAccess(
        requireTls: Boolean? = null,
        maxClients: Int? = null,
        playbackLines: Int? = null,
        allowPasswordAuth: Boolean? = null,
    ) {
        scope.launch {
            api.updateBouncerAccess(requireTls, maxClients, playbackLines, allowPasswordAuth)
                .onFailure { alerts.show("Couldn't save setting", it) }
            load() // success shows the saved value; failure reverts the control to the server's
        }
    }

    /** Text editors (CIDRs, away message): success clears the draft, failure keeps it and explains. */
    fun saveAccessText(allowedCidrs: List<String>? = null, awayMessage: String? = null) {
        scope.launch {
            accessBusy = true
            api.updateBouncerAccess(allowedCidrs = allowedCidrs, awayMessage = awayMessage).fold(
                onSuccess = {
                    if (allowedCidrs != null) cidrDraft = null
                    if (awayMessage != null) awayDraft = null
                    load()
                },
                onFailure = { accessBusy = false; alerts.show("Couldn't save setting", it) },
            )
            accessBusy = false
        }
    }

    fun disconnect(cl: BouncerClient) = confirm(
        "Disconnect This Client?", cl.clientId.ifEmpty { cl.nick }, "Disconnect", "Client not disconnected",
    ) { api.disconnectBouncerClient(cl.sid) }

    fun replay(d: BouncerDevice) = confirm("Replay recent messages next connect?", d.clientId, "Replay", "Replay not requested") {
        api.request("POST", listOf("api", "me", "bouncer", "devices", d.id, "replay"))
    }

    fun passwordAccess(allow: Boolean) {
        if (allow) { updateAccess(allowPasswordAuth = true); return }
        val sessions = clients.filter { it.accessMethod == "password" }
        confirm("Refuse login passwords?", "Disconnect password sessions: ${sessions.joinToString { clientName(it) }.ifEmpty { "none" }}. Certificate and app-token sessions stay connected.",
            "Refuse and disconnect", "Access change incomplete") {
            api.updateBouncerAccess(allowPasswordAuth = false).mapCatching {
                val current = api.bouncerClients().getOrThrow().clients
                for (session in current.filter { isExternal(it.kind) && it.accessMethod == "password" && sessions.any { old -> old.sid == it.sid } })
                    api.disconnectBouncerClient(session.sid).getOrThrow()
            }
        }
    }

    fun back() {
        if (advanced.module != null) advanced.backToModules(api) else advanced.leaveScreen(onBack)
    }
    androidx.activity.compose.BackHandler(enabled = advanced.module != null || advanced.hasChanges || advanced.busy) { back() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val sections = remember(bouncer, devices.isNotEmpty()) {
        val b = bouncer
        bouncerDestinations.filter { label ->
            when (label) {
                "Networks" -> b != null && bouncerEndpoint(b).isNotEmpty()
                "Your apps · Devices" -> devices.isNotEmpty()
                "Activity" -> !b?.activity.isNullOrEmpty()
                "Certificates" -> b != null && bouncerSupportsCertificates(b)
                "ZNC options & Modules" -> b != null && bouncerSupportsConfig(b)
                else -> true
            }
        }
    }
    var jumped by remember(startSection) { mutableStateOf(false) }
    LaunchedEffect(startSection, enabled, bouncer) {
        if (enabled && bouncer != null && startSection != null && !jumped) {
            jumped = true
            val index = sections.indexOf(startSection)
            if (index >= 0) listState.scrollToItem(index)
            else alerts.show("Section unavailable", "$startSection isn’t available for this account.")
        }
    }
    SettingsScaffold(
        title = "Bouncer",
        onBack = ::back,
        listState = listState,
        below = {
            if (enabled && bouncer != null) PopUpRow(appLabel("On this page"), sections,
                sections[listState.firstVisibleItemIndex.coerceAtMost(sections.lastIndex)], { it }) { label ->
                scope.launch { listState.scrollToItem(sections.indexOf(label)) }
            }
        },
        refreshing = refreshing,
        onRefresh = { refreshing = true; scope.launch { load() } },
        message = message,
    ) {
        if (!enabled) return@SettingsScaffold
        val b = bouncer
        val password = b?.password?.takeIf { it.isNotEmpty() }
        val impact = clients.filter { it.accessMethod == "token" }.joinToString { clientName(it) }.ifEmpty { "none reported" }
        if (b != null) settingsSection(key = "connections", header = "Connections", rows = listOf({ BouncerSetup(b) }, {
            SettingsRow("Check connection", subtitle = "Refresh connected apps and activity", onClick = { scope.launch { load() } })
        }))
        settingsSection(
            key = "password",
            header = "Password",
            footer = "This password grants access to every network on your account from any other IRC client. " +
                "Regenerating or revoking it disconnects any client using it — the IRC Fiber app keeps its own " +
                "separate connection and is unaffected.",
            rows = listOf {
                Box {
                    SettingsRow(
                        "Password",
                        value = if (password != null) (if (showsPassword) password else "•".repeat(46)) else null,
                        subtitle = if (password == null) "Generate a bouncer password to connect another client." else null,
                        onClick = { passwordMenu = true },
                    )
                    DropdownMenu(expanded = passwordMenu, onDismissRequest = { passwordMenu = false }) {
                        if (password != null) {
                            DropdownMenuItem(
                                text = { Text(if (showsPassword) "Hide Password" else "Show Password") },
                                onClick = { passwordMenu = false; showsPassword = !showsPassword },
                            )
                            DropdownMenuItem(
                                text = { Text("Copy Password") },
                                onClick = { passwordMenu = false; copySensitive(context, "Bouncer Password", password) },
                            )
                            DropdownMenuItem(
                                text = { Text("Regenerate") },
                                onClick = {
                                    passwordMenu = false
                                    confirm(
                                        "Regenerate Password?",
                                        "Dedicated-password sessions disconnect: $impact. Certificates and the IRC Fiber app are unaffected.",
                                        "Regenerate", "Password not regenerated",
                                    ) { api.createBouncerToken() }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Revoke") },
                                destructive = true,
                                onClick = {
                                    passwordMenu = false
                                    confirm(
                                        "Revoke Password?",
                                        "Dedicated-password sessions disconnect: $impact. Certificates and the IRC Fiber app are unaffected.",
                                        "Revoke", "Password not revoked",
                                    ) { api.revokeBouncerPassword() }
                                },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Generate Password") },
                                onClick = {
                                    passwordMenu = false
                                    confirm(
                                        "Generate a Bouncer Password?",
                                        "Use it to connect another IRC client (WeeChat, Textual, irssi…) to your account.",
                                        "Generate", "Password not generated",
                                    ) { api.createBouncerToken() }
                                },
                            )
                        }
                    }
                }
                if (b != null && password != null && b.passwordLastUsedAt > 0) {
                    SettingsRow(
                        "Last Used",
                        value = relativeTime(b.passwordLastUsedAt, skew),
                        subtitle = listOf(b.passwordLastClient, b.passwordLastIp)
                            .filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null },
                    )
                }
            },
        )
        if (b != null) {
            val endpoint = bouncerEndpoint(b)
            if (endpoint.isNotEmpty()) {
                settingsSection(
                    key = "setup",
                    header = "Networks",
                    footer = "Point the other client at this server, then log in with your username. " +
                        "The IRC Fiber app itself needs none of this.",
                    rows = buildList<@Composable () -> Unit> {
                        add {
                            SettingsRow(
                                "Server",
                                value = endpoint,
                                subtitle = if (b.tls) "TLS on" else "Plaintext allowed — turn on Require TLS below",
                            )
                        }
                        if (b.networks.isNotEmpty()) {
                            for (net in b.networks) {
                                add {
                                    SettingsRow(
                                        net.name,
                                        subtitle = connectionIdentity(b.username, net.slug) +
                                            "\nAs ${net.nick.ifEmpty { b.username }} on ${net.host.ifEmpty { "this network" }}" +
                                            (if (net.managed) " · managed" else ""),
                                    )
                                    androidx.compose.runtime.key(net.id) { BouncerIdentity(api, manager, b, net, ::load) }
                                }
                            }
                            add {
                                SettingsRow(
                                    "Another Client Id",
                                    subtitle = connectionIdentity(b.username, b.networks.first().slug, "laptop") +
                                        "\nExternal clients add their own id: username@clientId/network. " +
                                        "Log in with PASS username:password" +
                                        (if (b.allowPasswordAuth) " (your login password works too)." else "."),
                                )
                            }
                        } else {
                            add {
                                SettingsRow(
                                    "Username",
                                    subtitle = "${b.username}/network\nExternal clients add their own id: username@clientId/network. " +
                                        "Log in with PASS username:password" +
                                        (if (b.allowPasswordAuth) " (your login password works too)." else "."),
                                )
                            }
                        }
                    },
                )
            }
        }
        settingsSection(
            key = "connected",
            header = "Your apps · Connected",
            // An empty Connected section still shows one row saying so.
            rows = if (clients.isEmpty()) {
                listOf { SettingsRow("No clients connected through the bouncer right now.", titleColor = c.textSecondary) }
            } else {
                clients.map { cl ->
                    {
                        SwipeActionRow("Disconnect", c.error, onSwipe = { disconnect(cl) }) {
                            SettingsRow(
                                title = clientName(cl),
                                subtitle = clientDetail(cl, relativeTime(cl.attachedAt, skew)),
                            )
                        }
                    }
                }
            },
        )
        if (devices.isNotEmpty()) {
            settingsSection(
                key = "devices",
                header = "Your apps · Devices",
                footer = "Replay keeps hidden channels and private views. Forget removes those views and replay cursors.",
                rows = devices.map { d ->
                    {
                        Column {
                            SettingsRow(title = deviceName(d),
                                subtitle = d.networks.joinToString(" · ") { "${it.networkName}: ${it.cursor}" }.ifEmpty { null })
                            TextButton(onClick = { replay(d) }) { Text("Replay recent messages next connect") }
                            TextButton(onClick = {
                                confirm("Forget ${d.clientId}?", "Remove replay cursors and private channel views.", "Forget", "App not forgotten") {
                                    api.resetBouncerDevice(d.id)
                                }
                            }) { Text("Forget app") }
                        }
                    }
                },
            )
        }
        val activity = b?.activity.orEmpty()
        if (activity.isNotEmpty()) {
            settingsSection(
                key = "activity",
                header = "Activity",
                footer = "The latest attach, detach and reject events on this account.",
                rows = listOf<@Composable () -> Unit>({
                    PopUpRow("Activity", listOf("IRC apps", "All apps", "Refused"), activityFilter, { it }) { activityFilter = it }
                }) + activity.filter { when (activityFilter) {
                    "Refused" -> it.event == "reject"
                    "All apps" -> true
                    else -> it.accessMethod != "app"
                } }.map<BouncerActivity, @Composable () -> Unit> { a ->
                    {
                        SettingsRow(
                            title = activityTitle(a),
                            subtitle = activityDetail(a, relativeTime(a.t, skew)),
                        )
                    }
                },
            )
        }
        settingsSection(
            key = "access",
            header = "Access",
            footer = "Applies to other clients only — the IRC Fiber app always connects.",
            rows = buildList<@Composable () -> Unit> {
                add {
                    SettingsRow("Require TLS", onClick = { updateAccess(requireTls = !(b?.requireTls ?: false)) }) {
                        Switch(
                            checked = b?.requireTls ?: false,
                            onCheckedChange = { updateAccess(requireTls = it) },
                        )
                    }
                }
                add {
                    SettingsRow(
                        "Allow Login Password",
                        subtitle = "Also accept the account's login password from bouncer clients.",
                        onClick = { passwordAccess(!(b?.allowPasswordAuth ?: false)) },
                    ) {
                        Switch(
                            checked = b?.allowPasswordAuth ?: false,
                            onCheckedChange = { passwordAccess(it) },
                        )
                    }
                }
                add {
                    val max = b?.maxClients ?: 0
                    val ceiling = b?.maxClientsCeiling ?: 50
                    SettingsRow("Max Connected Clients", value = b?.let { "${it.maxClients}" } ?: "…") {
                        Stepper(
                            onDecrement = { updateAccess(maxClients = max - 1) },
                            onIncrement = { updateAccess(maxClients = max + 1) },
                            canDecrement = b != null && max > 0,
                            canIncrement = b != null && max < ceiling,
                            label = "Max Connected Clients",
                        )
                    }
                }
                add {
                    val max = b?.playbackMax ?: 0
                    val lines = b?.playbackLines ?: 0
                    SettingsRow(
                        "Playback Lines",
                        value = b?.let { "$lines" } ?: "…",
                        subtitle = if (max > 0) "Per buffer for clients without CHATHISTORY (0 = none, up to $max)." else null,
                    ) {
                        Stepper(
                            onDecrement = { updateAccess(playbackLines = lines - 1) },
                            onIncrement = { updateAccess(playbackLines = lines + 1) },
                            canDecrement = b != null && lines > 0,
                            canIncrement = b != null && (max <= 0 || lines < max),
                            label = "Playback Lines",
                        )
                    }
                }
                add {
                    val server = b?.allowedCidrs.orEmpty().joinToString(", ")
                    val draft = cidrDraft ?: server
                    val values = parseCidrList(draft)
                    val problem = cidrListProblem(values)
                    val dirty = draft != server
                    NamedField(
                        "Allowed Addresses",
                        value = draft,
                        onValueChange = { cidrDraft = it },
                        placeholder = "Any address",
                        note = "IPs or CIDR ranges, separated by commas. Empty means any address. Excluded apps cannot reconnect.",
                        problem = problem,
                        enabled = !accessBusy,
                    ) {
                        val current = clients.map { cl ->
                            val peer = cl.peer
                            when {
                                peer.startsWith("[") -> peer.substringAfter('[').substringBefore(']')
                                peer.count { it == ':' } == 1 -> peer.substringBefore(':')
                                else -> peer
                            }
                        }.filter { it.isNotBlank() && cidrListProblem(listOf(it)) == null }
                        if (current.isNotEmpty()) TextButton(onClick = { cidrDraft = (values + current).distinct().joinToString(", ") }) { Text("Add current addresses") }
                        if (dirty && problem == null) {
                            TextButton(
                                onClick = {
                                    if (values.isEmpty()) saveAccessText(allowedCidrs = values)
                                    else confirmation = Confirmation("Restrict client addresses?", "Only ${values.joinToString()} may reconnect. Current addresses: ${current.joinToString()}.", "Save") {
                                        saveAccessText(allowedCidrs = values)
                                    }
                                },
                                enabled = !accessBusy,
                            ) { Text("Save Addresses") }
                        }
                    }
                }
                add {
                    val server = b?.awayMessage.orEmpty()
                    val draft = awayDraft ?: server
                    val dirty = draft != server
                    NamedField(
                        "Away Message",
                        value = draft,
                        onValueChange = { awayDraft = it },
                        placeholder = "Off",
                        note = "Sent as AWAY upstream while nothing is attached. Empty turns it off.",
                        enabled = !accessBusy,
                    ) {
                        if (dirty) {
                            TextButton(
                                onClick = { saveAccessText(awayMessage = draft) },
                                enabled = !accessBusy,
                            ) { Text(if (draft.isEmpty()) "Turn Off" else "Save Away Message") }
                        }
                    }
                }
            },
        )
        if (b != null && bouncerSupportsCertificates(b)) {
            certificatesSection(api, b, alerts, certsUi, skew)
        }
        if (b != null && bouncerSupportsConfig(b)) {
            advancedSection(api, b, advanced)
        }
    }
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
    AdvancedActionDialog(api, advanced)
    ConfirmDialog(advanced.saveReview) { advanced.saveReview = null }
    CertificatesConfirmDialog(certsUi)
    CertificatesPasswordDialog(certsUi)
}

/**
 * State for the Advanced editors, hoisted like [AlertState]: the lazy rows stay plain list entries while every
 * load, save and action runs here. Module drafts survive navigation in memory only. Each is restored solely to
 * its account/network and module and must still match the server revision when reopened.
 */
@Stable
internal class AdvancedUiState {
    var io: CoroutineScope? = null
    var open by mutableStateOf(false)
    var scopeSel by mutableStateOf("account")
    var network by mutableStateOf<String?>(null)
    var channel by mutableStateOf("")
    var client by mutableStateOf("")
    var module by mutableStateOf<String?>(null)
    var modulesOnly by mutableStateOf(false)
    var search by mutableStateOf("")
    var activeOnly by mutableStateOf(false)
    var saveReview by mutableStateOf<Confirmation?>(null)
    var config by mutableStateOf<BouncerConfig?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var conflict by mutableStateOf(false)
    var drafts by mutableStateOf<Map<String, JsonElement>>(emptyMap())
    var invalid by mutableStateOf<Map<String, String>>(emptyMap())
    var argDrafts by mutableStateOf<Map<String, String>>(emptyMap())
    var busy by mutableStateOf(false)
    var pendingAction by mutableStateOf<PendingAction?>(null)
    var setupEdits by mutableStateOf(emptyList<kotlinx.serialization.json.JsonObject>())
    var rule by mutableStateOf("")
    var ruleInputs by mutableStateOf(emptyMap<String, String>())
    private data class Target(val scope: String, val network: String?, val name: String)
    private data class Draft(
        val revision: String, val fields: Map<String, JsonElement>, val invalid: Map<String, String>,
        val arguments: Map<String, String>, val edits: List<kotlinx.serialization.json.JsonObject>,
        val rule: String, val inputs: Map<String, String>,
    )
    private val parked = androidx.compose.runtime.mutableStateMapOf<Target, Draft>()
    var restoredRevision by mutableStateOf<String?>(null)
        private set
    private val dirty get() = setupEdits.isNotEmpty() || drafts.isNotEmpty() || invalid.isNotEmpty() ||
        ruleInputs.values.any { it.isNotEmpty() } || argDrafts.values.any { it.isNotEmpty() }
    val hasChanges get() = dirty || parked.isNotEmpty()
    private val waiting get() = busy || loading || saveReview != null || pendingAction != null
    fun hasDraft(name: String) = Target(scopeSel, network, name) in parked

    fun resetDraft() {
        setupEdits = emptyList()
        drafts = emptyMap()
        invalid = emptyMap()
        argDrafts = emptyMap()
        rule = ""
        ruleInputs = emptyMap()
        restoredRevision = null
    }

    fun leaveScreen(next: () -> Unit) {
        if (waiting) return
        if (!hasChanges) next() else saveReview = Confirmation(
            "Discard unsaved changes?", "Unsaved drafts are only kept while Bouncer is open.", "Discard",
        ) { resetDraft(); parked.clear(); next() }
    }

    fun backToModules(api: SiteApi) = leave { module = null; clearAndReload(api) }

    fun leave(next: () -> Unit) {
        if (waiting) return
        val name = module
        val current = config
        if (dirty && name != null && current != null) {
            parked[Target(scopeSel, network, name)] = Draft(restoredRevision ?: current.revision, drafts, invalid,
                argDrafts, setupEdits, rule, ruleInputs)
            resetDraft()
        }
        if (!dirty) next() else saveReview = Confirmation(
            "Discard unsaved changes?", "Your draft for $scopeSel has not been applied.", "Discard",
        ) { resetDraft(); next() }
    }

    fun attach(io: CoroutineScope) {
        this.io = io
    }

    /** Whether everything the scope needs has been picked. Until then there is nothing to load. */
    fun targetReady(): Boolean = when (scopeSel) {
        "account" -> true
        "network" -> network != null
        "channel" -> network != null && channel.isNotBlank()
        else -> network != null && client.isNotBlank()
    }

    fun load(api: SiteApi, keepDrafts: Boolean = false) {
        error = null
        if (!targetReady() || loading || busy) return
        val io = io ?: return
        loading = true
        conflict = false
        io.launch {
            api.bouncerConfig(
                scope = scopeSel,
                networkId = network,
                channel = channel.ifEmpty { null }?.takeIf { scopeSel == "channel" },
                clientId = client.ifEmpty { null }?.takeIf { scopeSel == "device" },
                module = module,
            ).fold(
                onSuccess = {
                    config = it
                    if (!keepDrafts) {
                        resetDraft()
                        val saved = module?.let { name -> parked.remove(Target(scopeSel, network, name)) }
                        if (saved != null) {
                            drafts = saved.fields
                            invalid = saved.invalid
                            argDrafts = saved.arguments
                            setupEdits = saved.edits
                            rule = saved.rule
                            ruleInputs = saved.inputs
                            if (saved.revision != it.revision) restoredRevision = saved.revision
                        }
                    }
                },
                onFailure = { error = it.message },
            )
            loading = false
        }
    }

    fun clearAndReload(api: SiteApi) {
        resetDraft()
        config = null
        load(api)
    }

    fun save(api: SiteApi, fields: Map<String, JsonElement?>, onSaved: () -> Unit = {}) {
        val current = config ?: return
        if (busy || loading || saveReview != null) return
        if (setupEdits.isNotEmpty()) { error = "Finish or undo the setup draft before changing fields."; return }
        val target = listOfNotNull(current.scope, network, module, channel.ifBlank { null }, client.ifBlank { null }).joinToString(" · ")
        saveReview = Confirmation("Review changes", "$target\n${fields.keys.joinToString()}\nValues are hidden for privacy.", "Save") {
            if (config === current && !busy) commitFields(api, current, fields, onSaved)
        }
    }

    private fun commitFields(api: SiteApi, current: BouncerConfig, fields: Map<String, JsonElement?>, onSaved: () -> Unit) {
        val io = io ?: return
        busy = true
        io.launch {
            api.saveBouncerConfig(
                scope = current.scope,
                expectedRevision = current.revision,
                fields = fields,
                module = module,
                networkId = network,
                channel = channel.ifEmpty { null }?.takeIf { current.scope == "channel" },
                clientId = client.ifEmpty { null }?.takeIf { current.scope == "device" },
            ).fold(
                onSuccess = {
                    config = it
                    drafts = drafts - fields.keys
                    onSaved()
                    error = null
                    conflict = false
                },
                onFailure = {
                    conflict = isConfigConflict(it)
                    error = if (conflict) "Changed elsewhere — refresh, then save again." else it.message
                },
            )
            busy = false
        }
    }

    fun runAction(api: SiteApi, action: BouncerAction) {
        val current = config ?: return
        val io = io ?: return
        val argument = action.argument?.let { argDrafts[action.key].orEmpty() }
        if (action.argument != null && argument.isNullOrEmpty()) {
            error = "Enter ${action.argument} first."
            return
        }
        busy = true
        io.launch {
            api.runBouncerAction(
                scope = current.scope,
                expectedRevision = current.revision,
                action = action.key,
                module = module,
                argument = argument,
                confirmed = (action.destructive || action.reconnect).takeIf { it },
                networkId = network,
                channel = channel.ifEmpty { null }?.takeIf { current.scope == "channel" },
                clientId = client.ifEmpty { null }?.takeIf { current.scope == "device" },
            ).fold(
                onSuccess = {
                    config = it // rows from a successful action stay visible, even when a fresh GET would omit them
                    argDrafts = argDrafts - action.key
                    error = null
                    conflict = false
                },
                onFailure = {
                    conflict = isConfigConflict(it)
                    error = if (conflict) "Changed elsewhere — refresh, then try again." else it.message
                },
            )
            busy = false
        }
    }

    fun askAction(api: SiteApi, action: BouncerAction) {
        if (busy || loading || saveReview != null) return
        if (setupEdits.isNotEmpty()) { error = "Finish or undo the setup draft before running actions."; return }
        val effects = listOfNotNull(
            "reconnects attached clients".takeIf { action.reconnect },
            "cannot be undone".takeIf { action.destructive },
        ).joinToString(" and ")
        if (effects.isEmpty() && module == null) {
            runAction(api, action)
            return
        }
        // Destructive/reconnecting actions confirm here; the argument draft is kept so a retry needs no retyping.
        pendingAction = PendingAction(action, effects.ifEmpty { "changes the saved setup for $module" })
    }
}

@Composable
private fun rememberAdvancedUiState(): AdvancedUiState {
    val ui = remember { AdvancedUiState() }
    ui.attach(rememberCoroutineScope())
    return ui
}

internal data class PendingAction(val action: BouncerAction, val effects: String)

internal val bouncerDestinations = listOf("Connections", "Password", "Networks", "Your apps · Connected",
    "Your apps · Devices", "Activity", "Access", "Certificates", "ZNC options & Modules")

/** The Advanced editors as lazy rows; mounted only when the server advertises the typed config contract. */
private fun LazyListScope.advancedSection(api: SiteApi, bouncer: Bouncer, ui: AdvancedUiState) {
    val networks = bouncer.networks
    settingsSection(
        key = "advanced",
        header = "ZNC options & Modules",
        footer = "The same settings IRC and the web edit, scoped to the account, one network, channel or device. " +
            "Account saves apply a whole group at once; network, channel and device saves apply one field at a time.",
        rows = buildList<@Composable () -> Unit> {
            add {
                SettingsRow(
                    if (ui.open && !ui.modulesOnly) "Hide ZNC options" else "ZNC options",
                    subtitle = if (ui.open) null else "Per-network rules, modules, playback and channel filters.",
                    onClick = {
                        ui.leave {
                            ui.open = !ui.open || ui.modulesOnly
                            ui.modulesOnly = false
                            ui.module = null
                            if (ui.open) ui.clearAndReload(api)
                        }
                    },
                )
            }
            add {
                SettingsRow("Modules", subtitle = "Find a task or module by name", onClick = {
                    ui.leave {
                        if (ui.scopeSel !in listOf("account", "network")) { ui.scopeSel = "account"; ui.network = null }
                        ui.modulesOnly = true; ui.open = true; ui.module = null; ui.clearAndReload(api)
                    }
                })
            }
            if (!ui.open) return@buildList
            add {
                PopUpRow(
                    title = "Scope",
                    options = if (ui.modulesOnly) listOf("account", "network") else listOf("account", "network", "channel", "device"),
                    selected = ui.scopeSel,
                    label = ::scopeLabel,
                    choose = {
                        ui.leave {
                            ui.scopeSel = it
                            if (it == "account") ui.network = null
                            ui.module = null
                            ui.clearAndReload(api)
                        }
                    },
                )
            }
            if (ui.scopeSel != "account") {
                add {
                    PopUpRow(
                        title = "Network",
                        options = networks.map { it.id },
                        selected = ui.network ?: "",
                        label = { id -> networks.firstOrNull { it.id == id }?.name ?: "Choose…" },
                        subtitle = { id -> networks.firstOrNull { it.id == id }?.host },
                        choose = {
                            ui.leave {
                                ui.network = it.ifEmpty { null }
                                ui.module = null
                                ui.clearAndReload(api)
                            }
                        },
                    )
                }
            }
            if (ui.scopeSel == "channel") {
                add {
                    NamedField("Channel", ui.channel, { ui.leave { ui.channel = it; ui.config = null } }, placeholder = "#channel", singleLine = true) {
                        TextButton(onClick = { ui.leave { ui.load(api) } }, enabled = !ui.loading && ui.targetReady()) { Text("Load Channel") }
                    }
                }
            }
            if (ui.scopeSel == "device") {
                add {
                    NamedField("Client Id", ui.client, { ui.leave { ui.client = it; ui.config = null } }, placeholder = "laptop", singleLine = true) {
                        TextButton(onClick = { ui.leave { ui.load(api) } }, enabled = !ui.loading && ui.targetReady()) { Text("Load Device") }
                    }
                }
            }
            val current = ui.config
            when {
                ui.loading && current == null -> add {
                    SettingsRow("Loading…", titleColor = LocalFiberIrcColors.current.textSecondary)
                }
                ui.error != null && current == null -> add {
                    SettingsRow(ui.error ?: "Couldn't load settings", titleColor = LocalFiberIrcColors.current.error)
                }
                current != null -> {
                    if (ui.module == null && ui.modulesOnly) {
                        add {
                            NamedField("Find modules", ui.search, { ui.search = it }, singleLine = true) {}
                            SettingsSwitchRow("Active only", ui.activeOnly) { ui.activeOnly = it }
                        }
                        val matches = current.modules.orEmpty().filter {
                            it.availability == "installed" && (!ui.activeOnly || it.enabled) &&
                                (it.name.contains(ui.search, true) || it.description.contains(ui.search, true))
                        }
                        if (matches.isEmpty()) add { Text("No matching modules for this scope.") }
                        for (module in matches) {
                            add {
                                val reason = listOfNotNull(moduleReason(module), module.description.takeIf { it.isNotBlank() },
                                    "Inherited".takeIf { module.inherited }).distinct().joinToString(" · ")
                                SettingsRow(
                                    title = if (ui.hasDraft(module.name)) "${module.name} · Unsaved draft" else module.name,
                                    value = if (module.enabled) "On" else "Off",
                                    subtitle = reason,
                                    onClick = if (module.availability == "installed") ({
                                        ui.leave { ui.module = module.name; ui.clearAndReload(api) }
                                    }) else null,
                                )
                            }
                        }
                        return@buildList
                    } else if (ui.module != null) {
                        add {
                            SettingsRow(
                                "‹ Modules",
                                subtitle = ui.module,
                                onClick = { ui.backToModules(api) },
                            )
                        }
                    }
                    if (ui.restoredRevision != null) {
                        add {
                            SettingsRow("Settings changed while this draft was closed",
                                subtitle = "Your draft cannot be applied to the new revision. Discard it to load current values.",
                                onClick = {
                                    ui.saveReview = Confirmation("Discard this draft?", ui.module, "Discard") { ui.resetDraft() }
                                })
                        }
                        return@buildList
                    }
                    if (ui.module != null && current.setup != null) add {
                        androidx.compose.runtime.key(ui.module, current.revision, ui.network) {
                            ModuleSetupEditor(api, current, ui.network, ui.module.orEmpty(), ui) { saved ->
                                ui.setupEdits = emptyList()
                                ui.config = saved
                                ui.error = null
                                ui.conflict = false
                            }
                        }
                    }
                    val grouped = LinkedHashMap<String, MutableList<BouncerField>>()
                    for (field in current.fields) {
                        grouped.getOrPut(field.group.ifEmpty { "Settings" }) { mutableListOf() }.add(field)
                    }
                    val perField = current.scope != "account"
                    for ((group, fields) in grouped) {
                        for (field in fields) {
                            add {
                                FieldRow(
                                    field = field,
                                    draft = ui.drafts[field.key],
                                    invalid = ui.invalid[field.key],
                                    busy = ui.busy,
                                    onEdit = { value, problem ->
                                        ui.drafts = if (value == null) ui.drafts - field.key
                                        else ui.drafts + (field.key to value)
                                        ui.invalid = if (problem == null) ui.invalid - field.key
                                        else ui.invalid + (field.key to problem)
                                    },
                                    onRestoreDefault = { ui.drafts = ui.drafts + (field.key to JsonNull) },
                                    onSaveOne = if (perField) ({
                                        ui.save(api, mapOf(field.key to (ui.drafts[field.key] ?: JsonNull)))
                                    }) else null,
                                )
                            }
                        }
                        if (!perField) {
                            val changed = changedFields(fields, ui.drafts)
                            if (changed.isNotEmpty() && ui.invalid.isEmpty()) {
                                add {
                                    val reconnects = fields.any { it.reconnect && changed.containsKey(it.key) }
                                    Column(Modifier.fillMaxWidth()) {
                                        TextButton(
                                            onClick = {
                                                ui.save(api, changed) {
                                                    ui.drafts = ui.drafts.filterKeys { it !in changed }
                                                }
                                            },
                                            enabled = !ui.busy,
                                        ) { Text(if (reconnects) "Save $group (reconnects clients)" else "Save $group") }
                                    }
                                }
                            }
                        }
                    }
                    for (row in current.rows.orEmpty()) {
                        add {
                            SettingsRow(row, titleColor = LocalFiberIrcColors.current.textSecondary)
                        }
                    }
                    for (chan in current.channels.orEmpty()) {
                        add {
                            SettingsRow(chan)
                        }
                    }
                    for (action in current.actions.orEmpty()) {
                        add {
                            ActionRow(
                                action = action,
                                argument = ui.argDrafts[action.key].orEmpty(),
                                busy = ui.busy,
                                onArgument = { ui.argDrafts = ui.argDrafts + (action.key to it) },
                                onRun = { ui.askAction(api, action) },
                            )
                        }
                    }
                    if (ui.conflict) {
                        add {
                            Column(Modifier.fillMaxWidth()) {
                                TextButton(onClick = { ui.load(api, keepDrafts = true) }, enabled = !ui.loading) {
                                    Text("Refresh Without Losing Edits")
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

/** The pending destructive/reconnecting action's confirmation, at the screen root. */
@Composable
private fun AdvancedActionDialog(api: SiteApi, ui: AdvancedUiState) {
    val pending = ui.pendingAction ?: return
    AlertDialog(
        onDismissRequest = { ui.pendingAction = null },
        title = { Text("${pending.action.label}?") },
        text = { Text("${pending.action.label} ${pending.effects}.") },
        dismissButton = { TextButton(onClick = { ui.pendingAction = null }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { ui.pendingAction = null; ui.runAction(api, pending.action) }, destructive = true) {
                Text(pending.action.label)
            }
        },
    )
}

private fun scopeLabel(scope: String): String = when (scope) {
    "account" -> "Account"
    "network" -> "Network"
    "channel" -> "Channel"
    "device" -> "Device"
    else -> scope
}

/** Read-only reason for modules that cannot be toggled here ("Retired — no equivalent", …). */
private fun moduleReason(module: BouncerModule): String {
    val base = module.description.ifEmpty { null }
    val state = when {
        module.availability == "installed" && module.inherited -> "On by default"
        module.availability == "installed" -> null
        else -> module.availability.replaceFirstChar { it.uppercase() } + " — read-only here"
    }
    return listOfNotNull(base, state).joinToString(" · ").ifEmpty { module.availability }
}

/**
 * A text setting: its name over the field, which itself only shows a label while it is empty, what there is to know
 * underneath, then its buttons.
 */
@Composable
private fun NamedField(
    name: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    note: String? = null,
    problem: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    actions: @Composable () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter),
        verticalArrangement = Arrangement.spacedBy(Grid.unit),
    ) {
        FieldCaption(name)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder) },
            isError = problem != null,
            enabled = enabled,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            modifier = Modifier.fillMaxWidth(),
        )
        (problem ?: note)?.let {
            Text(it, color = if (problem != null) c.error else c.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        actions()
    }
}

/** One typed field editor: switches for booleans, menus for choices, text for the rest. */
@Composable
private fun FieldRow(
    field: BouncerField,
    draft: JsonElement?,
    invalid: String?,
    busy: Boolean,
    onEdit: (JsonElement?, String?) -> Unit,
    onRestoreDefault: () -> Unit,
    onSaveOne: (() -> Unit)?,
) {
    val current = draft ?: field.value
    val name = field.label.ifEmpty { field.key } + if (field.inherited) " · inherited" else ""
    when (field.kind) {
        "boolean" -> {
            val checked = (current as? JsonPrimitive)?.booleanOrNull
                ?: (draft as? JsonPrimitive)?.booleanOrNull ?: false
            SettingsRow(
                title = field.label.ifEmpty { field.key },
                subtitle = listOfNotNull(field.help, "Inherited".takeIf { field.inherited })
                    .joinToString(" · ").ifEmpty { null },
                onClick = if (field.writable && !busy) ({ onEdit(JsonPrimitive(!checked), null) }) else null,
            ) {
                Switch(
                    checked = checked,
                    onCheckedChange = if (field.writable) ({ onEdit(JsonPrimitive(it), null) }) else null,
                    enabled = field.writable && !busy,
                )
            }
        }
        "choice" -> {
            val options = field.choices.orEmpty()
            val selected = (current as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            PopUpRow(
                title = name,
                options = options,
                selected = selected,
                label = { it.ifEmpty { "Choose…" } },
                subtitle = { _ -> field.help },
                choose = { onEdit(JsonPrimitive(it), null) },
            )
        }
        else -> if (!field.writable) {
            // Often a whole sentence, so it goes under the name instead of beside it.
            SettingsRow(name, subtitle = listOfNotNull(fieldEditText(field).ifEmpty { "—" }, field.help).joinToString("\n"))
        } else {
            val text = if (draft == null) fieldEditText(field) else (draft as? JsonPrimitive)?.contentOrNull.orEmpty()
            val secret = field.kind == "secret"
            NamedField(
                name,
                value = text,
                onValueChange = { edit ->
                    if (secret) {
                        onEdit(JsonPrimitive(edit), null)
                    } else {
                        val value = fieldJsonValue(field, edit)
                        // Keep the keystroke when the field rejects it, and explain inline instead of sending.
                        onEdit(value ?: JsonPrimitive(edit), if (value == null) invalidText(field) else null)
                    }
                },
                placeholder = if (draft is JsonNull) "Default" else "",
                note = field.help,
                problem = invalid,
                enabled = !busy,
                singleLine = field.kind != "text" || !text.contains('\n'),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = if (field.kind == "integer") {
                    KeyboardOptions(keyboardType = KeyboardType.Number)
                } else {
                    KeyboardOptions.Default
                },
            ) {
                // An empty value already is the default.
                if (field.nullable && !field.inherited && fieldEditText(field).isNotEmpty() && draft !is JsonNull) {
                    TextButton(onClick = onRestoreDefault, enabled = !busy) { Text("Restore Default") }
                }
                // Unmodified fields are never sent: retyping the current value hides its Save again.
                val changed = draft != null && draft != field.value
                if (changed && invalid == null && onSaveOne != null) {
                    val reconnect = if (field.reconnect) " (reconnects clients)" else ""
                    TextButton(onClick = onSaveOne, enabled = !busy) { Text("Save$reconnect") }
                }
            }
        }
    }
}

private fun invalidText(field: BouncerField): String = when (field.kind) {
    "integer" -> "Enter a number" +
        (listOfNotNull(field.min?.let { "≥ $it" }, field.max?.let { "≤ $it" }).joinToString(" ").ifEmpty { "" }) + "."
    "choice" -> "Choose one of the offered values."
    else -> "This value is not accepted."
}

/** One server-offered action with its labeled argument entry; never a raw command. */
@Composable
private fun ActionRow(
    action: BouncerAction,
    argument: String,
    busy: Boolean,
    onArgument: (String) -> Unit,
    onRun: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter)) {
        if (action.argument != null) {
            OutlinedTextField(
                value = argument,
                onValueChange = onArgument,
                label = { Text(action.label) },
                placeholder = { Text(action.argument) },
                singleLine = true,
                enabled = !busy,
                visualTransformation = if (action.secret) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val effects = listOfNotNull(
            "reconnects".takeIf { action.reconnect },
            "destructive".takeIf { action.destructive },
        ).joinToString(" · ")
        TextButton(onClick = onRun, enabled = !busy, destructive = action.destructive) {
            Text(if (effects.isEmpty()) action.label else "${action.label} ($effects)")
        }
    }
}

/**
 * State for the Certificates panel, hoisted like [AlertState]. Certificate writes need a sign-in from the last
 * 15 minutes: when the server asks for one, the account password is confirmed and the change goes ahead.
 */
@Stable
private class CertificatesUiState {
    var io: CoroutineScope? = null
    var open by mutableStateOf(false)
    var certs by mutableStateOf<BouncerCertificates?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var networkId by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var confirmation by mutableStateOf<Confirmation?>(null)

    /** Takes the password and finishes the change that waits for it. */
    var passwordNeeded by mutableStateOf<((String) -> Unit)?>(null)

    fun attach(io: CoroutineScope) {
        this.io = io
    }

    fun load(api: SiteApi, selected: String? = networkId) {
        val io = io ?: return
        loading = true
        error = null
        io.launch {
            api.bouncerCertificates(selected).fold(
                onSuccess = { certs = it },
                onFailure = { error = it.message },
            )
            loading = false
        }
    }

    fun ask(
        api: SiteApi,
        alerts: AlertState,
        title: String,
        message: String,
        button: String,
        failure: String,
        perform: suspend () -> Result<*>,
    ) {
        confirmation = Confirmation(title, message, button) { run(api, alerts, failure, perform) }
    }

    private fun run(api: SiteApi, alerts: AlertState, failure: String, perform: suspend () -> Result<*>) {
        val io = io ?: return
        io.launch {
            busy = true
            perform().fold(
                onSuccess = { load(api) },
                onFailure = { error ->
                    if (error is SiteApiError.ReauthRequired) {
                        passwordNeeded = { password ->
                            run(api, alerts, failure) {
                                val confirmed = api.confirmPassword(password)
                                if (confirmed.isSuccess) perform() else confirmed
                            }
                        }
                    } else {
                        alerts.show(failure, error.message)
                    }
                },
            )
            busy = false
        }
    }
}

@Composable
private fun rememberCertificatesUiState(): CertificatesUiState {
    val ui = remember { CertificatesUiState() }
    ui.attach(rememberCoroutineScope())
    return ui
}

/** The Certificates panel as lazy rows; mounted only when the server advertises the certificate contract. */
private fun LazyListScope.certificatesSection(
    api: SiteApi,
    bouncer: Bouncer,
    alerts: AlertState,
    ui: CertificatesUiState,
    skew: Long,
) {
    settingsSection(
        key = "certificates",
        header = "Access · Certificates",
        footer = "Log in over TLS and run *certauth Add on that connection first; confirm its fingerprint here to " +
            "finish enrolling it. The outbound identity is per network: staging a replacement leaves the active " +
            "fingerprint working until you activate it — register the new fingerprint with network services " +
            "first. Revoking locally never removes a service-side registration.",
        rows = buildList<@Composable () -> Unit> {
            add {
                SettingsRow(
                    if (ui.open) "Hide Certificates" else "Show Certificates",
                    subtitle = if (ui.open) null else "Client login certificates and per-network SASL EXTERNAL.",
                    onClick = {
                        ui.open = !ui.open
                        if (ui.open) {
                            if (ui.networkId == null) ui.networkId = bouncer.networks.firstOrNull()?.id
                            ui.load(api, ui.networkId)
                        }
                    },
                )
            }
            if (!ui.open) return@buildList
            if (bouncer.networks.isNotEmpty()) {
                add {
                    PopUpRow(
                        title = "Network",
                        options = bouncer.networks.map { it.id },
                        selected = ui.networkId ?: bouncer.networks.first().id,
                        label = { id -> bouncer.networks.firstOrNull { it.id == id }?.name ?: "Choose…" },
                        choose = { ui.networkId = it; ui.load(api, it) },
                    )
                }
            }
            val current = ui.certs
            when {
                ui.loading && current == null -> add {
                    SettingsRow("Loading…", titleColor = LocalFiberIrcColors.current.textSecondary)
                }
                ui.error != null && current == null -> add {
                    SettingsRow(ui.error ?: "Couldn't load certificates", titleColor = LocalFiberIrcColors.current.error)
                }
                current != null -> {
                    for (cert in current.inbound) {
                        add {
                            Column(Modifier.fillMaxWidth()) {
                                SettingsRow(
                                    title = cert.fingerprint.ifEmpty { cert.id },
                                    subtitle = listOf(
                                        cert.status.ifEmpty { null },
                                        "expires ${relativeTime(cert.expiresMs, skew)}".takeIf { cert.expiresMs > 0 },
                                    ).filterNotNull().joinToString(" · ").ifEmpty { null },
                                )
                                CopyFingerprint(cert.fingerprint)
                                if (cert.status == "pending") {
                                    TextButton(
                                        onClick = {
                                            ui.ask(api, alerts, 
                                                "Confirm This Certificate?",
                                                "Only confirm the fingerprint of a connection you opened. " +
                                                    "SASL EXTERNAL can then log in with it.",
                                                "Confirm", "Certificate not confirmed",
                                            ) { api.confirmInboundCert(cert.id) }
                                        },
                                        enabled = !ui.busy,
                                    ) { Text("Confirm") }
                                }
                                TextButton(
                                    onClick = {
                                        ui.ask(api, alerts, 
                                            "Remove This Certificate?",
                                            "Sessions using it drop, including a racing reattach. Other logins keep working.",
                                            "Remove", "Certificate not removed",
                                        ) { api.removeInboundCert(cert.id) }
                                    },
                                    enabled = !ui.busy,
                                    destructive = true,
                                ) { Text("Remove") }
                            }
                        }
                    }
                    val outbound = current.outbound
                    if (outbound != null) {
                        if (!outbound.available) {
                            val shown = ui.networkId ?: bouncer.networks.firstOrNull()?.id
                            val managed = bouncer.networks.any { it.id == shown && it.managed }
                            add {
                                SettingsRow(
                                    if (managed) "No Certificate Needed" else "Certificates Not Available Yet",
                                    subtitle = if (managed) {
                                        "IRC Fiber signs you in by itself, so this network needs no certificate."
                                    } else {
                                        "This network has to be connected over TLS and check the server's certificate. Under Advanced, " +
                                            "choose the network and run “Check the server's certificate on the next connection”. " +
                                            "You can still revoke or discard a stored key."
                                    },
                                )
                            }
                        }
                        val active = outbound.active
                        if (active != null) {
                            add {
                                SettingsRow(
                                    "Active Fingerprint",
                                    value = null,
                                    subtitle = "${active.fingerprint}\nexpires ${relativeTime(active.expiresMs, skew)}"
                                        .takeIf { active.expiresMs > 0 } ?: active.fingerprint,
                                )
                                CopyFingerprint(active.fingerprint)
                            }
                        }
                        val pending = outbound.pending
                        if (pending != null) {
                            add {
                                SettingsRow(
                                    "Staged Fingerprint",
                                    subtitle = "Register ${pending.fingerprint} with network services first, " +
                                        "then activate. The active fingerprint keeps working until then.",
                                )
                                CopyFingerprint(pending.fingerprint)
                            }
                            add {
                                TextButton(
                                    onClick = {
                                        val net = ui.networkId ?: bouncer.networks.firstOrNull()?.id ?: return@TextButton
                                        ui.ask(api, alerts, 
                                            "Activate Staged Certificate?",
                                            "Attached sockets reconnect under the new identity.",
                                            "Activate", "Certificate not activated",
                                        ) {
                                            api.bouncerOutboundCert("activate", net, outbound.revision, pending.generation)
                                        }
                                    },
                                    enabled = !ui.busy,
                                ) { Text("Activate (reconnects)") }
                            }
                            add {
                                TextButton(
                                    onClick = {
                                        val net = ui.networkId ?: bouncer.networks.firstOrNull()?.id ?: return@TextButton
                                        ui.ask(api, alerts, 
                                            "Discard Staged Certificate?",
                                            "The staged replacement is dropped; the active fingerprint is unaffected.",
                                            "Discard", "Certificate not discarded",
                                        ) {
                                            api.bouncerOutboundCert("discard", net, outbound.revision, pending.generation)
                                        }
                                    },
                                    enabled = !ui.busy,
                                    destructive = true,
                                ) { Text("Discard") }
                            }
                        } else if (outbound.available) {
                            add {
                                TextButton(
                                    onClick = {
                                        val net = ui.networkId ?: bouncer.networks.firstOrNull()?.id ?: return@TextButton
                                        ui.ask(api, alerts, 
                                            if (active == null) "Generate Certificate?" else "Generate Replacement?",
                                            "Stages a new fingerprint. Nothing changes until you activate it.",
                                            "Generate", "Certificate not generated",
                                        ) { api.bouncerOutboundCert("generate", net, outbound.revision) }
                                    },
                                    enabled = !ui.busy,
                                ) { Text(if (active == null) "Generate Certificate" else "Generate Replacement") }
                            }
                        }
                        if (active != null) {
                            add {
                                TextButton(
                                    onClick = {
                                        val net = ui.networkId ?: bouncer.networks.firstOrNull()?.id ?: return@TextButton
                                        ui.ask(api, alerts, 
                                            "Revoke Active Certificate?",
                                            "The local key is destroyed and sockets re-authenticate without it. " +
                                                "Network services still list the fingerprint until you remove it there.",
                                            "Revoke", "Certificate not revoked",
                                        ) {
                                            api.bouncerOutboundCert("revoke", net, outbound.revision, active.generation)
                                        }
                                    },
                                    enabled = !ui.busy,
                                    destructive = true,
                                ) { Text("Revoke") }
                            }
                        }
                        if (outbound.available && active != null) {
                            add {
                                TextButton(
                                    onClick = {
                                        val net = ui.networkId ?: bouncer.networks.firstOrNull()?.id ?: return@TextButton
                                        ui.ask(api, alerts, 
                                            "Rewrap Keys?",
                                            "Re-seals the stored key without changing the fingerprint.",
                                            "Rewrap", "Keys not rewrapped",
                                        ) { api.bouncerOutboundCert("rewrap", net, outbound.revision, active.generation) }
                                    },
                                    enabled = !ui.busy,
                                ) { Text("Rewrap Keys") }
                            }
                        }
                    }
                }
            }
        },
    )
}

/** The pending certificate change's confirmation, at the screen root. */
@Composable
private fun CopyFingerprint(fingerprint: String) {
    val context = LocalContext.current
    if (fingerprint.isNotBlank()) TextButton(onClick = { copySensitive(context, "Fingerprint", fingerprint) }) {
        Text("Copy fingerprint")
    }
}

@Composable
private fun CertificatesConfirmDialog(ui: CertificatesUiState) {
    val confirmation = ui.confirmation ?: return
    ConfirmDialog(confirmation) { ui.confirmation = null }
}

@Composable
private fun CertificatesPasswordDialog(ui: CertificatesUiState) {
    val proceed = ui.passwordNeeded ?: return
    var password by remember(proceed) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { ui.passwordNeeded = null },
        title = { Text("Confirm It's You") },
        text = {
            AlertMessage("Enter your IRC Fiber password to make this change. No password? Sign out and in again instead.")
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = { TextButton(onClick = { ui.passwordNeeded = null }) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                onClick = {
                    ui.passwordNeeded = null
                    proceed(password)
                },
                enabled = password.isNotEmpty(),
            ) { Text("Confirm") }
        },
    )
}
