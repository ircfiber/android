package com.kevinpostal.fiberirc.ui.shell

import android.app.Activity
import android.app.KeyguardManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcSessionState
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

@Composable
internal fun AgentHomeProvider(deps: Deps, session: IrcSessionState.Session, content: @Composable () -> Unit) {
    if (session.account == null) { content(); return }
    val home = remember(session) { AgentHomeState(deps.agentClient(session), deps.api.siteOrigin) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val lock = LocalContext.current.getSystemService(KeyguardManager::class.java)
    val active = lifecycle == Lifecycle.State.RESUMED && !lock.isDeviceLocked
    DisposableEffect(home) {
        onDispose {
            home.clear()
            AppRouter.agentReview.value?.let(AppRouter::closeAgent)
        }
    }
    val updates by deps.push.agentBots.changes.collectAsState()
    LaunchedEffect(home, active, home.refresh, updates) {
        home.foreground = active
        if (active) while (true) { home.update(); delay(15000) }
    }
    CompositionLocalProvider(LocalAgentHome provides home, content = content)
}

@Composable
internal fun AgentHomeAction(router: HubRouter) {
    val home = LocalAgentHome.current ?: return
    val hub = home.hub ?: return
    if (hub.enabled || !hub.available) return
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        scope.launch {
            home.update(true)
            if (home.hub?.enabled == true) router.select(HubTab.AGENTBOT)
        }
    }, enabled = home.foreground && !home.changing, modifier = Modifier.fillMaxWidth().testTag("agentAdd")) {
        Text("Add AgentBot")
    }
    home.problem?.let { AgentNotice(it) }
}


@Composable
internal fun AgentWorkspace(home: AgentHomeState) {
    val hub = home.hub ?: return
    val scope = rememberCoroutineScope()
    val window = (LocalContext.current as? Activity)?.window
    DisposableEffect(window) {
        val secure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (!secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val link by AppRouter.agentReview.collectAsState()
    val focus = remember { FocusRequester() }
    var requestSearch by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val selected = home.selected
    BackHandler(selected != null) { home.selected = null }
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().imePadding().padding(bottom = LocalBottomBarInset.current)
        .onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.K) {
                home.selected = null; requestSearch = true; true
            } else false
        }) {
        val wide = maxWidth >= 760.dp
        Row(Modifier.fillMaxSize()) {
            if (wide || selected == null) {
                LaunchedEffect(requestSearch) { if (requestSearch) { focus.requestFocus(); requestSearch = false } }
                SessionList(home, focus, onNew = { starting = true }, onRemove = { removing = true },
                    modifier = if (wide) Modifier.width(312.dp) else Modifier.fillMaxWidth())
            }
            if (wide) VerticalDivider()
            if (selected != null && link == null) key(selected) {
                val session = remember { AgentSession(home.client, selected, home.draft(selected)) }
                AgentConversation(session, home.origin, home.foreground, close = { home.selected = null }, legacy = {
                    home.selected = null; AppRouter.openAgent(AgentBotRoute.workspace(selected, home.origin))
                })
            } else if (wide && selected == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Select a session to see its conversation.") }
            }
        }
    }
    if (starting) NewAgentSession(home, hub) { starting = false }
    if (removing) AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove AgentBot from Hub?") },
        text = { Text("This hides the tab and clears private drafts. Sessions keep running. Your computer and channel bot stay connected.") },
        confirmButton = { TextButton(onClick = {
            removing = false
            scope.launch { home.update(false) }
        }) { Text("Remove AgentBot") } }, dismissButton = { TextButton({ removing = false }) { Text("Cancel") } })
}

private val groups = listOf("attention" to "Needs you", "active" to "In progress", "recent" to "Recent")

