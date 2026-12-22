package com.kevinpostal.fiberirc.ui.management

import androidx.compose.runtime.Composable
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
    val readOnly = network?.systemManaged == true
    val scope = rememberCoroutineScope()
    val colors = LocalFiberIrcColors.current

    fun finish() {
        onSaved()
        onClose()
    }

    fun save() {
        if (saving) return
        form.validationError?.let { errorText = it; return }
        val snapshot = form
        saving = true
        scope.launch {
            val result = if (network != null) {
                val changes = snapshot.changes(original)
                if (changes.isEmpty()) Result.success(Unit) else api.updateNetwork(network.id, changes).map { }
            } else {
                api.createNetwork(snapshot.createBody).map { }
            }
            saving = false
            result.fold({ finish() }, { errorText = it.message ?: it.toString() })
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
            if (!readOnly) NavTextButton("Save", { save() }, Modifier.testTag("networkEditorSave"), prominent = true, enabled = !saving)
        },
    ) {
        settingsSection(
            key = "server",
            header = "Server",
            footer = if (readOnly) "Managed by IRC Fiber." else errorText,
            footerColor = if (readOnly) null else colors.error,
            rows = listOf(
                { FormRow(form.name, { form = form.copy(name = it) }, label = "Name", enabled = !readOnly, words = true, tag = "networkEditor.name") },
                { FormRow(form.host, { form = form.copy(host = it) }, label = "Hostname", enabled = !readOnly, keyboard = KeyboardType.Uri, tag = "networkEditor.host") },
                { FormRow(form.port, { form = form.copy(port = it) }, label = "Port", enabled = !readOnly, keyboard = KeyboardType.Number, tag = "networkEditor.port") },
                { SettingsSwitchRow("Use TLS", form.tls, enabled = !readOnly, tint = Brand.switchGreen) { form = form.copy(tls = it) } },
                { FormRow(form.serverPass, { form = form.copy(serverPass = it) }, label = "Server Password", enabled = !readOnly, secure = true, tag = "networkEditor.serverPass") },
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
                add { SettingsSwitchRow("SASL Authentication", form.sasl, enabled = !readOnly, tint = Brand.switchGreen) { form = form.copy(sasl = it) } }
                if (form.sasl) {
                    add { FormRow(form.saslUsername, { form = form.copy(saslUsername = it) }, label = "SASL Username", enabled = !readOnly, keyboard = KeyboardType.Ascii, tag = "networkEditor.saslUsername") }
                    add { FormRow(form.saslPassword, { form = form.copy(saslPassword = it) }, label = "SASL Password", enabled = !readOnly, secure = true, tag = "networkEditor.saslPassword") }
                }
                add { FormRow(form.nspass, { form = form.copy(nspass = it) }, label = "NickServ Password", enabled = !readOnly, secure = true, tag = "networkEditor.nspass") }
            },
        )
        settingsSection(
            key = "autojoin",
            header = "Auto-join Channels",
            rows = listOf(
                {
                    FormRow(
                        form.autoJoin, { form = form.copy(autoJoin = it) }, enabled = !readOnly,
                        placeholder = "#channel, #another", keyboard = KeyboardType.Ascii,
                        alignEnd = false, tag = "networkEditor.autoJoin",
                    )
                },
            ),
        )
        settingsSection(
            key = "commands",
            header = "Commands on Connect",
            rows = listOf(
                {
                    FormRow(
                        form.commands, { form = form.copy(commands = it) }, enabled = !readOnly,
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
