package com.kevinpostal.fiberirc.ui.shell

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.api.AgentBotFailure
import com.kevinpostal.fiberirc.data.api.AgentDecision
import com.kevinpostal.fiberirc.data.api.AgentRun
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.e2ee.E2eeOp
import com.kevinpostal.fiberirc.data.irc.IrcSessionState
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

@Composable
internal fun AgentBotReviewHost(deps: Deps, session: IrcSessionState.Session) {
    val route by AppRouter.agentReview.collectAsStateWithLifecycle()
    val current = route ?: return
    key(current, session) {
        val close = { AppRouter.closeAgent(current) }
        Dialog(onDismissRequest = close, properties = DialogProperties(
            usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn,
        )) {
            val userId = session.account?.id.orEmpty()
            val api = remember { deps.api.agentBot(userId, current.origin, deps.push.agentBots::current) {
                deps.session.value === session && AppRouter.agentReview.value === current
            } }
            val home = LocalAgentHome.current
            val detail = remember { AgentSession(api, current.runId, AgentDraft(), current.push) }
            if (!current.actionRequested && !detail.legacy && home != null) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) {
                        AgentConversation(detail, current.origin, home.foreground, close, legacy = { detail.legacy = true })
                    }
                }
                return@Dialog
            }
            val service = session.manager.e2ee
            AgentBotReview(current.runId, { current.takeAction(session) }, current.actionRequested,
                load = { decision ->
                    if (decision?.reviewed == null && decision != null &&
                        current.push?.let { deps.push.agentBots.current(it) } != true) throw AgentBotFailure(AgentBotFailure.CHANGED)
                    val bridge = service?.takeIf { it.userId == userId }
                    api.load(current.runId, current.push, decision, if (bridge == null) null else { args ->
                        if (bridge.userId != userId || deps.session.value !== session) throw AgentBotFailure(AgentBotFailure.ENCRYPTED)
                        bridge.request(E2eeOp.SendAgentBotAnswer, args)
                    })
                }, close = close)
        }
    }
}

private const val NOT_SENT = "No answer sent. Review the current request."
private const val LOGIN_NEEDED = "No answer sent. Check the latest request before deciding."
private const val AUTH_NEEDED = "No answer sent. Set up a device screen lock to answer here."
private const val WAITING = "Waiting for confirmation. Refresh to check the latest run."

/** Device authentication is always initiated for exactly one decision. Failed attempts fall back to a GET only. */
@Composable
internal fun AgentBotReview(
    runId: String,
    takeAction: () -> String?,
    actionRequested: Boolean,
    load: suspend (AgentDecision?) -> AgentRun,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var run by remember { mutableStateOf<AgentRun?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var authenticating by remember { mutableStateOf<AgentDecision?>(null) }
    var submitted by remember { mutableStateOf<Pair<String, Long>?>(null) }

    fun refresh(decision: AgentDecision? = null, notice: String? = null) {
        if (busy) return
        busy = true
        message = notice
        run = null
        scope.launch {
            val result = attempt { load(decision) }
            val error = result.exceptionOrNull()
            if (error == null) {
                run = result.getOrThrow()
                if (decision != null) submitted = run?.question?.let { it.id to it.revision }
            } else {
                message = (error as? AgentBotFailure)?.reason ?: if (decision != null) {
                    "Couldn't confirm your answer. Check the run before deciding again."
                } else "Couldn't load this run. Check your connection and refresh."
                // Never replay a write. A fresh, authorized read can show a changed question or a late receipt.
                if (decision != null && message != AgentBotFailure.ACCOUNT && message != AgentBotFailure.UNAVAILABLE) {
                    run = attempt { load(null) }.getOrNull()
                }
            }
            busy = false
        }
    }

    val credential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val action = authenticating ?: return@rememberLauncherForActivityResult
        authenticating = null
        if (result.resultCode == Activity.RESULT_OK) refresh(action) else refresh(notice = NOT_SENT)
    }
    fun authenticate(decision: AgentDecision) {
        if (busy || authenticating != null) return
        val lock = context.getSystemService(KeyguardManager::class.java)
        val operation = when {
            decision.choice == "no" -> "Decline request"
            decision.reviewed == null || decision.reviewed.question?.kind == "publish" -> "Open the reviewed pull request"
            decision.confirmedAmount != null -> "Approve ${dollars(decision.confirmedAmount)}"
            else -> "Approve request"
        }
        // The system credential screen covers the entire supported range (API 26+), including PIN-only devices.
        @Suppress("DEPRECATION")
        val prompt = if (lock.isDeviceSecure) lock.createConfirmDeviceCredentialIntent("AgentBot · Run $runId", operation) else null
        if (prompt == null) { refresh(notice = AUTH_NEEDED); return }
        authenticating = decision
        try {
            credential.launch(prompt)
        } catch (_: ActivityNotFoundException) {
            authenticating = null
            refresh(notice = AUTH_NEEDED)
        }
    }
    LaunchedEffect(Unit) {
        val choice = takeAction()
        if (choice != null) authenticate(AgentDecision(choice))
        else refresh(notice = if (actionRequested) LOGIN_NEEDED else null)
    }
    val locked = busy || authenticating != null
    val status = run?.question?.let { if (submitted == (it.id to it.revision) || it.pending) WAITING else null }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("AgentBot · Run $runId", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = close) { Text("Close") }
            }
            if (locked) LinearProgressIndicator(Modifier.fillMaxWidth())
            (message ?: status)?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                run?.let { snapshot -> AgentSnapshot(snapshot, enabled = !locked && status == null, decide = ::authenticate) }
            }
            OutlinedButton(onClick = { refresh() }, enabled = !locked, modifier = Modifier.fillMaxWidth()) { Text("Refresh") }
        }
    }
}

