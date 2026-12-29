package com.kevinpostal.fiberirc.ui.shell

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

@Composable
internal fun AgentPlan(session: AgentSession, run: AgentTail) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Plan · Turn ${run.turn}", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(run.raw.required("task"))
            run.raw.record("checkpoint")?.let { Text("Checkpoint: ${it.agentString("summary")}\nNext: ${it.agentString("next")}") }
        }
        val plan = run.raw.record("plan")?.agentRows("items").orEmpty()
        if (plan.isEmpty()) item { Text("No plan recorded for this turn.") }
        items(plan) { Text("${it.agentString("status")} · ${it.agentString("text")}") }
        items(run.raw.agentRows("workers")) { worker ->
            Text(listOfNotNull(worker.agentString("name"), worker.agentString("state"), worker.num("elapsedMs")?.let(::duration)).joinToString(" · "),
                style = MaterialTheme.typography.titleSmall)
            (worker.agentString("error") ?: worker.agentString("result"))?.let { Text(it) }
            TextButton({ session.draft.filter = AgentFilter("activity", worker = worker.agentString("workerId"), turn = run.turn) }) {
                Text("Calls by ${worker.agentString("name")}")
            }
        }
    }
}

@Composable
internal fun AgentInspector(session: AgentSession, run: AgentTail, filter: AgentFilter) {
    var revision by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf(filter.query) }
    val title = when (filter.view) {
        "commands" -> "Terminal · read only"
        "tool" -> "Tool evidence"
        "events" -> "Event log"
        else -> filter.view.replaceFirstChar { it.uppercase() }
    }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth()) {
        OutlinedTextField(query, { if (it.length <= 256) query = it }, Modifier.weight(1f), singleLine = true, label = { Text("Filter results") })
        TextButton({ session.draft.filter = filter.copy(query = query, start = null); revision++ }) { Text("Search") }
    }
    if (filter.view == "activity") Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (value in listOf("running", "failed", "done")) {
            FilterChip(filter.status == value, { session.draft.filter = filter.copy(status = value.takeUnless { filter.status == value }) }, { Text(value) })
        }
    }
    key(revision) {
        val high = remember { run.seq }
        val forward = filter.start != null
        val rows = remember { mutableStateListOf<AgentEvent>() }
        var cursor by remember { mutableStateOf(filter.start?.minus(1)) }
        var next by remember { mutableStateOf<Long?>(null) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        val list = rememberLazyListState()
        LaunchedEffect(cursor) {
            loading = true
            attempt {
                val page = session.client.history(run.runId, high, filter, if (forward) null else cursor, if (forward) cursor else null)
                next = if (forward) page.after else page.before
                if (forward) rows.addAll(page.events) else rows.addAll(0, page.events)
            }.exceptionOrNull()?.let { if (it.accessLost) session.error(it) else error = it.agentMessage }
            loading = false
        }
        if (run.seq > high || error != null) TextButton({ revision++ }) { Text(if (error != null) "Refresh history" else "New results · Refresh") }
        error?.let { AgentNotice(it) }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val activity = filter.view == "activity"
        val finishes = if (activity) rows.filter { it.kind == "tool_finished" }.associateBy { it.call } else emptyMap()
        val visible = if (activity) rows.filterNot { it.kind == "tool_finished" } else rows
        LazyColumn(Modifier.fillMaxWidth().testTag("agentHistory"), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!forward && next != null) item("older") { OutlinedButton({ cursor = next }, enabled = !loading) { Text("Load older") } }
            if (!loading && visible.isEmpty() && error == null) item {
                Text(if (next == null) "No matching records." else "No matches on this page. Continue searching older records.")
            }
            items(visible, key = { it.seq }) { event ->
                val finish = finishes[event.call]
                val d = event.data
                Text("Turn ${event.turn} · #${event.seq} · ${timeLabel(event.at)}", style = MaterialTheme.typography.labelSmall)
                if (activity) {
                    Text(listOfNotNull(d.agentString("tool") ?: event.kind, finish?.data?.agentString("status") ?: d.agentString("status"),
                        finish?.data?.num("elapsedMs")?.let(::duration)).joinToString(" · "))
                    if (event.call != null) TextButton({ session.draft.filter = AgentFilter("tool", call = event.call) }) { Text("View input and output") }
                } else {
                    Text(event.kind.replace('_', ' '), style = MaterialTheme.typography.titleSmall)
                    AgentEvidenceRow(session, run, event)
                }
                HorizontalDivider()
            }
            if (forward && next != null) item("newer") { OutlinedButton({ cursor = next }, enabled = !loading) { Text("Load newer") } }
        }
    }
}

