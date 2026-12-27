package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.SignInMethods
import com.kevinpostal.fiberirc.data.api.signInMethods
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

internal fun deleteConfirmation(perform: () -> Unit) = Confirmation("Delete Account",
    "Delete your IRC Fiber account? This permanently erases your account, networks, history and NickServ registration on every device.",
    "Delete", perform)

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun historyAllowance(plan: JsonElement?): String? {
    if (plan == JsonPrimitive("inactive")) return null
    val unavailable = "Couldn’t confirm your allowance. Try again later."
    val p = plan as? JsonObject ?: return unavailable
    if (p["normalDays"] != JsonPrimitive(14) || p["normalBytes"] != JsonPrimitive(16777216)) return unavailable
    val from = p.text("normalFromMs").toLongOrNull() ?: return unavailable
    val notice = p.text("noticeAtMs").toLongOrNull() ?: return unavailable
    if (from !in 0L..8640000000000000L || notice < 0 || (from == 0L) != (notice == 0L) || (from > 0 && from <= notice)) return unavailable
    if (p.text("tier") == "pro" && from == 0L) return "Pro · No automatic limit"
    if (p.text("tier") != "normal") return unavailable
    val limit = "Normal · 14 days or 16 MiB, whichever comes first."
    return when {
        from == 0L -> limit
        from > System.currentTimeMillis() -> "From ${Date(from)}: $limit"
        else -> "Change scheduled for ${Date(from)}. $unavailable"
    }
}

private val fields = linkedMapOf("display-name" to "Display name", "pronouns" to "Pronouns", "status" to "Status",
    "homepage" to "Homepage", "color" to "Profile color (#RRGGBB)")
internal fun profileChanges(profile: JsonObject, draft: Map<String, String>): JsonObject = buildJsonObject {
    for ((key, label) in fields) {
        val raw = draft[key] ?: continue
        val value = if (key == "pronouns" || key == "color") raw else raw.trim()
        val bytes = value.toByteArray()
        require(value.none { it.code < 32 || it.code == 127 } && bytes.decodeToString() == value) { "Invalid $label" }
        require(bytes.size <= 512) { "$label must be at most 512 bytes." }
        require(key != "color" || value.isEmpty() || value.matches(Regex("#[a-fA-F0-9]{6}"))) { "Use a color like #0066CC." }
        if (value != profile.text(key)) put(key, value)
    }
}

@Composable
internal fun EditProfile(api: SiteApi, account: Me, close: () -> Unit, saved: (Me) -> Unit) {
    val scope = rememberCoroutineScope()
    val original = account.profile ?: JsonObject(emptyMap())
    val draft = remember { mutableStateMapOf<String, String>().apply { for (key in fields.keys) put(key, original.text(key)) } }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Edit profile") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Published on networks that support IRCv3 profile metadata. Clear a field to remove it.")
            for ((key, label) in fields) OutlinedTextField(draft[key].orEmpty(), { draft[key] = it },
                label = { Text(label) }, enabled = !busy, singleLine = true)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = !busy, onClick = {
            val changes = try { profileChanges(original, draft) } catch (e: IllegalArgumentException) {
                error = e.message; return@TextButton
            }
            busy = true
            scope.launch {
                api.postJson("api/me/profile", buildJsonObject { put("profile", changes) }).mapCatching {
                    (it as? JsonObject)?.get("profile") as? JsonObject ?: throw SiteApiError.Malformed
                }.fold(onSuccess = { saved(account.copy(profile = it)) }, onFailure = { error = it.message })
                busy = false
            }
        }) { Text("Save profile") }
    }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Cancel") } })
}