private val pretty = Json { prettyPrint = true }
private fun dollars(micro: Long) = "$" + BigDecimal.valueOf(micro, 6).stripTrailingZeros().toPlainString()

@Composable
internal fun ReviewFields(fields: JsonObject, amount: Long? = null) {
    for ((key, value) in fields) {
        val label = when (key) {
            "amount" -> "New limit"
            "cwd" -> "Working directory"
            "repoId" -> "Repository ID"
            "recipientId" -> "Recipient account ID"
            "body" -> "Message"
            "toolId" -> "Tool ID"
            else -> key.replaceFirstChar { it.uppercase() }
        }
        val text = when {
            key == "amount" && amount != null -> dollars(amount)
            value is JsonPrimitive -> value.content
            else -> pretty.encodeToString(JsonElement.serializer(), value)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (key in setOf("command", "cwd", "branch", "tree", "patch", "base", "tests")) FontFamily.Monospace else null)
        }
    }
}

@Composable
private fun AgentSnapshot(run: AgentRun, enabled: Boolean, decide: (AgentDecision) -> Unit) {
    Text("${run.channel} · ${run.state.replaceFirstChar { it.uppercase() }} · ${dollars(run.cost)}")
    if (run.encrypted) Text("Encrypted conversation. Replies stay encrypted.")
    Text(run.task, style = MaterialTheme.typography.titleMedium)
    run.question?.let { q ->
        Text("${q.kind.replaceFirstChar { it.uppercase() }} · Revision ${q.revision}")
        Text(q.summary, style = MaterialTheme.typography.titleMedium)
        ReviewFields(q.inputs, q.amount)
        if (run.answerable && enabled) {
            var confirm by remember(q) { mutableStateOf(false) }
            val approve = when (q.kind) {
                "publish" -> "Open it"
                "draft", "post" -> "Send"
                "budget" -> "Review budget increase"
                else -> "Approve"
            }
            if (q.amount != null && confirm) {
                val amount = requireNotNull(q.amount)
                Text("Confirm the new spending amount: ${dollars(amount)}")
                Button({ decide(AgentDecision("yes", run, amount)) }, Modifier.fillMaxWidth()) { Text("Confirm ${dollars(amount)}") }
                TextButton({ confirm = false }) { Text("Cancel") }
            } else {
                Button({ if (q.amount == null) decide(AgentDecision("yes", run)) else confirm = true },
                    Modifier.fillMaxWidth()) { Text(approve) }
                OutlinedButton({ decide(AgentDecision("no", run)) }, Modifier.fillMaxWidth()) {
                    Text(if (q.kind == "draft" || q.kind == "post") "Don’t send" else "Not now")
                }
            }
        } else if (!q.pending && !run.answerable) Text("This request isn't open for your answer.")
    }
    if (run.events.isNotEmpty()) {
        var show by remember(run.id) { mutableStateOf(false) }
        TextButton({ show = !show }) { Text(if (show) "Hide run details" else "Show run details") }
        if (show) for (event in run.events) {
            if (event is JsonObject) {
                val data = event["data"] as? JsonObject
                if (data != null && event["kind"] is JsonPrimitive) {
                    Text((event.getValue("kind") as JsonPrimitive).content.replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleSmall)
                    ReviewFields(data)
                } else ReviewFields(event)
            } else Text(pretty.encodeToString(JsonElement.serializer(), event), fontFamily = FontFamily.Monospace)
        }
    }
}
