package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.prefs.NotificationPolicyStore
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

internal enum class DeliveryPanel(val label: String) {
    MATRIX("Delivery matrix"), QUIET("Quiet hours and exceptions"), PRIVACY("Content, grouping and email"),
    NETWORKS("Channel & network overrides"), HEALTH("Delivery health"), TRACES("Why was I notified?")
}

private fun nested(key: String, value: JsonElement) = JsonObject(mapOf(key to value))
private fun patch(section: String, field: String, value: JsonElement) = nested(section, nested(field, value))
private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

@Composable
internal fun DeliverySettings(api: SiteApi, store: NotificationPolicyStore, view: NotificationPolicyView, panel: DeliveryPanel,
                              bufferPrefs: com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore?, onSessions: () -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val policy = view.policy
    var target by remember { mutableStateOf("account") }
    val targets = remember(view.clientsMeta) { listOf("account") + view.clientsMeta.map { it.ref } }
    val selected = target.takeIf { it in targets } ?: "account"
    var info by remember { mutableStateOf<List<JsonObject>?>(null) }
    var networks by remember { mutableStateOf<List<NetworkInfo>?>(null) }
    val cooling = remember { mutableStateMapOf<String, Boolean>() }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { alerts.show("Couldn’t complete request", e) }
            finally { busy = false }
        }
    }
    fun save(change: JsonObject) = perform { store.patchPolicy(change) }
    LaunchedEffect(panel, reload) {
        message = "Loading…"
        try {
            when (panel) {
                DeliveryPanel.NETWORKS -> networks = api.networks().getOrThrow()
                DeliveryPanel.HEALTH -> info = api.getJson("api/me/notifications/health").getOrThrow().jsonObject.objects("targets")
                DeliveryPanel.TRACES -> info = api.getJson("api/me/notifications/traces", mapOf("limit" to "20")).getOrThrow().jsonArray.filterIsInstance<JsonObject>()
                else -> Unit
            }
            message = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = e.message ?: "Couldn’t load settings" }
    }
    SettingsScaffold(panel.label, back) {
        when (panel) {
            DeliveryPanel.MATRIX -> {
                settingsSection("target", rows = listOf({
                    PopUpRow("Editing", targets, selected, { ref ->
                        when (ref) {
                            "account" -> "Account"
                            "web" -> "All browsers"
                            else -> view.clientsMeta.firstOrNull { it.ref == ref }?.let { "${it.label} · ${it.kind}" } ?: ref
                        }
                    }) { target = it }
                }))
                val overrides = policy.clients[selected]
                if (selected != "account" && overrides != null) settingsSection("reset", rows = listOf({
                    SettingsRow("Reset to account defaults", subtitle = "Includes this client’s snooze.", onClick = {
                        perform { store.patchClient(selected, buildJsonObject {
                            put("cells", JsonObject(overrides.cells.keys.associateWith { JsonNull })); put("snoozeUntil", JsonNull)
                        }) }
                    })
                }))
                for (cls in NOTIFY_CLASSES) {
                    val columns = when (selected) {
                        "account" -> listOf("desktop", "mobile", "sound") + if (cls == "dm" || cls == "mention") listOf("email") else emptyList()
                        "web" -> listOf("desktop", "sound")
                        else -> listOf("mobile", "sound")
                    }
                    val alert = columns.any { it in listOf("desktop", "mobile") && policy.resolveCell(selected, cls, it) }
                    settingsSection(cls, header = notifyClassTitle(cls), footer = if (alert) null else "Sound needs a desktop or mobile alert.", rows = columns.map { transport ->
                        {
                            val enabled = policy.resolveCell(selected, cls, transport)
                            val label = transport.replaceFirstChar { it.uppercase() } + when {
                                selected == "account" -> ""
                                policy.overrides(selected, cls, transport) -> " · Override"
                                else -> " · Inherited"
                            }
                            SettingsSwitchRow(label, enabled, enabled = !busy && (transport != "sound" || alert) &&
                                (transport != "email" || enabled || view.capabilities.email.available)) { value ->
                                if (selected == "account") save(nested("matrix", patch(cls, transport, JsonPrimitive(value))))
                                else perform {
                                    val cell = if (policy.accountCell(cls, transport) == value) JsonNull else JsonPrimitive(value)
                                    store.patchClient(selected, patch("cells", "$cls.$transport", cell))
                                }
                            }
                        }
                    })
                }
            }
            DeliveryPanel.QUIET -> item { QuietEditor(policy.quiet, busy, ::save) }
            DeliveryPanel.PRIVACY -> {
                val presentation = policy.presentation
                settingsSection("presentation", header = "Delivery & privacy", rows = listOf(
                    { PopUpRow("Content preview", listOf("full", "sender", "none"), presentation.preview,
                        { when (it) { "full" -> "Full message"; "sender" -> "Sender only"; else -> "Hide content" } }) {
                        save(patch("presentation", "preview", JsonPrimitive(it)))
                    } },
                    { PopUpRow("Group alerts", listOf(0, 30, 120), presentation.coalesceSec,
                        { when (it) { 0 -> "Off"; 30 -> "30 seconds"; else -> "2 minutes" } }) {
                        save(patch("presentation", "coalesceSec", JsonPrimitive(it)))
                    } },
                    { SettingsSwitchRow("Dismiss when read", presentation.autoDismiss, enabled = !busy) {
                        save(patch("presentation", "autoDismiss", JsonPrimitive(it)))
                    } },
                ))
                val email = policy.email
                val capability = view.capabilities.email
                settingsSection("email", header = "Email", footer = if (capability.available)
                    "Unread direct messages and mentions only · ${capability.address}. Daily digest uses your account timezone."
                    else "Email is unavailable for this account.", rows = buildList {
                    add { PopUpRow("Email delay", listOf("delay15", "delay60", "daily"), email.mode,
                        { when (it) { "delay15" -> "15 minutes"; "delay60" -> "1 hour"; else -> "Daily digest" } }) {
                        save(patch("email", "mode", JsonPrimitive(it)))
                    } }
                    if (email.mode == "daily") add { PopUpRow("Digest hour", (0..23).toList(), email.dailyHour,
                        { it.toString().padStart(2, '0') + ":00" }) { save(patch("email", "dailyHour", JsonPrimitive(it))) } }
                })
            }
            DeliveryPanel.NETWORKS -> {
                val rows = networks.orEmpty()
                if (bufferPrefs != null) item(key = "overrides") {
                    NotificationOverrides(rows, policy.networks, bufferPrefs, busy) { list -> perform {
                        for (entry in list) {
                            if (entry.buffer == null) store.patchPolicy(patch("networks", entry.network, JsonNull))
                            else bufferPrefs.resetNotifications(entry.network, entry.buffer)
                        }
                    } }
                }
                settingsSection("networks", header = "Network defaults", footer = "Individual chat overrides take precedence. Choose Inherit to reset.", rows = rows.map { net ->
                    { PopUpRow(net.name, listOf("inherit", "all", "muted"), policy.networks[net.id] ?: "inherit",
                        { when (it) { "all" -> "All messages"; "muted" -> "Muted"; else -> "Inherit" } }) {
                        save(patch("networks", net.id, if (it == "inherit") JsonNull else JsonPrimitive(it)))
                    } }
                })
            }
            DeliveryPanel.HEALTH, DeliveryPanel.TRACES -> {
                if (panel == DeliveryPanel.HEALTH) item {
                    SettingsRow("Manage in Sessions", subtitle = "Tests bypass quiet hours, grouping and snooze. One test per destination each minute, five per account per minute.", onClick = onSessions)
                }
                if (info?.isEmpty() == true) item { SettingsRow(if (panel == DeliveryPanel.HEALTH) "No destinations" else "No recent decisions") }
                for ((i, record) in info.orEmpty().withIndex()) item(key = i) {
                    if (panel == DeliveryPanel.TRACES) Trace(record, view)
                    else {
                        val kind = record.string("kind")
                        val transport = when (kind) { "ios", "android" -> "mobile"; else -> kind }
                        val ref = record.string("ref")
                        val label = listOf(record.string("label"), kind).filter(String::isNotBlank).joinToString(" · ")
                        val ok = record.string("lastOkAt").toLongOrNull() ?: 0L
                        val failed = record.string("lastErrAt").toLongOrNull() ?: 0L
                        val detail = listOfNotNull(record.string("state"), record.string("detail").replace('_', ' '),
                            if (ok > 0) "Last delivered: ${Date(ok)}" else null,
                            if (failed > 0 && failed >= ok) "${Date(failed)}: ${record.string("lastErr")}" else null,
                        ).filter { it.isNotEmpty() }.joinToString(" · ")
                        SettingsRow(label, subtitle = detail, value = if (ref in cooling) "Sent" else "Send test", onClick = if (busy || ref in cooling || transport !in listOf("mobile", "desktop", "email", "webpush")) null else ({
                            perform {
                                val response = api.postJson("api/me/notifications/test", buildJsonObject {
                                    put("transport", transport)
                                    if (transport == "mobile") put("client", record.string("ref"))
                                }).getOrThrow().jsonObject
                                cooling[ref] = true
                                scope.launch { kotlinx.coroutines.delay(60_000); cooling.remove(ref); reload++ }
                                alerts.show("Test delivery", "Sent: ${response.string("sent")} · Failed: ${response.string("failed")}")
                            }
                        }))
                    }
                }
            }
        }
        if (panel in listOf(DeliveryPanel.NETWORKS, DeliveryPanel.HEALTH, DeliveryPanel.TRACES)) item {
            SettingsRow("Refresh", subtitle = message, onClick = { reload++ })
        }
    }
    ErrorDialog(alerts)
}

