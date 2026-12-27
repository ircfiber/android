package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.irc.*
import android.content.Intent
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.update.UpdateChannel
import com.kevinpostal.fiberirc.data.update.installChannel
import kotlinx.serialization.json.*

@Composable
internal fun HubDestinations(hub: HubPeople, events: VoiceRoomOwner, device: DeviceSettingsStore, clearStack: () -> Unit) {
    val shell = hub.shell
    val context = LocalContext.current
    val settings by device.settings.collectAsState()
    val season by events.holidayTheme.collectAsState()
    val tour by hub.stores.accountSettings.welcome.step.collectAsState()
    val support by events.supportRevision.collectAsState()
    val revision by events.hubRevision.collectAsState()
    val directory by events.directoryRevision.collectAsState()
    val active = season?.takeIf { settings.showHolidayThemes && it.matches(Regex("[a-z0-9-]{1,64}")) }
    val holidayPrefs = remember { context.getSharedPreferences("holiday_cards", 0) }
    if (remember { runCatching { installChannel(context) }.getOrNull() == UpdateChannel.APK }) {
        FundAppeal(shell, tour == null && shell.hubPage == null && shell.messenger == null && !shell.friendsOpen && shell.card == null)
    }
    LaunchedEffect(shell, directory) {
        if (directory > 0 && events.accountId != null) hub.people.load()
    }
    LaunchedEffect(shell, revision) {
        if (revision == 0L) return@LaunchedEffect
        val account = events.accountId ?: return@LaunchedEffect
        // Coalesce a burst such as resetting footer, rail and folder order.
        kotlinx.coroutines.delay(150L)
        shell.api.me().onSuccess { me ->
            if (account == events.accountId && account == me.id && revision == events.hubRevision.value) {
                hub.stores.reloadFromMe(me)
                hub.stores.blockList.load(me.ignores)
            }
        }
    }
    LaunchedEffect(support) {
        val counts = shell.api.getJson("api/support/unread").getOrNull() as? JsonObject
        counts?.valueText("unread")?.toIntOrNull()?.let { shell.supportUnread = it }
    }
    LaunchedEffect(active, tour, shell.hubPage) {
        shell.holiday = active
        if (tour == null && active != null && shell.hubPage == null && !holidayPrefs.getBoolean(active, false)) {
            shell.hubPage = "holiday"
        }
        if (active == null && shell.hubPage == "holiday") shell.hubPage = null
    }
    fun close() { shell.hubPage = null }
    when (shell.hubPage) {
        "support" -> SupportDesk(hub, support, ::close, clearStack)
        "fund" -> FundDialog(shell.api, true, ::close)
        "holiday" -> if (active != null && tour == null) {
            LaunchedEffect(active) { holidayPrefs.edit().putBoolean(active, true).apply() }
            val name = active.split('-').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            HubDialog(name, ::close) {
                Text("Happy $name from IRC Fiber!", style = MaterialTheme.typography.headlineSmall)
                Text("Thank you for being part of this community.", modifier = Modifier.padding(vertical = 12.dp))
                TextButton(onClick = { close(); shell.navigation.appearance?.invoke() }) { Text("Turn off in Settings · Holiday themes") }
            }
        }
    }
}

private data class Appeal(val surface: String, val title: String, val body: String, val milestone: Int? = null)

