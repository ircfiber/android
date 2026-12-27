package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.ui.management.ImageEditor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** The profile and nickname entry points edit the same slot; a missing override inherits the default. */
@Composable
internal fun AvatarSettings(api: SiteApi, initialNetwork: String? = null, onClose: () -> Unit) {
    var scopeId by remember { mutableStateOf<String?>(null) }
    var names by remember { mutableStateOf(emptyMap<String, String>()) }
    var defaultUrl by remember { mutableStateOf("") }
    var overrides by remember { mutableStateOf(emptyMap<String, String>()) }
    var saved by remember { mutableStateOf(emptyList<JsonObject>()) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Confirmation?>(null) }
    val scope = rememberCoroutineScope()
    val path = scopeId?.let { listOf("api", "networks", it, "avatar") } ?: listOf("api", "me", "avatar")
    val title = scopeId?.let(names::get) ?: "Account default"
    val slot = scopeId?.let { overrides[it].orEmpty() } ?: defaultUrl
    val current = slot.ifEmpty { defaultUrl }
    fun refresh(first: Boolean) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val user = api.me().getOrThrow()
                val networks = api.networks().getOrThrow()
                val library = api.getJson("api/me/avatars").getOrThrow().jsonObject.rows("avatars")
                saved = library.filter { it.str("kind") == "user" && it.str("id").isNotEmpty() && it.str("url").isNotEmpty() }
                names = networks.associate { it.id to it.name }
                defaultUrl = user.avatarUrl.orEmpty()
                overrides = networks.associate { it.id to it.avatarUrl.orEmpty() }
                if (first) scopeId = initialNetwork?.takeIf { it in names && !overrides[it].isNullOrEmpty() }
                if (scopeId?.let { it !in names } == true) scopeId = null
                ready = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Couldn’t load your profile pictures. Refresh to try again." }
            finally { busy = false }
        }
    }
    fun save(method: String, target: List<String>, body: JsonObject? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = api.request(method, target, body = body).getOrThrow().jsonObject
                defaultUrl = result.str("defaultAvatarUrl")
                overrides = result.obj("overrides").mapValues { it.value.jsonPrimitive.content }
                if (target.size == 4 && target[2] == "avatars") saved = saved.filterNot { it.str("id") == target.last() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Couldn’t update this picture. Check your connection and refresh." }
            finally { busy = false }
        }
    }
    LaunchedEffect(api) { refresh(first = true) }
    if (editing) {
        ImageEditor(api, scopeId, "Change avatar · $title", { editing = false }, profile = true) {
            editing = false
            refresh(first = false)
        }
    } else AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Profile picture") }, text = {
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            if (busy) item { LinearProgressIndicator() }
            error?.let { msg -> item { Text(msg, color = MaterialTheme.colorScheme.error) } }
            item { TextButton(onClick = { refresh(first = !ready) }, enabled = !busy) { Text("Refresh") } }
            if (ready) {
                item {
                    PopUpRow("Change for", listOf("") + names.keys, scopeId.orEmpty(), { names[it] ?: "Account default" }) {
                        if (!busy) scopeId = it.ifEmpty { null }
                    }
                    api.iconSource(current)?.let { AsyncImage(it, "Current picture for $title", Modifier.size(92.dp)) }
                    if (scopeId != null && slot.isEmpty()) Text("Using the account default.")
                    TextButton(onClick = { editing = true }, enabled = !busy) { Text("Choose, crop or edit a picture") }
                    if (slot.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                        confirm = Confirmation("Remove picture for $title?", if (scopeId == null) "Network overrides won’t change." else "This network will use the account default.", "Remove") { save("DELETE", path) }
                    }) { Text(if (scopeId == null) "Remove picture" else "Use account default") }
                    Text("Saved pictures")
                    if (saved.isEmpty()) Text("No saved pictures yet.")
                }
                items(saved, key = { it.str("id") }) { image ->
                    val id = image.str("id")
                    val url = image.str("url")
                    Row {
                        api.iconSource(url)?.let { AsyncImage(it, "Saved picture", Modifier.size(54.dp)) }
                        TextButton(enabled = !busy && url != slot, onClick = { save("PUT", path, fields("avatarId" to id)) }) { Text(if (url == slot) "In use" else "Use") }
                        TextButton(enabled = !busy, onClick = {
                            confirm = Confirmation("Delete saved picture?", "It will be removed from your library and every profile using it.", "Delete") {
                                save("DELETE", listOf("api", "me", "avatars", id))
                            }
                        }) { Text("Delete") }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Done") } })
    ConfirmDialog(confirm) { confirm = null }
}
