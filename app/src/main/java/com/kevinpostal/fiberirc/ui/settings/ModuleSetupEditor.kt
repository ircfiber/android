package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import com.kevinpostal.fiberirc.ui.actions.serviceInput
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** A setup is a batch of advertised module edits, not a list of IRC commands. */
@Composable internal fun ModuleSetupEditor(api: SiteApi, config: BouncerConfig, network: String?, module: String,
                                          ui: AdvancedUiState, saved: (BouncerConfig) -> Unit) {
    val setup = config.setup ?: return
    val scope = ui.io ?: return
    val edits = ui.setupEdits
    var review by remember { mutableStateOf<Confirmation?>(null) }
    var status by remember { mutableStateOf("") }
    var auth by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    val busy = ui.busy || ui.loading
    val query = buildMap {
        put("scope", config.scope); put("module", module)
        if (config.scope == "network" && network != null) put("networkId", network)
    }
    fun ask(label: String, action: String) {
        if (busy || review != null) return
        val batch = if (action == "deleteSetup") emptyList() else edits
        val summary = batch.joinToString("\n") { "${it.str("key")} · ${it.str("clientId")} ${it.str("networkId")}" }
        review = Confirmation("$label · $module", "${query.values.joinToString(" · ")}\n$summary\nPrivate arguments are hidden. This does not send IRC commands directly.", label) {
            if (!ui.busy && !ui.loading && ui.config === config && ui.module == module && ui.network == network) {
                val body = buildJsonObject {
                    for ((key, value) in query) put(key, value)
                    put("expectedRevision", config.revision); put("action", action); put("confirmed", true)
                    put("edits", JsonArray(batch))
                }
                ui.busy = true
                scope.launch {
                    api.request("POST", listOf("api", "me", "bouncer", "config"), query, body).decodeAs(BouncerConfig.serializer()).fold({
                        status = "Saved."; saved(it)
                    }, { error ->
                        auth = error is SiteApiError.ReauthRequired
                        conflict = error is SiteApiError.Conflict
                        status = if (conflict) "Changed elsewhere. Compare the saved setup before retrying." else error.message.orEmpty()
                    })
                    ui.busy = false
                }
            }
        }
    }
    Column(Modifier.padding(12.dp)) {
        Text("${if (config.enabled) "Active" else "Off"} · ${if (setup.saved) "Saved setup" else "No saved setup"}")
        if (status.isNotEmpty()) Text(status)
        if (setup.stale || !config.writable || config.revision.isBlank()) {
            Text(if (setup.stale) "Setup changed. Reload before editing." else "This setup is read only.")
            return@Column
        }
        if (auth) {
            val password = serviceInput("Current password", secret = true)
            ServiceButton("Confirm identity", !busy && password.isNotEmpty()) {
                ui.busy = true
                scope.launch {
                    api.confirmPassword(password).fold({ auth = false; status = "Confirmed. Review again to retry." }, { status = it.message.orEmpty() })
                    ui.busy = false
                }
            }
        }
        if (conflict) {
            var fresh by remember { mutableStateOf<BouncerConfig?>(null) }
            LaunchedEffect(config) { fresh = api.bouncerConfig(config.scope, network, module = module).getOrNull() }
            fresh?.let { latest ->
                val changed = latest.setup?.values.orEmpty().keys.union(setup.values.keys).filter { latest.setup?.values?.get(it) != setup.values[it] }
                Text("Changed fields: ${changed.joinToString().ifBlank { "rules or access" }}")
                ServiceButton("Discard draft and reload") { saved(latest) }
            }
        }
        val options = setup.actions.filterNot { it.key == "hide" || it.key == "showChannel" }
        val selected = options.firstOrNull { it.key == ui.rule } ?: options.firstOrNull()
        @Composable fun input(key: String, label: String, secret: Boolean = false): String {
            val value = ui.ruleInputs[key].orEmpty()
            androidx.compose.material3.OutlinedTextField(value, { text ->
                if (text.none { it == '\r' || it == '\n' || it == '\u0000' }) ui.ruleInputs = ui.ruleInputs + (key to text)
            }, enabled = !busy, singleLine = true, label = { Text(label) },
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                else androidx.compose.ui.text.input.VisualTransformation.None)
            return value
        }
        selected?.let { option ->
            PopUpRow("Edit rule", options, option, { it.label.ifBlank { it.key } }) { ui.rule = it.key }
            key(option, edits.size) {
                val argument = option.argument?.let { input(option.key, it, option.secret) }
                ServiceButton("Add to draft", !busy && (argument == null || argument.isNotBlank())) {
                    ui.setupEdits = edits + fields("key" to option.key, "argument" to argument)
                    ui.ruleInputs = ui.ruleInputs - option.key
                }
            }
        }
        if (module == "chanfilter") for (target in setup.views) {
            val client = target.str("clientId")
            val key = "$client:${target.str("networkId")}"
            val room = input(key, "Channel for $client · ${target.str("networkId")}")
            val action = if (room in target.strings("hidden")) "showChannel" else "hide"
            if (setup.actions.any { it.key == action }) ServiceButton(if (action == "hide") "Hide on $client" else "Show on $client",
                !busy && room.startsWith('#') && target.str("revision").isNotBlank()) {
                ui.setupEdits = edits + fields("key" to action, "argument" to room, "clientId" to client,
                    "networkId" to target.str("networkId"), "revision" to target.str("revision"))
                ui.ruleInputs = ui.ruleInputs - key
            }
        }
        if (edits.isNotEmpty()) {
            Text("Draft: ${edits.joinToString { it.str("key") }}")
            ServiceButton("Undo last edit", !busy) { ui.setupEdits = edits.dropLast(1) }
        }
        val hasInput = ui.ruleInputs.values.any { it.isNotEmpty() }
        if (hasInput) Text("Add your changes to the draft or clear the inputs before saving.")
        val ready = !busy && !auth && !conflict && !hasInput
        if (config.enabled) ServiceButton("Apply setup", ready && edits.isNotEmpty()) { ask("Apply setup", "applySetup") }
        else {
            ServiceButton("Save for later", ready && edits.isNotEmpty()) { ask("Save for later", "saveSetup") }
            ServiceButton("Enable setup", ready && (edits.isNotEmpty() || setup.saved)) { ask("Enable setup", "activateSetup") }
            if (setup.saved) ServiceButton("Delete saved setup", ready && edits.isEmpty()) { ask("Delete saved setup", "deleteSetup") }
        }
    }
    ConfirmDialog(review) { review = null }
}
