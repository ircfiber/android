package com.kevinpostal.fiberirc.ui.actions

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcMember
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
private val hostMask = Regex("(?:[^\\s*?!@]+:)?\\*!\\*@[^\\s*?!@\\p{Cntrl}]+")
private val accountMask = Regex("[^\\s*?\\p{Cntrl}]+")
internal val liveRoles = linkedMapOf("o" to "Operator", "h" to "Half-op", "v" to "Voice", "none" to "None")
private val rolePrefixes = mapOf('~' to "Owner", '&' to "Admin", '@' to "Operator", '%' to "Half-op", '+' to "Voice")
internal fun liveRoleLabel(prefixes: String) = "Live roles: " + rolePrefixes.entries
    .filter { it.key in prefixes }.joinToString(" · ") { "${it.key} ${it.value}" }.ifEmpty { "None" }

// Network oper prefixes do not grant channel authority. The review may narrow these choices further.
internal fun IrcClient.liveRoleModes(channel: IrcBuffer, target: IrcMember): String {
    if (!activeChannel(channel) || target.nick.equals(nick, true) || serviceIdentity(target.nick, target.host) ||
        settings.viaBouncer && connectionEpoch <= 0) return ""
    val live = channel.member(target.nick) ?: return ""
    if (live.user != target.user || live.host != target.host || live.account != target.account ||
        live.prefixes != target.prefixes) return ""
    val self = channel.member(nick) ?: return ""
    fun rank(m: IrcMember) = "~&@%+".indexOfFirst { it in m.prefixes }.let { if (it < 0) 5 else it }
    val own = rank(self)
    if (own > 3 || rank(live) < own) return ""
    val prefix = isupport["PREFIX"]
    val modes = if (prefix == null) "ohv" else if (prefix.startsWith('(')) prefix.substringBefore(')', "").drop(1) else ""
    if (own == 3) return if (rank(live) > own && 'h' in modes && 'v' in modes) "v" else ""
    return "ohv".filter { it in modes }
}

internal fun IrcClient.canReview(channel: IrcBuffer, target: IrcMember, operation: String, rank: String?): Boolean {
    if (operation != "rank") return canModerate(channel, target) && (operation != "mute" || services?.trusted("chanserv") != null)
    val modes = liveRoleModes(channel, target)
    return modes.isNotEmpty() && rank != null && (rank == "none" || rank in modes && rank in liveRoles)
}

internal fun reviewedRoles(data: JsonObject, modes: String): List<String> {
    if ((data["currentModes"] as? JsonPrimitive)?.isString != true) return emptyList()
    val held = data.text("currentModes")
    val current = liveRoles.keys.firstOrNull { it in held } ?: "none"
    val available = modes.filter { it in data.text("supportedModes") }
    if (available.isEmpty() || held.any { it in "ohv" && it !in available }) return emptyList()
    return liveRoles.keys.filter { it != current && (it == "none" || it in available) }
}

internal fun nativeQuiet(operation: String, data: JsonObject) = operation == "mute" && data.text("provider") == "atheme" &&
    data["immediate"] == JsonPrimitive(true)

