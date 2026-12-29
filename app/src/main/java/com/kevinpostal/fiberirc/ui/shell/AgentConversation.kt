package com.kevinpostal.fiberirc.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AgentNotice(text: String) {
    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium)
}
internal fun timeLabel(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
internal fun duration(ms: Long): String = when {
    ms < 1000 -> "$ms ms"
    ms < 60000 -> "${ms / 1000}s"
    else -> "${ms / 60000}m ${ms / 1000 % 60}s"
}

@Composable
internal fun AgentConversation(session: AgentSession, origin: String, foreground: Boolean, close: () -> Unit, legacy: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val draft = session.draft
    val filter = draft.filter
    val state = rememberLazyListState()
    val focus = remember { FocusRequester() }
    BackHandler { if (filter != null) draft.filter = null else close() }
    LaunchedEffect(session, foreground, session.reload, session.busy, session.denied) {
        if (foreground && !session.busy && !session.denied) session.watch()
    }
    LaunchedEffect(session.legacy) { if (session.legacy) legacy() }
    val run = session.tail
    Column(Modifier.fillMaxSize().testTag("agentConversation")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ if (filter != null) draft.filter = null else close() }) { Text(if (filter != null) "Chat" else "Back") }
            Text("Run ${session.id}", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (run != null) TextButton({ clipboard.setText(AnnotatedString("$origin/r/${session.id}")) }) { Text("Copy link") }
        }
        if (!session.online && !session.denied) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (session.busy) "Sending…" else if (!foreground) "Paused while away" else "Connecting…",
                Modifier.weight(1f).padding(horizontal = 12.dp))
            if (!session.busy) TextButton({ session.reload++ }) { Text("Reconnect") }
        }
        session.message?.let { AgentNotice(it) }
        if (run == null) return@Column
        val disconnected = !run.raw.yes("connected")
        val device = run.raw.agentString("device")
        val status = listOfNotNull(run.state, device, if (disconnected) "Computer offline" else null).joinToString(" · ")
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            val source = if (run.raw.agentString("origin") == "dm") "AgentBot" else run.channel
            TextButton({ close(); AppRouter.open(BufferLink.Buffer(run.network, source)) }) { Text(source) }
            if (run.question != null) TextButton({ draft.filter = AgentFilter("review") }) { Text("Review") }
            Text(status, style = MaterialTheme.typography.bodyMedium)
        }
        val tabs = listOf("plan" to "Plan", "activity" to "Activity", "files" to "Files", "commands" to "Terminal", "errors" to "Errors",
            "turns" to "Turns", "checkpoints" to "Checkpoints", "events" to "Log")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((view, title) in tabs) FilterChip(filter?.view == view, {
                draft.filter = if (filter?.view == view) null else AgentFilter(view)
            }, { Text(title) })
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val split = maxWidth >= 800.dp
            Row(Modifier.fillMaxSize()) {
                if (filter == null || split) Column(Modifier.weight(1f)) {
                    ConversationLog(session, run, state, foreground && filter == null, Modifier.weight(1f))
                    if (run.control) AgentComposer(session, run, focus, foreground)
                }
                if (filter != null) key(filter) {
                    if (split) VerticalDivider()
                    Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp)) {
                        when (filter.view) {
                            "review" -> AgentReviewEvidence(session, run, foreground)
                            "plan" -> AgentPlan(session, run)
                            else -> AgentInspector(session, run, filter)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationLog(session: AgentSession, run: AgentTail, state: LazyListState, focused: Boolean, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val draft = session.draft
    val entries = session.events
    val last = entries.lastOrNull()?.seq ?: 0
    val first = entries.firstOrNull()?.seq ?: 0
    var atEdge by remember { mutableStateOf(draft.visibleSeq == 0L) }
    var restored by remember { mutableStateOf(false) }
    val unseen = remember { run.read + 1 }
    fun index(seq: Long) = (seq - first).toInt() + 1
    LaunchedEffect(last, first) {
        if (last == 0L) return@LaunchedEffect
        if (!restored && draft.visibleSeq in first..last) state.scrollToItem(index(draft.visibleSeq), draft.offset)
        else if (atEdge) state.scrollToItem(entries.size + 1)
        restored = true
    }
    LaunchedEffect(state, restored, focused, session.online) {
        if (!restored || !focused) return@LaunchedEffect
        snapshotFlow {
            val visible = state.layoutInfo.visibleItemsInfo
            val top = visible.firstOrNull { it.key is Long }
            val seq = visible.lastOrNull { it.key is Long }?.key as? Long
            Triple(top?.key as? Long, seq, !state.canScrollForward)
        }.distinctUntilChanged().collect { (top, seq, bottom) ->
            if (state.isScrollInProgress || bottom) atEdge = bottom
            draft.visibleSeq = if (bottom) 0 else top ?: 0
            draft.offset = state.firstVisibleItemScrollOffset
            if (seq != null && session.online && seq > session.readSeq) {
                delay(200)
                if (state.layoutInfo.visibleItemsInfo.any { it.key == seq }) session.markRead(seq)
            }
        }
    }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("agentTimeline"), state = state,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("older") {
                if (first > 1) TextButton({ scope.launch { session.earlier() } }, enabled = !session.paging && session.online) {
                    Text(if (session.paging) "Loading history…" else "Earlier messages")
                }
            }
            items(entries, key = { it.seq }) { event ->
                if (event.seq == unseen && unseen > 1) Text("Since you left", style = MaterialTheme.typography.titleSmall)
                if (event.kind == "user_turn" || event.seq == first) Text("Turn ${event.turn} · ${timeLabel(event.at)}",
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.labelMedium)
                val data = event.data
                when (event.kind) {
                    "user_turn", "steer", "answer" -> {
                        Text(if (event.kind == "answer") "AgentBot" else "You", style = MaterialTheme.typography.labelLarge)
                        Text(data.agentString("text") ?: run.raw.agentString("task").orEmpty())
                    }
                    "checkpoint" -> Text(listOfNotNull(data.agentString("summary"), data.agentString("next")).joinToString("\n"))
                    "question" -> Text(data.agentString("summary") ?: "Review requested", style = MaterialTheme.typography.titleSmall)
                    "tool_started", "command", "tool_finished", "exit", "tests", "diff", "worker", "plan", "artifact" -> {
                        val title = listOfNotNull(data.agentString("command") ?: data.agentString("name") ?: data.agentString("tool") ?: event.kind,
                            data.agentString("status"), data.num("elapsedMs")?.let(::duration)).joinToString(" · ")
                        TextButton({ draft.filter = event.detailFilter() }) { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                    else -> Text(listOfNotNull(event.kind.replace('_', ' '), data.agentString("text") ?: data.agentString("reason")).joinToString(" · "))
                }
            }
            item("current") {
                if (unseen in 2..run.seq) {
                    Text("Since you left · ${run.seq - unseen + 1} updates", style = MaterialTheme.typography.titleSmall)
                    run.raw.record("checkpoint")?.let { checkpoint ->
                        val lastEvent = entries.lastOrNull()
                        if (lastEvent?.kind != "checkpoint" || lastEvent.seq != checkpoint.num("seq")) {
                            Text(listOfNotNull(checkpoint.agentString("summary"), checkpoint.agentString("next")).joinToString("\n"))
                        }
                    }
                    TextButton({
                        if (unseen >= first) scope.launch { state.scrollToItem(index(unseen)) }
                        else draft.filter = AgentFilter("events", start = unseen)
                    }) { Text("First unseen update") }
                }
                if (run.raw.agentString("answer") != null && run.events.none { it.kind == "answer" }) Text(run.raw.required("answer"))
                Text("Turn ${run.turn} · ${run.raw.num("callCount")} calls · ${run.raw.num("checkpointCount")} checkpoints",
                    style = MaterialTheme.typography.bodySmall)
                run.raw.agentString("reason")?.let { Text(it.replace('_', ' ')) }
                run.raw.num("resetAt")?.let { Text("Allowance resets ${timeLabel(it)}. Resume manually when ready.") }
                run.raw.agentString("uncertainCommand")?.let { Text("Result unknown: $it. Inspect the computer before resuming.") }
                run.question?.let { q ->
                    Button({ draft.filter = AgentFilter("review") }, Modifier.fillMaxWidth()) { Text("Review · ${q.summary}") }
                }
                AgentControls(session, run)
            }
        }
        if (!atEdge) TextButton({ scope.launch { state.scrollToItem(entries.size + 1); atEdge = true } }) {
            Text(if (session.readSeq < run.seq) "New updates · Jump to latest" else "Jump to latest")
        }
    }
}

private fun AgentEvent.detailFilter() = when {
    call != null -> AgentFilter("tool", call = call, turn = turn)
    kind == "diff" || kind == "artifact" -> AgentFilter("files", turn = turn)
    kind == "plan" -> AgentFilter("events", start = seq)
    kind == "worker" -> AgentFilter("activity", worker = data.agentString("workerId"), turn = turn)
    else -> AgentFilter("commands", turn = turn)
}

@Composable
private fun AgentControls(session: AgentSession, run: AgentTail) {
    if (!run.control) return
    val scope = rememberCoroutineScope()
    var stop by remember(run.revision) { mutableStateOf(false) }
    for (item in run.raw.agentRows("queue")) {
        Text("Queued · ${item.agentString("text")}")
        if (item.yes("truncated")) TextButton({ session.draft.filter = AgentFilter("events", start = item.num("seq")) }) { Text("Full message") }
        TextButton({ scope.launch { session.control(run, "unqueue", item.required("instructionId")) } }, enabled = session.writable) { Text("Cancel queued message") }
    }
    if (run.settled || run.state == "stopping") return
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (run.question == null) {
            val paused = run.state == "paused"
            TextButton({ scope.launch { session.control(run, if (paused) "resume" else "pause") } },
                enabled = session.writable && (!paused || run.raw.yes("connected"))) { Text(if (paused) "Resume" else "Pause") }
        }
        TextButton({ stop = true }, enabled = session.writable) { Text("Stop") }
    }
    if (stop) AlertDialog({ stop = false }, title = { Text("Stop this session?") }, text = { Text("This also cancels all queued messages.") },
        confirmButton = { TextButton({ stop = false; scope.launch { session.control(run, "stop") } }) { Text("Stop session") } },
        dismissButton = { TextButton({ stop = false }) { Text("Keep working") } })
}

@Composable
private fun AgentComposer(session: AgentSession, run: AgentTail, focus: FocusRequester, foreground: Boolean) {
    val draft = session.draft
    val scope = rememberCoroutineScope()
    var field by remember(draft) { mutableStateOf(TextFieldValue(draft.text, TextRange(draft.text.length))) }
    if (draft.text != field.text) field = TextFieldValue(draft.text)
    val route = when (field.text.trim()) {
        "/files" -> "files"; "/log" -> "events"; "/status" -> "plan"; "/terminal" -> "commands"; else -> null
    }
    val send = run.steer || run.follow
    val valid = foreground && session.writable && field.text.isNotBlank() && field.composition == null
    fun submit(queue: Boolean) {
        if (route != null) { draft.filter = AgentFilter(route); draft.text = ""; return }
        if (!valid || !(if (queue) run.queue else send)) return
        val text = field.text
        val anchor = draft.anchor
        scope.launch { session.send(run, if (queue) "queue" else if (run.follow) "followup" else "steer", text, anchor) }
    }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        draft.anchor?.let { anchor -> TextButton({ draft.anchor = null }) { Text("Remove file reference · ${anchor.path}", maxLines = 1) } }
        val label = when {
            !run.settled && run.raw.num("pendingCount") == 32L -> "Queue full · cancel a queued message"
            run.question != null -> "Queue for later, not an answer"
            run.raw.yes("steerPending") -> "Steer pending · queue for later"
            run.steer -> "Steer at the next safe step"
            else -> "Private follow-up"
        }
        OutlinedTextField(field, { if (it.text.length <= 8192) { draft.text = it.text; field = it } },
            Modifier.fillMaxWidth().focusRequester(focus).testTag("agentComposer").onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed && field.composition == null) {
                    submit(false); true
                } else false
            }, label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, maxLines = 4)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (run.queue && route == null) TextButton({ submit(true) }, enabled = valid) { Text("Queue") }
            if (send || route != null) Button({ submit(false) }, enabled = route != null || valid) {
                Text(if (route != null) "Open" else if (run.steer) "Steer" else "Send")
            }
        }
    }
}
