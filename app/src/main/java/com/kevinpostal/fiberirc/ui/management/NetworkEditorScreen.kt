package com.kevinpostal.fiberirc.ui.management

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.kevinpostal.fiberirc.data.api.networks
import com.kevinpostal.fiberirc.data.api.fields
import com.kevinpostal.fiberirc.data.api.reconnectNetwork
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import com.kevinpostal.fiberirc.ui.shell.BufferLink
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.kevinpostal.fiberirc.data.api.NetworkInfo
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.createNetwork
import com.kevinpostal.fiberirc.data.api.deleteNetwork
import com.kevinpostal.fiberirc.data.api.updateNetwork
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.settings.ConfirmDialog
import com.kevinpostal.fiberirc.ui.settings.Confirmation
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.SettingsSwitchRow
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.shell.NetworkPrefill
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/**
 * Add a Network ([network] null, or [prefill] from an `irc(s)://` link) and Edit Connection (ports
 * `NetworkEditorViewController`): the network's server, identity, authentication, auto-join channels and connect
 * commands in inset grouped cards with borderless label/value rows. Save POSTs a new network or PATCHes only the
 * changed keys, then runs [onSaved] (the session's `syncNetworks`) and [onClose]; a server error shows its message
 * under the Server section. Editing adds a confirmed Delete row; a network IRC Fiber manages (`systemManaged`) is
 * read-only, with no Save or Delete.
 */
