package com.kevinpostal.fiberirc.ui.shell

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

private class RequestedDecision(val shown: AgentTail, val choice: String, val changes: String)

/** Site reauthentication never submits a decision. Device confirmation binds one explicit choice to this evidence. */
@Composable
internal fun AgentReviewEvidence(session: AgentSession, run: AgentTail, foreground: Boolean) {
    val q = run.question
    if (q == null) {
        Text("No current request. Earlier decisions are in the log.")
        return
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val list = rememberLazyListState()
    val draft = session.draft
    var password by remember(q, foreground) { mutableStateOf("") }
    var pending by remember { mutableStateOf<RequestedDecision?>(null) }
    var authenticated by remember { mutableStateOf<RequestedDecision?>(null) }
    val verified = q.kind == "command" || session.confirmed?.sameReview(run) == true
    val enabled = foreground && session.writable && pending == null && authenticated == null
    val approve = when (q.kind) {
        "apply" -> "Apply patch on Ocean"
        "publish" -> "Open draft PR"
        else -> "Allow exact command"
    }
    val credential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val decision = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (result.resultCode == Activity.RESULT_OK) authenticated = decision
        else session.message = "No decision sent."
    }
    fun choose(choice: String) {
        if (!enabled || !verified) return
        val lock = context.getSystemService(KeyguardManager::class.java)
        val label = when (choice) { "yes" -> approve; "change" -> "Request changes"; else -> "Decline request" }
        @Suppress("DEPRECATION")
        val prompt = if (lock.isDeviceSecure) lock.createConfirmDeviceCredentialIntent("AgentBot · Run ${run.runId}", label) else null
        if (prompt == null) { session.message = "Set a device screen lock to answer here."; return }
        pending = RequestedDecision(run, choice, draft.change)
        try { credential.launch(prompt) } catch (_: ActivityNotFoundException) {
            pending = null; session.message = "Device confirmation isn’t available. No decision sent."
        }
    }
    LaunchedEffect(foreground, session.online, authenticated) {
        val decision = authenticated ?: return@LaunchedEffect
        if (foreground && session.online) {
            authenticated = null
            scope.launch { session.decide(decision.shown, decision.choice, decision.changes) }
        }
    }
    LaunchedEffect(q, verified) { list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().testTag("agentReviewEvidence"), state = list,
        verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Text("Turn ${run.turn} · Revision ${q.revision}", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(q.summary)
            Text("${run.network} · ${run.channel} · ${run.raw.agentString("device").orEmpty()}")
            if (q.kind == "publish") Text("Draft only. No merge or deployment.")
            if (q.kind == "apply") Text("Applies to the paired checkout. No commit, push or deployment.")
            if (!session.busy && !run.exact) Text("The evidence is incomplete or out of date. Approval is blocked.")
        }
        q.evidence?.record("repo")?.let { repo -> item { Text("Repository and target"); ReviewFields(repo) } }
        item { ReviewFields(q.inputs) }
        val proof = q.evidence
        if (proof != null) {
            val tests = proof["tests"] as? kotlinx.serialization.json.JsonArray
            item {
                Text("Test results", style = MaterialTheme.typography.titleMedium)
                if (tests.isNullOrEmpty()) Text("No tests recorded.")
            }
            tests?.forEach { entry -> if (entry is JsonObject) item { ReviewFields(entry) } }
            proof.agentString("patch")?.let { patch ->
                item { Text("Exact diff", style = MaterialTheme.typography.titleMedium) }
                item { AgentCode(patch) }
            }
        }
        if (run.reviewable) {
            if (!verified) item {
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    label = { Text("IRC Fiber password") })
                Button({
                    val input = password
                    password = ""
                    scope.launch { session.reauth(run, input) }
                }, enabled = enabled && password.isNotEmpty()) { Text("Confirm identity and review again") }
            } else item {
                if (run.exact) Button({ choose("yes") }, Modifier.fillMaxWidth(), enabled = enabled) { Text(approve) }
                OutlinedButton({ choose("no") }, Modifier.fillMaxWidth(), enabled = enabled) {
                    Text(if (q.kind == "apply") "Leave unapplied" else "Decline")
                }
                OutlinedTextField(draft.change, { if (it.length <= 8192) draft.change = it }, Modifier.fillMaxWidth(),
                    maxLines = 6, label = { Text("What should change?") })
                TextButton({ choose("change") }, enabled = enabled && draft.change.isNotBlank()) { Text("Request changes") }
            }
        } else item { Text("This request is no longer available for your answer.") }
    }
}