@Composable
private fun SessionList(home: AgentHomeState, focus: FocusRequester, onNew: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    var group by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val query = home.query
    val sessions = remember(query, group, revision) { mutableStateListOf<JsonObject>() }
    var cursor by remember(query, group, revision) { mutableStateOf<String?>(null) }
    var through by remember(query, group, revision) { mutableStateOf<Long?>(null) }
    var more by remember(query, group, revision) { mutableStateOf<String?>(null) }
    var error by remember(query, group, revision) { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(home.foreground, query, group, revision, cursor, home.refresh) {
        if (!home.foreground) return@LaunchedEffect
        if (query.isNotEmpty()) delay(250)
        do {
            loading = true
            val result = attempt {
                val page = home.client.workspace("sessions/search", buildJsonObject {
                    if (query.isNotBlank()) put("query", query.trim())
                    group?.let { put("group", it) }; cursor?.let { put("cursor", it) }; put("limit", 40)
                })
                val stamp = page.counter("through")
                require(cursor == null || stamp == through)
                val rows = page.agentRows("items")
                rows.forEach { it.runId(); it.required("title"); it.required("state") }
                if (cursor == null) sessions.clear()
                sessions.addAll(rows.filter { row -> sessions.none { it.runId() == row.runId() } })
                through = stamp; more = page.agentString("cursor"); error = null
            }
            loading = false
            result.exceptionOrNull()?.let {
                if (it.accessLost) home.clear() else error = it.agentMessage
            }
            if (cursor != null || result.isFailure) break
            delay(15000)
        } while (true)
    }
    Column(modifier.fillMaxHeight().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("AgentBot", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            TextButton(onNew, enabled = home.foreground && home.hub?.available == true) { Text("New session") }
        }
        OutlinedTextField(query, { if (it.length <= 256) home.query = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("agentSearch"),
            singleLine = true, label = { Text("Search sessions") })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((id, label) in groups) FilterChip(group == id, { group = if (group == id) null else id }, { Text(label) })
        }
        if (loading && sessions.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        (error ?: home.problem)?.let { AgentNotice(it) }
        LazyColumn(Modifier.weight(1f).testTag("agentSessionList")) {
            if (!loading && error == null && sessions.isEmpty()) item {
                Text(if (more != null) "No matches on this page." else if (query.isNotEmpty() || group != null) "No matching sessions."
                    else "Start a private session or ask AgentBot in your channel.")
            }
            for ((key, label) in groups) {
                val rows = sessions.filter { it.agentString("group") == key }
                if (rows.isEmpty()) continue
                item(key) { Text(label, Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall) }
                items(rows, key = { it.runId() }) { row ->
                    val id = row.runId()
                    Column(Modifier.fillMaxWidth().clickable {
                        if (row.agentString("profile") == "ocean-codex") home.selected = id
                        else AppRouter.openAgent(AgentBotRoute.workspace(id, home.origin))
                    }.semantics { selected = home.selected == id }.testTag("agentSession$id").padding(vertical = 12.dp)) {
                        Text(row.required("title"), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val unread = if (row.yes("unread")) "Unread · " else ""
                        Text("$unread$id · ${row.agentString("channel")} · ${row.agentString("state")} · Turn ${row.num("turn")}", style = MaterialTheme.typography.bodySmall)
                        row.record("latest")?.agentString("text")?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                    HorizontalDivider()
                }
            }
            if (more != null) item { OutlinedButton({ cursor = more }, enabled = !loading) { Text("More sessions") } }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ revision++ }) { Text("Refresh") }
            TextButton(onRemove, enabled = home.foreground && !home.changing) { Text("Remove from Hub") }
        }
    }
}

@Composable
private fun NewAgentSession(home: AgentHomeState, hub: AgentHub, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf<AgentTarget?>(hub.targets.singleOrNull()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog(close, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("New private session", style = MaterialTheme.typography.titleLarge)
                Text("Only you see this work. The isolated checkout starts at committed HEAD.")
                if (hub.targets.isEmpty()) Text("No paired computer is ready. In AgentBot settings, pair a computer and bind a channel you own.")
                for (target in hub.targets) {
                    val selected = target == chosen
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { chosen = target }.semantics { this.selected = selected },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected, { chosen = target }, enabled = !busy)
                        Text(listOfNotNull(target.channel, target.device, target.model, if (target.connected) "Connected" else "Offline").joinToString(" · "))
                    }
                }
                OutlinedTextField(home.newTask, { if (it.length <= 8192) home.newTask = it }, Modifier.fillMaxWidth().testTag("agentTask"),
                    label = { Text("What should AgentBot do?") }, maxLines = 6, enabled = !busy)
                error?.let { AgentNotice(it) }
                val target = chosen?.takeIf { it in hub.targets && it.connected }
                Button({
                    val task = home.newTask
                    if (!busy && target != null) {
                        busy = true
                        scope.launch {
                            val result = attempt { home.client.workspace("sessions", target.start(task)).runId() }
                            busy = false
                            result.onSuccess { home.selected = it; home.newTask = ""; home.refresh++; close() }
                                .onFailure { error = it.agentMessage; home.refresh++ }
                        }
                    }
                }, enabled = home.foreground && !busy && target != null && home.newTask.isNotBlank()) { Text("Start privately") }
                TextButton(close) { Text("Cancel") }
            }
        }
    }
}