private fun planAppeal(view: JsonObject): Appeal? {
    if (!view.flagged("eligible")) return null
    val config = view["config"] as? JsonObject ?: return null
    val surfaces = config["surfaces"] as? JsonObject ?: return null
    val state = view["state"] as? JsonObject ?: return null
    val now = view.valueText("nowMs").toLongOrNull() ?: return null
    val last = state.valueText("lastShownAtMs").toLongOrNull() ?: return null
    val streak = state.valueText("dismissStreak").toIntOrNull() ?: return null
    val min = config.valueText("minGapDays").toDoubleOrNull() ?: return null
    val max = config.valueText("maxGapDays").toDoubleOrNull() ?: return null
    val day = 86_400_000L
    if (last != 0L && now - last < minOf(max, Math.scalb(min, streak)) * day) return null
    val created = view.valueText("accountCreatedAtMs").toLongOrNull()
    if (surfaces.flagged("milestone") && created != null && created > 0) {
        val seen = state["milestonesSeen"] as? JsonArray ?: return null
        val days = (now - created) / day
        val milestone = listOf(365, 90, 30, 7).firstOrNull { it <= days && JsonPrimitive(it) !in seen }
        if (milestone != null) return Appeal("milestone", "$milestone days on IRC Fiber", "Thank you for being part of the community. Contributions help keep IRC Fiber running.", milestone)
    }
    fun chance(field: String) = kotlin.random.Random.nextDouble(100.0) < (config.valueText(field).toDoubleOrNull() ?: 0.0)
    if (!chance("showChancePct")) return null
    val lastModal = state.valueText("lastModalAtMs").toLongOrNull()
    val gap = config.valueText("modalMinGapDays").toDoubleOrNull()
    val surface = when {
        surfaces.flagged("modal") && lastModal != null && gap != null && now - lastModal >= gap * day && chance("modalChancePct") -> "modal"
        surfaces.flagged("card") -> "card"
        else -> return null
    }
    return Appeal(surface, config.valueText("headline").ifBlank { "Support IRC Fiber" },
        config.valueText("body").ifBlank { "Help cover the cost of running IRC Fiber." })
}

@Composable
private fun FundAppeal(shell: ShellController, available: Boolean) {
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val scope = rememberCoroutineScope()
    var pending by remember(shell) { mutableStateOf<Appeal?>(null) }
    LaunchedEffect(shell) {
        val view = shell.api.getJson("api/me/fund-nudge").getOrNull() as? JsonObject ?: return@LaunchedEffect
        val appeal = planAppeal(view) ?: return@LaunchedEffect
        kotlinx.coroutines.delay(45_000L)
        pending = appeal
    }
    val appeal = pending ?: return
    var displayed by remember(appeal) { mutableStateOf(false) }
    if (!available || lifecycle != androidx.lifecycle.Lifecycle.State.RESUMED) return
    fun event(name: String) {
        scope.launch {
            shell.api.postJson("api/me/fund-nudge/events", buildJsonObject {
                put("event", name); put("surface", appeal.surface)
                appeal.milestone?.let { put("milestone", it) }
            })
        }
    }
    LaunchedEffect(appeal) {
        if (!displayed) { displayed = true; event("shown") }
    }
    fun dismiss() { pending = null; event("dismissed") }
    val support: @Composable () -> Unit = {
        TextButton(onClick = { pending = null; event("clicked"); shell.hubPage = "fund" }) { Text("Support IRC Fiber") }
    }
    val defer: @Composable () -> Unit = { TextButton(onClick = ::dismiss) { Text("Not now") } }
    if (appeal.surface == "modal") {
        AlertDialog(onDismissRequest = ::dismiss, title = { Text(appeal.title) }, text = { Text(appeal.body) },
            confirmButton = support, dismissButton = defer)
    } else {
        androidx.compose.ui.window.Popup(alignment = androidx.compose.ui.Alignment.TopCenter) {
            ElevatedCard(Modifier.padding(12.dp).widthIn(max = 400.dp)) {
                Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState())) {
                    Text(appeal.title, style = MaterialTheme.typography.titleMedium)
                    Text(appeal.body)
                    Row { support(); defer() }
                }
            }
        }
    }
}