@Composable
private fun Trace(record: JsonObject, view: NotificationPolicyView) {
    var expanded by remember(record) { mutableStateOf(false) }
    val date = record.string("t").toLongOrNull()?.let { Date(it) }
    val summary = listOfNotNull(date?.toString(), record.string("cls"), record.string("stop")).filter { it.isNotEmpty() }.joinToString(" · ")
    SettingsRow("${record.string("buffer")} · ${record.string("sender")}", subtitle = summary, onClick = { expanded = !expanded })
    if (expanded) {
        fun name(ref: String) = when (ref) {
            "account" -> "Email"; "device" -> "Any device"; "web" -> "All browsers"
            else -> view.clientsMeta.firstOrNull { it.ref == ref }?.label ?: ref
        }
        for (step in record.objects("trace")) {
            val ref = (step["detail"] as? JsonObject)?.string("target").orEmpty()
            SettingsRow(name(ref).ifEmpty { step.string("step") }, subtitle = "${step.string("rule")} · ${step.string("outcome")}")
        }
        for (target in record.objects("targets")) {
            val status = when {
                target["deliver"] == JsonPrimitive(true) -> "Deliver"
                target["held"] == JsonPrimitive(true) -> target.string("quietEndsAt").toLongOrNull()?.takeIf { it > 0 }?.let { "Held until ${Date(it)}" } ?: "Held"
                else -> "Skipped"
            }
            SettingsRow(name(target.string("target")), value = status, subtitle = target.string("rule"))
        }
        for (target in record.objects("outcomes")) SettingsRow(name(target.string("target")), subtitle = "Actual: ${target.string("result")}")
    }
}