@Composable
internal fun UsernameChoice(api: SiteApi, settings: com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore) {
    val pending by settings.usernameChoice.collectAsState()
    val account = pending ?: return
    val context = LocalContext.current
    var keep by remember(account) { mutableStateOf<Boolean?>(null) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Your username: ${account.username}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { keep = true }) { Text("Keep") }
        TextButton(onClick = { keep = false }) { Text("Pick a name") }
    }
    keep?.let { keepName ->
        RenameAccount(api, account, { keep = null }, keepName) { updated, notice ->
            settings.usernameChosen(updated.id)
            android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
internal fun RenameAccount(api: SiteApi, account: Me, close: () -> Unit, keepOnly: Boolean = false, saved: (Me, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var available by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var proof by remember { mutableStateOf<Pair<SignInMethods, Boolean>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val free = account.usernameFreeRename
    val allowed = free || account.usernameNextChangeAt <= System.currentTimeMillis()
    LaunchedEffect(name) {
        val wanted = name.trim()
        available = null; suggestions = emptyList(); error = null
        if (wanted.isEmpty() || wanted == account.username || !allowed) return@LaunchedEffect
        delay(300)
        api.getJson("api/signup/username-check", mapOf("name" to wanted)).mapCatching { it.jsonObject }.fold(onSuccess = { answer ->
            if (answer["ok"] == JsonPrimitive(true)) available = wanted
            else {
                error = answer.text("error").ifBlank { "Name unavailable" }
                suggestions = (answer["suggestions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }
        }, onFailure = { error = it.message })
    }
    fun submit(keep: Boolean) {
        if (busy || (!keep && (name.trim() != available || !allowed))) return
        val target = name.trim()
        busy = true
        scope.launch {
            val result = if (keep) api.postJson("api/me/username/keep", buildJsonObject {}).map {
                account.copy(usernameFreeRename = false) to "Kept ${account.username}."
            } else api.postJson("api/me/username", buildJsonObject { put("username", target) }).mapCatching {
                val reply = it.jsonObject
                val chosen = reply.text("username").ifBlank { throw SiteApiError.Malformed }
                val next = reply.text("nextChangeAt").toLongOrNull() ?: throw SiteApiError.Malformed
                val held = reply.text("heldUntil").toLongOrNull()
                account.copy(username = chosen, usernameFreeRename = false, usernameNextChangeAt = next) to buildString {
                    append("Your username is now $chosen.")
                    if (held != null && held > 0) append(" ${account.username} is held until ${Date(held)}.")
                    if (next > 0) append(" Next change: ${Date(next)}.")
                    (reply["warnings"] as? JsonArray)?.forEach { warning -> append("\n" + warning.jsonPrimitive.content) }
                }
            }
            result.fold(onSuccess = { saved(it.first, it.second) }, onFailure = {
                error = it.message
                if (it == SiteApiError.ReauthRequired) api.signInMethods().fold(
                    onSuccess = { methods -> proof = methods to keep },
                    onFailure = { failure -> error = failure.message ?: "Couldn’t load sign-in methods. Try again." },
                )
            })
            busy = false
        }
    }
    proof?.let { (methods, keep) ->
        AccountProof(api, methods, onCancel = { proof = null }, onConfirmed = {
            proof = null
            error = null
            submit(keep)
        })
        return
    }
    if (keepOnly) {
        AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Keep ${account.username}?") },
            text = {
                Column {
                    Text("Keeping this name ends your free username change.")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(enabled = free && !busy, onClick = { submit(true) }) { Text("Keep") } },
            dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } })
        return
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Change username") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Changes your IRC Fiber login, not an IRC /nick. Your history and settings stay with this account.")
            Text(if (free) "Your first change is free. Keeping this name ends that offer." else if (allowed)
                "You can change your username once every 30 days." else "Next change: ${Date(account.usernameNextChangeAt)}")
            if (allowed) OutlinedTextField(name, { name = it; available = null }, label = { Text("New username") }, singleLine = true, enabled = !busy)
            if (available == name.trim()) Text("Available")
            for (candidate in suggestions) TextButton(onClick = { name = candidate }, enabled = !busy) { Text(candidate) }
            if (free) TextButton(onClick = { submit(true) }, enabled = !busy) { Text("Keep ${account.username}") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = { submit(false) }, enabled = !busy && available == name.trim()) {
        Text(if (available == null) "Change" else "Change to $available")
    } }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Cancel") } })
}
