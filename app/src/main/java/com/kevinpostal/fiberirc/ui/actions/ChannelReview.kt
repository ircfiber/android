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
private val ranks = linkedMapOf("o" to "Operator", "h" to "Half-op", "v" to "Voice", "none" to "None")

@Composable
internal fun ChannelReview(
    api: SiteApi, client: IrcClient, channel: IrcBuffer, member: IrcMember, operation: String, dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val epoch = remember { client.connectionEpoch }
    val network = remember { client.settings.networkId }
    val name = remember { channel.name }
    val pin = remember { client.services?.trusted("chanserv") }
    val title = when (operation) {
        "rank" -> "Role until they leave"
        "unban" -> "Remove ban"
        else -> operation.replaceFirstChar { it.uppercase() }
    }
    fun current() = name == channel.name && network == client.settings.networkId && epoch == client.connectionEpoch &&
        client.canModerate(channel, member) && (operation != "mute" || pin != null && pin == client.services?.trusted("chanserv"))
    var review by remember { mutableStateOf<JsonObject?>(null) }
    var receipt by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Checking current channel…") }
    var expires by remember { mutableLongStateOf(0L) }
    var subject by remember { mutableStateOf("") }
    var duration by remember { mutableIntStateOf(86400) }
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
                    "Change confirmed."
                }
                "stale" -> stale
                "rejected", "unavailable" -> "Change not accepted. Check permissions and review again."
                else -> "Not confirmed. Check the channel before trying again."
            }
        }
    }
    val r = review
    val removes = duration == 0 && r?.get("alwaysKicks") == JsonPrimitive(true)
    val ready = when (operation) {
        "kick" -> true
        "rank" -> rank.isNotEmpty()
        "unban" -> entry != null
        else -> subject.isNotEmpty() && (!removes || consent)
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("$title · ${member.nick} in $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (r == null) Text(status) else when (operation) {
                "kick" -> OutlinedTextField(reason, { input ->
                    if (input.toByteArray().size <= 300 && input.none { it.isISOControl() }) reason = input
                }, label = { Text("Public reason (optional)") }, singleLine = true)
                "rank" -> {
                    val modes = r.text("currentModes")
                    val before = ranks.keys.firstOrNull { it in modes } ?: "none"
                    Text("Live role: ${ranks[before]}. Saved access will not change.")
                    for ((key, label) in ranks) {
                        if (key == before || (key != "none" && key !in r.text("supportedModes"))) continue
                        Choice(label, key == rank) { rank = key }
                    }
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
                    for ((seconds, label) in listOf(3600 to "1 hour", 86400 to "1 day", 604800 to "1 week", 0 to "Always")) {
                        if (seconds == 0 && (operation != "ban" || r["canAlways"] != JsonPrimitive(true))) continue
                        Choice(label, duration == seconds) { duration = seconds }
                    }
                    if (removes) Choice("Also remove everyone matching this mask immediately", consent) { consent = !consent }
                }
            }
        }
    }, confirmButton = {
        if (r != null) TextButton(enabled = ready, onClick = {
            if (review !== r) return@TextButton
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
                        put("subject", subject); put("durationSec", duration)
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