@Composable
internal fun HighlightSettings(highlight: PolicyHighlight, save: (JsonObject) -> Unit) {
    Column {
        SettingsSwitchRow("Whole words", highlight.wholeWord) { save(patch("highlight", "wholeWord", JsonPrimitive(it))) }
        SettingsSwitchRow("Case sensitive", highlight.caseSensitive) { save(patch("highlight", "caseSensitive", JsonPrimitive(it))) }
        SettingsSwitchRow("Ignore network services", highlight.ignoreServices) { save(patch("highlight", "ignoreServices", JsonPrimitive(it))) }
        NickList("Never highlight from", highlight.exclude, 100, 256) {
            save(patch("highlight", "exclude", JsonArray(it.map(::JsonPrimitive))))
        }
    }
}

@Composable
private fun NickList(title: String, entries: List<String>, limit: Int, bytes: Int, save: (List<String>) -> Unit) {
    var input by remember { mutableStateOf("") }
    val nick = input.trim()
    val valid = nick.isNotEmpty() && nick.none { it.isWhitespace() || it.isISOControl() } && nick.toByteArray().size <= bytes &&
        entries.size < limit && entries.none { it.equals(nick, true) }
    OutlinedTextField(input, { input = it }, label = { Text(title) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        isError = input.isNotEmpty() && !valid, supportingText = { Text("${entries.size} / $limit · $bytes bytes per entry") },
        trailingIcon = { TextButton(onClick = { save(entries + nick); input = "" }, enabled = valid) { Text("Add") } })
    for (entry in entries) SettingsRow(entry, value = "Remove", onClick = { save(entries - entry) })
}

internal fun validWindow(window: PolicyQuietWindow): Boolean {
    val time = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    return window.days.isNotEmpty() && window.days.all { it in 0..6 } && window.start != window.end && time.matches(window.start) &&
        (window.end == "24:00" || time.matches(window.end))
}

@Composable
private fun QuietEditor(quiet: PolicyQuiet, busy: Boolean, save: (JsonObject) -> Unit) {
    var zone by remember(quiet.tz) { mutableStateOf(quiet.tz.ifBlank { ZoneId.systemDefault().id }) }
    val zones = remember { ZoneId.getAvailableZoneIds() }
    var windows by remember { mutableStateOf(quiet.windows) }
    fun breakthrough(key: String, v: JsonElement) = save(nested("quiet", patch("breakthrough", key, v)))
    Column {
        OutlinedTextField(zone, { zone = it }, label = { Text("Account timezone") }, singleLine = true,
            isError = zone !in zones, trailingIcon = { TextButton(enabled = !busy && zone in zones && zone != quiet.tz,
                onClick = { save(patch("quiet", "tz", JsonPrimitive(zone))) }) { Text("Set") } })
        if (zone !in zones) for (item in zones.filter { it.contains(zone, true) }.sorted().take(5)) {
            TextButton(onClick = { zone = item }) { Text(item) }
        }
        for ((i, window) in windows.withIndex()) {
            fun change(next: PolicyQuietWindow) { windows = windows.toMutableList().also { it[i] = next } }
            Text("Window ${i + 1} · End may be 24:00", modifier = Modifier.padding(vertical = 8.dp))
            for ((day, label) in listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").withIndex()) {
                SettingsSwitchRow(label, day in window.days) { on ->
                    change(window.copy(days = if (on) (window.days + day).sorted() else window.days - day))
                }
            }
            Row {
                OutlinedTextField(window.start, { change(window.copy(start = it)) }, label = { Text("Start HH:MM") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(window.end, { change(window.copy(end = it)) }, label = { Text("End HH:MM") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            if (!validWindow(window)) Text("Choose at least one day and two different valid times.")
            TextButton(onClick = { windows = windows.filterIndexed { index, _ -> index != i } }) { Text("Remove window") }
        }
        TextButton(enabled = windows.size < 14, onClick = { windows = windows + PolicyQuietWindow((0..4).toList(), "22:00", "08:00") }) { Text("Add window") }
        TextButton(enabled = !busy && windows.isNotEmpty() && windows.all(::validWindow) && windows != quiet.windows,
            onClick = { save(patch("quiet", "windows", SiteJson.encodeToJsonElement(windows))) }) { Text("Save windows") }
        SettingsSwitchRow("Allow repeated DMs within 3 minutes", quiet.breakthrough.repeatSec > 0) { breakthrough("repeatSec", JsonPrimitive(if (it) 180 else 0)) }
        SettingsSwitchRow("Allow urgent words", quiet.breakthrough.urgentWords) { breakthrough("urgentWords", JsonPrimitive(it)) }
        NickList("Allow DMs from VIPs", quiet.breakthrough.vip, 50, 64) { breakthrough("vip", JsonArray(it.map(::JsonPrimitive))) }
    }
}
