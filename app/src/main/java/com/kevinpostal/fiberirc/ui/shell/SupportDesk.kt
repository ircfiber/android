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
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.FiberIrcApp
import com.kevinpostal.fiberirc.data.media.UploadFile
import com.kevinpostal.fiberirc.ui.components.PageSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

@Composable
internal fun SupportDesk(hub: HubPeople, revision: Long, close: () -> Unit, clearStack: () -> Unit) {
    val shell = hub.shell
    val api = shell.api
    val context = LocalContext.current
    val media = (context.applicationContext as FiberIrcApp).deps.media
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("bug") }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var files by remember { mutableStateOf(emptyList<Uri>()) }
    val uploads = remember { mutableMapOf<Uri, String>() }
    var diagnostics by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var success by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var reports by remember { mutableStateOf(emptyList<JsonObject>()) }
    var expanded by remember { mutableStateOf("") }
    val drafts = remember { mutableStateMapOf<String, String>() }
    val target = remember { shell.current }
    val networkId = target?.client?.settings?.networkId.orEmpty()
    val buffer = target?.buffer?.name.orEmpty()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { picked ->
        val next = (files + picked).distinct()
        if (next.size > 3) error = "Choose up to three screenshots." else { error = ""; files = next }
    }
    LaunchedEffect(revision, refresh) {
        loadError = false
        val value = api.getJson("api/support/issues", mapOf("limit" to "20", "offset" to "0")).getOrNull() as? JsonObject
        if (value == null) loadError = true else {
            reports = value.children("issues")
            shell.supportUnread = value.valueText("unread").toIntOrNull() ?: 0
        }
    }
    LaunchedEffect(expanded, reports) {
        if (reports.any { it.valueText("id") == expanded && it.flagged("unread") }) {
            api.postJson(listOf("api", "support", "issues", expanded, "seen"), buildJsonObject {}).fold({ result ->
                shell.supportUnread = (result as? JsonObject)?.valueText("unread")?.toIntOrNull() ?: shell.supportUnread
                reports = reports.map { if (it.valueText("id") == expanded) JsonObject(it + ("unread" to JsonPrimitive(false))) else it }
            }, { error = "Could not mark the report as seen." })
        }
    }
    fun submit(work: suspend () -> Unit) {
        busy = true; error = ""; success = ""
        scope.launch {
            try { work(); refresh++ } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = e.message ?: "Request failed. Your draft has been kept."
            } finally { busy = false }
        }
    }
    PageSheet(onDismiss = close, canDismiss = { !busy }) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Help & Feedback", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(enabled = !busy, onClick = close) { Text("Close") }
                }
                TextButton(enabled = !busy, onClick = { close(); clearStack(); hub.stores.accountSettings.welcome.open() }) { Text("Replay tour") }
                shell.clients.firstOrNull(shell::fiberServer)?.let { cl ->
                    TextButton(enabled = !busy, onClick = {
                        close(); clearStack(); shell.open(BufferLink.Join(cl.settings.networkId, "#support"))
                    }) { Text("Join #support") }
                }
                Text("Report an issue", style = MaterialTheme.typography.titleLarge)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for ((key, label) in listOf("bug" to "Bug", "feature" to "Feature request", "question" to "Question", "other" to "Other")) {
                        FilterChip(kind == key, { kind = key }, { Text(label) }, enabled = !busy)
                    }
                }
                OutlinedTextField(title, { title = it }, label = { Text("Summary · 3–120 characters") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text("Details · 10–5000 characters") }, minLines = 4, enabled = !busy, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = !busy && files.size < 3, onClick = { picker.launch("image/*") }) { Text("Add screenshots · up to 3, 10 MiB each") }
                files.forEachIndexed { i, uri ->
                    TextButton(enabled = !busy, onClick = { files = files - uri }) { Text("Remove screenshot ${i + 1} · ${uri.lastPathSegment.orEmpty().takeLast(40)}") }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(diagnostics, { diagnostics = it }, enabled = !busy)
                    Text("Include app and Android versions, screen size, network ID and current chat ($buffer)")
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (success.isNotEmpty()) Text(success)
                if (busy) LinearProgressIndicator()
                Button(enabled = !busy, onClick = { submit {
                    require(title.trim().length in 3..120) { "Use 3–120 characters for the summary." }
                    require(body.trim().length in 10..5000) { "Use 10–5000 characters for details." }
                    for (uri in files) if (uri !in uploads) {
                        val url = withContext(Dispatchers.IO) {
                            val payload = UploadFile.documentPayload(context, uri)
                            try {
                                require(payload.size in 1L..10485760L && payload.mime.startsWith("image/") && payload.preview != null) {
                                    "Select a valid screenshot up to 10 MiB."
                                }
                                media.upload(payload.file, payload.filename, payload.mime, networkId, "support").getOrThrow().url
                            } finally { payload.file.delete() }
                        }
                        uploads[uri] = url
                    }
                    val result = api.postJson("api/support/issues", buildJsonObject {
                        put("kind", kind); put("title", title.trim()); put("body", body.trim())
                        put("attachments", JsonArray(files.map { JsonPrimitive(uploads.getValue(it)) }))
                        if (diagnostics) put("context", buildJsonObject {
                            val size = context.resources.displayMetrics
                            put("appVersion", BuildConfig.VERSION_NAME); put("userAgent", "Android ${android.os.Build.VERSION.RELEASE}")
                            put("networkId", networkId); put("bufferName", buffer); put("url", api.baseUrl)
                            put("viewport", "${size.widthPixels}x${size.heightPixels}")
                        })
                    }).getOrThrow() as JsonObject
                    success = "Submitted report #${result.valueText("number")}"
                    title = ""; body = ""; files = emptyList(); uploads.clear()
                } }) { Text("Send report") }
                Text("Your reports · ${shell.supportUnread} unread", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { refresh++ }) { Text(if (loadError) "Couldn't load reports · Retry" else "Refresh reports") }
                for (report in reports) {
                    val id = report.valueText("id")
                    val status = report.valueText("status")
                    TextButton(onClick = { expanded = if (expanded == id) "" else id }) {
                        Text("${if (report.flagged("unread")) "Unread · " else ""}#${report.valueText("number")} ${report.valueText("title")} · $status")
                    }
                    if (expanded != id) continue
                    Text(report.valueText("body"))
                    (report["attachments"] as? JsonArray)?.forEachIndexed { i, item ->
                        val url = api.iconSource((item as? JsonPrimitive)?.contentOrNull.orEmpty()) ?: return@forEachIndexed
                        TextButton(onClick = { LinkOpener.open(context, url, true) }) { Text("View attachment ${i + 1}") }
                    }
                    for (comment in report.children("comments")) if (!comment.flagged("internal")) {
                        Text("${comment.valueText("authorName")} · ${comment.valueText("body")}")
                    }
                    val reply = drafts[id].orEmpty()
                    OutlinedTextField(reply, { drafts[id] = it }, enabled = !busy, label = { Text("Reply") })
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    Button(enabled = !busy && reply.isNotBlank(), onClick = { submit {
                        api.postJson(listOf("api", "support", "issues", id, "comments"), buildJsonObject { put("body", reply.trim()) }).getOrThrow()
                        drafts.remove(id)
                    } }) { Text(if (status == "closed" || status == "resolved") "Reply & reopen" else "Reply") }
                }
            }
        }
    }
}
