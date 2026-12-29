package com.kevinpostal.fiberirc.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.ui.shell.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

private val receiptTag = Regex("[1-9][0-9]{0,19}/(?:ask/[1-9][0-9]{0,19}|(?!ask$|step$)[a-z][a-z0-9_-]*)")
private val wireId = Regex("[^\\s\\x00-\\x1f,;:]{1,128}")
internal data class ReceiptCandidate(val row: String, val msgid: String, val hint: String)
internal data class VerifiedReceipt(val run: AgentTail, val collapsed: Boolean, val showOutput: Boolean)

internal fun IrcLine.candidate(target: String): ReceiptCandidate? {
    val tag = receipt ?: return null
    if (kind != IrcLineKind.MESSAGE && kind != IrcLineKind.NOTICE || e2e != null || redacted || edited ||
        tag.account != "AgentBot" || tag.target != target || !target.startsWith('#') || !receiptTag.matches(tag.run)) return null
    return ReceiptCandidate(id, msgid?.takeIf(wireId::matches) ?: return null, tag.run)
}

/** No text, nick or URL matching. Reject ambiguous ids in either direction; preserve the original row keys. */
internal suspend fun resolveReceipts(
    client: AgentWorkspaceClient, network: String, target: String, visible: List<ReceiptCandidate>,
): Map<String, VerifiedReceipt> {
    val unique = visible.groupingBy { it.msgid }.eachCount()
    val output = mutableMapOf<String, VerifiedReceipt>()
    val runs = mutableMapOf<String, AgentTail>()
    for (batch in visible.filter { unique[it.msgid] == 1 }.chunked(100)) {
        val request = buildJsonObject {
            put("networkId", network); put("target", target)
            putJsonArray("messages") {
                for (row in batch) addJsonObject { put("msgid", row.msgid); put("account", "AgentBot"); put("run", row.hint) }
            }
        }
        val found = client.workspace("runs/resolve", request).agentRows("items").groupBy { it.agentString("msgid") }
        for (row in batch) {
            val result = found[row.msgid]?.singleOrNull() ?: continue
            val id = result.agentString("runId") ?: continue
            val part = result.agentString("part") ?: continue
            if (row.hint != "$id/$part") continue
            val prior = runs[id]
            val tail = prior ?: client.tail(id)
            if (tail.network != network || tail.channel != target || tail.raw.yes("encrypted")) continue
            if (tail.ocean && (part !in setOf("started", "done") || result.num("turn") == null ||
                    result.counter("seq") > tail.seq || tail.raw.agentString("origin") != "channel")) continue
            runs[id] = tail
            val sameTurn = !tail.ocean || (tail.turn == result.num("turn") && !tail.raw.yes("channelClosed"))
            output[row.row] = VerifiedReceipt(tail, prior != null, sameTurn)
        }
    }
    return output
}


@Composable
internal fun agentCards(network: String, target: String, rows: List<ChatRow>, list: LazyListState): Map<String, VerifiedReceipt> {
    val home = LocalAgentHome.current ?: return emptyMap()
    if (!home.foreground || home.hub?.enabled != true || network.isEmpty() || !target.startsWith('#')) return emptyMap()
    val visible by remember(rows, list, target) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.mapNotNull { (rows.getOrNull(it.index - 1) as? ChatRow.Line)?.candidate(target) } }
    }
    var cards by remember(home, network, target) { mutableStateOf(emptyMap<String, VerifiedReceipt>()) }
    LaunchedEffect(home, network, target, visible) {
        val candidates = visible
        if (candidates.isEmpty()) { cards = emptyMap(); return@LaunchedEffect }
        cards = cards.filterKeys { key -> candidates.any { it.row == key } }
        delay(100)
        while (true) {
            cards = attempt { resolveReceipts(home.client, network, target, candidates) }.getOrNull().orEmpty()
            delay(15000)
        }
    }
    return cards
}

@Composable
internal fun AgentQuickRun(receipt: VerifiedReceipt) {
    val home = LocalAgentHome.current ?: return
    val run = receipt.run
    if (receipt.collapsed) {
        Text("Run ${run.runId} · updated above", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium)
        return
    }
    var expanded by remember(run.runId) { mutableStateOf(false) }
    val raw = run.raw
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("agentQuickRun")) {
        Column(Modifier.padding(12.dp)) {
            if (receipt.showOutput) {
                Text(raw.required("task"), style = MaterialTheme.typography.titleMedium)
                val elapsed = duration(raw.counter("updated") - raw.counter("created"))
                val calls = raw.counter("callCount")
                Text("${run.state} · $elapsed · $calls ${if (calls == 1L) "call" else "calls"}", style = MaterialTheme.typography.labelMedium)
                val answer = raw.agentString("answer")
                if (answer != null) Text(answer, maxLines = if (expanded) Int.MAX_VALUE else 3)
                val output = run.events.lastOrNull { it.kind == "exit" }?.data?.agentString("output")
                if (!output.isNullOrEmpty() || (answer?.length ?: 0) > 120) {
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "Hide output" else "Show output") }
                    if (expanded && output != null) {
                        Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) { AgentCode(output) }
                        AgentExport("run-${run.runId}.txt", output)
                    }
                }
            } else Text("Run ${run.runId} · Open privately to see updates")
            // AgentExport scrolls its own actions and needs a bounded remaining width.
            Row(Modifier.fillMaxWidth()) {
                Button({ AppRouter.openAgent(AgentBotRoute.workspace(run.runId, home.origin)) }) {
                    Text(if (receipt.showOutput && run.question != null) "Review" else "Open session")
                }
                if (receipt.showOutput && raw.agentString("answer") != null) AgentExport("answer-${run.runId}.txt", raw.agentString("answer"))
            }
        }
    }
}