@Composable
fun NetworkEditorScreen(
    api: SiteApi,
    network: NetworkInfo?,
    onSaved: () -> Unit,
    onClose: () -> Unit,
    prefill: NetworkPrefill? = null,
    client: com.kevinpostal.fiberirc.data.irc.IrcClient? = null,
) {
    val original = remember(network, prefill) {
        when {
            network != null -> NetworkForm.from(network)
            prefill != null -> NetworkForm.fromLink(prefill)
            else -> NetworkForm()
        }
    }
    var form by remember(original) { mutableStateOf(original) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val readOnly = network?.systemManaged == true || form.host.trim().trimEnd('.').equals("irc.ircfiber.com", true)
    var reveal by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var managed by remember { mutableStateOf<NetworkInfo?>(null) }
    LaunchedEffect(api) {
        username = api.me().getOrNull()?.username.orEmpty()
        if (network == null) managed = api.networks().getOrNull()?.firstOrNull { it.systemManaged == true }
    }
    val scope = rememberCoroutineScope()
    val colors = LocalFiberIrcColors.current

    fun finish() {
        onSaved()
        onClose()
    }

    fun save() {
        if (saving) return
        val parsed = form.normalized()
        val snapshot = if (readOnly || parsed.host.equals("irc.ircfiber.com", true)) {
            val nick = username.ifEmpty { original.nick }
            parsed.copy(host = "irc.ircfiber.com", port = "6697", tls = true, storedTLS = "required",
                nick = nick, realName = nick, routing = null,
                autoJoin = (NetworkForm.channels(parsed.autoJoin) + listOf("#support", "#ircfiber")).distinct().joinToString(", "))
        } else parsed
        snapshot.validationError?.let { errorText = it; return }
        saving = true
        scope.launch {
            val result = if (network != null) {
                val changes = snapshot.changes(original)
                if (changes.isEmpty()) Result.success(Unit) else api.updateNetwork(network.id, changes).map { }
            } else {
                api.createNetwork(snapshot.createBody).map { }
            }
            saving = false
            result.fold({
                if (network != null && !readOnly && original.nick != snapshot.nick && client != null &&
                    client.settings.networkId == network.id && client.upstreamConnected && client.nick != snapshot.nick) {
                    client.switchNickname(snapshot.nick)
                }
                finish()
            }, { errorText = it.message ?: it.toString() })
        }
    }

    fun delete() {
        val n = network ?: return
        saving = true
        scope.launch {
            val result = api.deleteNetwork(n.id)
            saving = false
            result.fold({ finish() }, { e ->
                errorText = if (e is SiteApiError.Server && e.code == 403) "IRC Fiber manages this network; it can't be deleted."
                else e.message ?: e.toString()
            })
        }
    }

    SettingsScaffold(
        title = if (network == null) "Add Network" else "Edit Connection",
        onBack = onClose,
        navigation = { NavCloseButton(onClose) },
        actions = {
            NavTextButton(if (network == null) "Join network" else "Save", { save() }, Modifier.testTag("networkEditorSave"), prominent = true, enabled = !saving)
        },
    ) {
        if (network == null) item {
            NetworkCatalog(api, managed, username, form, { form = it }) {
                if (!saving) {
                    saving = true
                    scope.launch {
                        val fiber = managed
                        val result = if (fiber == null) api.postJson("api/networks/default-fiber", fields()).map { }
                            else if (fiber.connected == true) Result.success(Unit) else api.reconnectNetwork(fiber.id)
                        saving = false
                        result.fold({
                            finish()
                            if (fiber != null) AppRouter.open(BufferLink.Join(fiber.id, "#ircfiber"))
                        }, { errorText = it.message })
                    }
                }
            }
        }
        settingsSection(
            key = "server",
            header = "Server",
            footer = errorText ?: if (readOnly) "Managed by IRC Fiber. Identity and TLS are fixed." else null,
            footerColor = if (readOnly) null else colors.error,
            rows = listOf(
                { FormRow(form.name, { form = form.copy(name = it) }, label = "Name", words = true, tag = "networkEditor.name") },
                { FormRow(form.host, { form = form.copy(host = it) }, label = "Hostname or IRC URL", enabled = network?.systemManaged != true, keyboard = KeyboardType.Uri, tag = "networkEditor.host") },
                { FormRow(form.port, { form = form.copy(port = it) }, label = "Port", enabled = !readOnly, keyboard = KeyboardType.Number, tag = "networkEditor.port") },
                { SettingsSwitchRow("Use TLS", form.tls, enabled = !readOnly, tint = Brand.switchGreen) { form = form.copy(tls = it) } },
                { FormRow(form.serverPass, { form = form.copy(serverPass = it) }, label = "Server Password", enabled = !readOnly, secure = !reveal, tag = "networkEditor.serverPass") },
            ),
        )
        settingsSection(
            key = "identity",
            header = "Identity",
            rows = listOf(
                { FormRow(form.nick, { form = form.copy(nick = it) }, label = "Nickname", enabled = !readOnly, keyboard = KeyboardType.Ascii, tag = "networkEditor.nick") },
                { FormRow(form.realName, { form = form.copy(realName = it) }, label = "Real Name", enabled = !readOnly, words = true, tag = "networkEditor.realName") },
                { FormRow(form.ident, { form = form.copy(ident = it) }, label = "Username", enabled = !readOnly, keyboard = KeyboardType.Ascii, tag = "networkEditor.ident") },
            ),
        )
        settingsSection(
            key = "auth",
            header = "Authentication",
            rows = buildList<@Composable () -> Unit> {
                add { SettingsSwitchRow("Reveal passwords", reveal, tint = Brand.switchGreen) { reveal = it } }
                if (!readOnly) add {
                    val method = if (form.sasl) form.storedSASL?.takeUnless { it == "none" } ?: "plain" else "none"
                    com.kevinpostal.fiberirc.ui.settings.PopUpRow(title = "SASL Authentication",
                        options = listOf("none", "plain", "external", "scramSha256"), selected = method,
                        label = { if (it == "scramSha256") "SCRAM-SHA-256" else it.uppercase() },
                        choose = { form = form.copy(sasl = it != "none", storedSASL = it) })
                }
                if (!readOnly) {
                    add { FormRow(form.operUsername, { form = form.copy(operUsername = it) }, label = "Oper username") }
                    add { FormRow(form.operPassword, { form = form.copy(operPassword = it) }, label = "Oper password", secure = !reveal) }
                }
                if (form.sasl) {
                    add { FormRow(form.saslUsername, { form = form.copy(saslUsername = it) }, label = "SASL Username", enabled = !readOnly, keyboard = KeyboardType.Ascii, tag = "networkEditor.saslUsername") }
                    add { FormRow(form.saslPassword, { form = form.copy(saslPassword = it) }, label = "SASL Password", enabled = !readOnly, secure = !reveal, tag = "networkEditor.saslPassword") }
                }
                add { FormRow(form.nspass, { form = form.copy(nspass = it) }, label = "NickServ Password", enabled = !readOnly, secure = !reveal, tag = "networkEditor.nspass") }
            },
        )
        settingsSection(
            key = "autojoin",
            header = "Auto-join Channels",
            rows = listOf(
                {
                    FormRow(
                        form.autoJoin, { form = form.copy(autoJoin = it) },
                        placeholder = "#channel, #another", keyboard = KeyboardType.Ascii,
                        alignEnd = false, tag = "networkEditor.autoJoin",
                    )
                },
            ),
        )
        settingsSection(key = "delay", rows = listOf({
            FormRow(form.delay, { form = form.copy(delay = it) }, label = "Auto-join delay (0–300 s)", keyboard = KeyboardType.Number)
        }))
        item { NetworkRouting(api, network, form, readOnly) { form = form.copy(routing = it) } }
        settingsSection(
            key = "commands",
            header = "Commands on Connect",
            rows = listOf(
                {
                    FormRow(
                        form.commands, { form = form.copy(commands = it) },
                        singleLine = false, mono = true, tag = "networkEditor.commands",
                    )
                },
            ),
        )
        if (network != null && !readOnly) {
            settingsSection(
                key = "delete",
                rows = listOf(
                    {
                        SettingsRow(
                            "Delete Network",
                            modifier = Modifier.testTag("networkEditor.delete"),
                            titleColor = colors.error,
                            centered = true,
                            onClick = { if (!saving) confirmingDelete = true },
                        )
                    },
                ),
            )
        }
    }

    ConfirmDialog(
        if (confirmingDelete && network != null) Confirmation(
            title = "Delete ${network.name}?",
            message = "The network and its channels are removed from your account.",
            button = "Delete",
            perform = ::delete,
        ) else null,
        onDismiss = { confirmingDelete = false },
    )
}