@Composable
internal fun ChannelReview(
    api: SiteApi, client: IrcClient, channel: IrcBuffer, member: IrcMember, operation: String, initialRank: String?, dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val epoch = remember { client.connectionEpoch }
    val network = remember { client.settings.networkId }
    val name = remember { channel.name }
    val services = remember { client.services }
    val actor = remember { client.nick }
    val title = when (operation) {
        "rank" -> "Role until they leave"
        "unban" -> "Remove ban"
        else -> operation.replaceFirstChar { it.uppercase() }
    }
    fun current() = name == channel.name && network == client.settings.networkId && epoch == client.connectionEpoch &&
        actor == client.nick && services == client.services && client.canReview(channel, member, operation, initialRank)
    var review by remember { mutableStateOf<JsonObject?>(null) }
    var receipt by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Checking current channel…") }
    var expires by remember { mutableLongStateOf(0L) }
    var subject by remember { mutableStateOf("") }
    var duration by remember { mutableIntStateOf(if (operation == "mute") 3600 else 86400) }
    var reason by remember { mutableStateOf("") }
    var rank by remember { mutableStateOf("") }
    var entry by remember { mutableStateOf<JsonObject?>(null) }
    var consent by remember(subject, duration) { mutableStateOf(false) }
    val changed = "Channel, authority or member changed. Close and review again."
    val stale = "Review expired. Close and review again."
    LaunchedEffect(Unit) {
        if (!current()) { status = changed; return@LaunchedEffect }
        val answer = api.moderate(network, buildJsonObject {
            put("request", "review"); put("operation", operation); put("channel", name); put("targetNick", member.nick)
        }).getOrNull()
        val body = answer?.first
        val data = body?.get("review") as? JsonObject
        if (body?.text("status") != "confirmed" || data == null || data.text("id").isBlank() ||
            data.text("operation") != operation || !data.text("targetNick").equals(member.nick, true) ||
            !data.text("channel").equals(name, true) || !current()) {
            status = "Review unavailable. Check membership and permissions."
            return@LaunchedEffect
        }
        val ttl = ((data["expiresAt"] as? JsonPrimitive)?.longOrNull ?: 0L) - answer.second
        if (ttl <= 0) { status = stale; return@LaunchedEffect }
        expires = SystemClock.elapsedRealtime() + ttl
        if (accountMask.matches(data.text("accountMask"))) subject = "account"
        if (operation == "rank") {
            val choices = reviewedRoles(data, client.liveRoleModes(channel, member))
            if (initialRank != null && initialRank in choices) rank = initialRank
        }
        review = data
        delay(ttl)
        if (review != null) { review = null; status = stale }
    }
    fun spend(body: JsonObject) {
        review = null
        receipt = null
        status = "Waiting for confirmation…"
        scope.launch {
            val result = api.moderate(network, body).getOrNull()?.first
            status = when (result?.text("status")) {
                "confirmed" -> {
                    receipt = result.text("receiptId").takeIf { it.isNotBlank() }
                    val until = (result["expiresAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
                    if (until != null && body.text("request") == "apply")
                        "Change confirmed. Expires ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(until))}."
                    else "Change confirmed."
                }
                "stale" -> stale
                "rejected", "unavailable" -> "Change not accepted. Check permissions and review again."
                else -> "Not confirmed. Check the channel before trying again."
            }
        }
    }
    val r = review
    val removes = operation == "ban" && duration == 0 && r?.get("alwaysKicks") == JsonPrimitive(true)
    val quiet = r != null && nativeQuiet(operation, r)
    val nativeBan = operation == "ban" && r?.text("provider") == "atheme"
    val choices = if (operation == "rank" && r != null) reviewedRoles(r, client.liveRoleModes(channel, member)) else emptyList()
    val ready = when (operation) {
        "kick" -> true
        "rank" -> rank in choices
        "unban" -> entry != null
        else -> subject.isNotEmpty() && (!removes || consent) && (!nativeBan || '|' !in reason)
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("$title · ${member.nick} in $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (r == null) Text(status) else when (operation) {
                "kick" -> OutlinedTextField(reason, { input ->
                    if (input.toByteArray().size <= 300 && input.none { it.isISOControl() }) reason = input
                }, label = { Text("Public reason (optional)") }, singleLine = true)
                "rank" -> {
                    val modes = r.text("currentModes")
                    Text(liveRoleLabel(member.prefixes))
                    Text("Held modes: ${modes.ifEmpty { "none" }}. Saved access will not change.")
                    if (modes.any { it !in "ohv" }) Text("Higher roles are not changed.")
                    if (choices.isEmpty()) Text("No role changes authorized.")
                    for (key in choices) Choice(liveRoles.getValue(key), key == rank) { rank = key }
                }
                "unban" -> {
                    val candidates = (r["entries"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter {
                        it.text("mask").isNotBlank() && it["setBy"] is JsonPrimitive && (it["setAt"] as? JsonPrimitive)?.longOrNull != null
                    }
                    if (candidates.isEmpty()) Text("No matching bans.")
                    for (row in candidates) Choice("${row.text("mask")} · ${row.text("setBy")} · ${row["setAt"]}", row == entry) { entry = row }
                }
                else -> {
                    val account = r.text("accountMask")
                    val host = r.text("hostMask")
                    if (accountMask.matches(account)) Choice("Account: $account", subject == "account") { subject = "account" }
                    if (hostMask.matches(host) && (operation == "mute" || host.startsWith("*!*@"))) {
                        Choice("Host: $host", subject == "host") { subject = "host" }
                    }
                    if (subject.isEmpty()) Text("Choose a verified account or host mask to continue.")
                    if (nativeBan) {
                        OutlinedTextField(reason, { input ->
                            if (input.toByteArray().size <= 300 && input.none { it.isISOControl() }) reason = input
                        }, label = { Text("Ban reason (optional)") }, singleLine = true, isError = '|' in reason)
                        if ('|' in reason) Text("Remove | from the reason.")
                        Text("Only a confirmed expiry is guaranteed.")
                    }
                    if (quiet) Text("Atheme quiet: no automatic expiry.")
                    else for ((seconds, label) in listOf(3600 to "1 hour", 86400 to "1 day", 604800 to "1 week", 0 to "Always")) {
                        if (seconds == 0 && (operation != "ban" || r["canAlways"] != JsonPrimitive(true) && r["alwaysKicks"] != JsonPrimitive(true))) continue
                        Choice(label, duration == seconds) { duration = seconds }
                    }
                    if (removes) Choice("Also remove everyone matching this mask immediately", consent) { consent = !consent }
                }
            }
        }
    }, confirmButton = {
        if (r != null) TextButton(enabled = ready, onClick = {
            if (review !== r) return@TextButton
            if (operation == "rank" && rank !in reviewedRoles(r, client.liveRoleModes(channel, member))) {
                review = null; status = changed
                return@TextButton
            }
            if (!current() || SystemClock.elapsedRealtime() >= expires) {
                status = if (!current()) changed else stale
                review = null
                return@TextButton
            }
            spend(buildJsonObject {
                put("request", "apply"); put("reviewId", r.text("id"))
                when (operation) {
                    "kick" -> if (reason.isNotBlank()) put("reason", reason.trim())
                    "rank" -> put("rank", rank)
                    "unban" -> put("entry", checkNotNull(entry))
                    else -> {
                        put("subject", subject); put("durationSec", if (quiet) 0 else duration)
                        if (nativeBan && reason.isNotBlank()) put("reason", reason.trim())
                        if (removes && consent) put("kick", true)
                    }
                }
            })
        }) { Text(title) }
        receipt?.let { id -> TextButton(onClick = {
            if (receipt != id) return@TextButton
            if (network != client.settings.networkId || epoch != client.connectionEpoch || !client.activeChannel(channel)) {
                receipt = null; status = changed
            } else spend(buildJsonObject { put("request", "undo"); put("receiptId", id) })
        }) { Text("Undo") } }
    }, dismissButton = { TextButton(onClick = dismiss) { Text(if (r != null) "Cancel" else "Close") } })
}

@Composable
private fun Choice(label: String, selected: Boolean, choose: () -> Unit) {
    TextButton(onClick = choose) { Text(if (selected) "Selected: $label" else label) }
}