/** Browser checkout and its tab-bound guest capability stay together. Play installations never expose an external checkout link. */
@Composable
internal fun FundDialog(api: SiteApi, signedIn: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val apk = remember { runCatching { installChannel(context) }.getOrNull() == UpdateChannel.APK }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf<JsonObject?>(null) }
    var subscriptions by remember { mutableStateOf(emptyList<JsonObject>()) }
    var donor by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf("") }
    var allowance by remember { mutableStateOf<String?>(null) }
    var cancel by remember { mutableStateOf<JsonObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(reload) {
        error = ""; busy = true
        try {
            info = api.getJson("api/fund").getOrThrow() as? JsonObject
            if (signedIn) {
                val me = api.me().getOrThrow()
                account = me.username
                allowance = com.kevinpostal.fiberirc.ui.settings.historyAllowance(me.historyPlan)
                subscriptions = (api.getJson("api/fund/subscriptions").getOrThrow() as JsonObject).children("subscriptions")
                val supporter = (api.getJson("api/me/fund-nudge").getOrThrow() as JsonObject)["supporter"] as? JsonObject
                donor = supporter?.flagged("donor") == true; hidden = supporter?.flagged("badgeHidden") == true
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = "Couldn't refresh fund details. Try again."
        } finally { busy = false }
    }
    HubDialog("Community fund", close) {
        if (busy) LinearProgressIndicator()
        if (account.isNotEmpty()) {
            Text("Signed in as $account")
            allowance?.let { Text(it) }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (status.isNotBlank()) Text(status)
        (info?.get("goal") as? JsonObject)?.let { goal ->
            Text("${goal.valueText("raised")} of ${goal.valueText("target")} USD · ${goal.valueText("period")}")
        }
        val url = "${api.baseUrl.trimEnd('/')}/fund"
        if (apk && info != null) {
            if (info?.flagged("oneTimeAvailable") == true || info?.flagged("monthlyAvailable") == true) {
                TextButton(onClick = { LinkOpener.openExternally(context, url) }) { Text("Open community fund in browser") }
            }
            Text("To check payment status, resume, or claim Pro, return to the original checkout tab. For guest payments, sign in there and choose Claim Pro for this account within 24 hours.")
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                context.startActivity(Intent.createChooser(intent, "Share this page"))
            }) { Text("Share this page") }
        }
        if (donor) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(!hidden, { on ->
                val previous = hidden; hidden = !on; busy = true
                scope.launch {
                    val saved = api.postJson("api/me/supporter-badge", buildJsonObject { put("hidden", !on) }).getOrNull() as? JsonObject
                    if (saved?.get("hidden") != JsonPrimitive(!on)) { hidden = previous; error = "Badge change not saved." }
                    busy = false
                }
            }, enabled = !busy)
            Text("Show supporter badge")
        }
        for (sub in subscriptions) {
            Text("${sub.valueText("amount")} USD monthly · ${sub.valueText("status")}")
            sub.valueText("nextPaymentAt").takeIf { it.isNotBlank() }?.let { Text("Next payment: $it") }
            if (sub.valueText("status").uppercase() in setOf("ACTIVE", "SUSPENDED", "APPROVED", "APPROVAL_PENDING")) {
                TextButton(onClick = { cancel = sub }, enabled = !busy) { Text("Stop renewals…") }
            }
        }
        TextButton(enabled = !busy, onClick = { reload++ }) { Text("Refresh status") }
    }
    cancel?.let { sub ->
        AlertDialog(onDismissRequest = { cancel = null }, title = { Text("Stop renewals?") },
            text = { Text("Cancel the ${sub.valueText("amount")} USD monthly PayPal subscription for $account?") },
            dismissButton = { TextButton(onClick = { cancel = null }) { Text("Keep renewing") } },
            confirmButton = { TextButton(onClick = {
                cancel = null; busy = true
                scope.launch {
                    val id = sub.valueText("id")
                    val result = api.postJson(listOf("api", "fund", "subscriptions", id, "cancel"), buildJsonObject {}).getOrNull() as? JsonObject
                    status = if (result?.valueText("id") == id && result.valueText("status").equals("cancelled", true)) "Renewals stopped."
                    else "Cancellation not confirmed. Check status again."
                    reload++
                }
            }) { Text("Stop renewals") } })
    }
}