private val fileHeaders = Regex("^diff --git a/(.+) b/\\1$", RegexOption.MULTILINE)

@Composable
private fun AgentEvidenceRow(session: AgentSession, run: AgentTail, event: AgentEvent) {
    val data = event.data
    val diff = event.kind == "diff"
    val output = if (diff) data.agentString("text") else data.agentString("output")
    val fields = if (output == null) data else JsonObject(data - if (diff) "text" else "output")
    ReviewFields(fields)
    if (output != null) {
        var expanded by remember { mutableStateOf(!diff) }
        if (diff) TextButton({ expanded = !expanded }) { Text(if (expanded) "Hide diff" else "Show diff") }
        if (expanded) {
            AgentCode(output)
            AgentExport("run-${run.runId}-${event.seq}.txt", output)
            if (diff && run.turn == event.turn && run.control) {
                val paths = remember(output) { fileHeaders.findAll(output).map { it.groupValues[1] }.distinct().toList() }
                for (path in paths) TextButton({
                    if (run.question != null) {
                        session.draft.change = "${session.draft.change}\nDiff ${event.seq}, $path: ".trimStart()
                        session.draft.filter = AgentFilter("review")
                    } else {
                        session.draft.anchor = AgentAnchor(event.seq, path)
                        session.draft.filter = null
                    }
                }) { Text("Request changes · $path") }
            }
        }
    }
    val name = data.agentString("artifact")
    if (name != null && data.yes("done")) {
        val scope = rememberCoroutineScope()
        var file by remember { mutableStateOf<AgentArtifact?>(null) }
        var loading by remember { mutableStateOf(false) }
        TextButton({
            if (file != null) file = null else {
                loading = true
                scope.launch {
                    attempt { session.client.artifact(run.runId, name) }.onSuccess { file = it }.onFailure(session::error)
                    loading = false
                }
            }
        }, enabled = !loading) { Text(if (file != null) "Close artifact" else "Load artifact · $name") }
        file?.let { artifact ->
            val text = remember(artifact) { if (artifact.mime == "text/plain") artifact.bytes.decodeToString() else null }
            if (text != null) {
                AgentCode(text.take(8192))
                if (text.length > 8192) Text("Preview · save for complete text")
            }
            AgentExport(name + if (text != null) ".txt" else ".png", text, artifact)
        }
    }
}

@Composable
internal fun AgentCode(text: String) {
    SelectionContainer {
        Text(text, Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, softWrap = false)
    }
}

@Composable
internal fun AgentExport(name: String, text: String?, artifact: AgentArtifact? = null) {
    val clipboard = LocalClipboardManager.current
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(artifact?.mime ?: "text/plain")) { uri ->
        if (uri != null) scope.launch {
            message = attempt {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri)).use { it.write(artifact?.bytes ?: requireNotNull(text).encodeToByteArray()) }
                }
            }.fold({ "Saved" }, { "Couldn’t save this file." })
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (text != null && text.length <= 128 * 1024) TextButton({ clipboard.setText(AnnotatedString(text)) }) { Text("Copy") }
        TextButton({ save.launch(name) }) { Text("Save") }
    }
    message?.let { Text(it) }
}
