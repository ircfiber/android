package com.kevinpostal.fiberirc.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Instant

@Composable
internal fun ArchiveResultsPane(
    api: SiteApi, network: String, channel: String, input: String, setInput: (String) -> Unit,
    blockList: BlockListStore, live: (String) -> Unit,
) {
    val colors = LocalFiberIrcColors.current
    var all by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf("") }
    var dateOpen by remember { mutableStateOf(false) }
    val query = remember(input, day, all) { ArchiveQuery(network, channel, all, input, day) }
    val masks by blockList.masks.collectAsState()
    fun ignored(nick: String, mask: String) = blockList.matchesIdentity(nick, mask.substringAfter('!'))
    key(query, masks) {
        var matches by remember { mutableStateOf(emptyList<ArchiveHit>()) }
        var context by remember { mutableStateOf(emptyList<ArchiveHit>()) }
        var suggestions by remember { mutableStateOf(emptyList<ArchiveSender>()) }
        var selected by remember { mutableStateOf<ArchiveHit?>(null) }
        var index by remember { mutableStateOf("") }
        var next by remember { mutableStateOf<String?>(null) }
        var request by remember { mutableStateOf<String?>(null) }
        var retry by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<String?>(null) }
        val list = rememberLazyListState()
        val current = selected
        val queryProblem = query.problem
        fun back() { selected = null; context = emptyList(); failure = null }
        BackHandler(enabled = current != null) { back() }
        LaunchedEffect(query, retry, request) {
            if (queryProblem != null || selected != null) return@LaunchedEffect
            busy = true
            failure = null
            try {
                if (request == null) delay(300)
                val page = query.search(api, request)
                val visible = page.hits.filterNot { ignored(it.nick, it.hostmask) }
                matches = if (request == null) visible else (matches + visible).distinctBy { it.rowId }
                next = page.nextCursor?.takeUnless { it == request }
                index = when {
                    page.archiveState == "gap" -> "The archive has gaps. Some messages may be missing."
                    page.indexState == "catching_up" -> "Indexing recent messages. Results may be incomplete."
                    page.archiveState != "healthy" -> "Some history isn't available yet."
                    else -> ""
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = "Couldn't load history. Try again or start a new search." }
            finally { busy = false }
        }
        LaunchedEffect(query) {
            if (query.sender.isEmpty() || queryProblem != null) return@LaunchedEffect
            delay(200)
            try { suggestions = query.senders(api).filterNot { ignored(it.nick, it.hostmask) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { suggestions = emptyList() }
        }
        LaunchedEffect(current, retry) {
            if (current == null) return@LaunchedEffect
            busy = true
            failure = null
            try {
                context = current.context(api).filterNot { ignored(it.nick, it.hostmask) }
                if (context.none { it.rowId == current.rowId }) failure = "This result isn't available anymore."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = "Couldn't load this conversation." }
            finally { busy = false }
        }
        if (current == null) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { all = false }, enabled = all) { Text("This channel") }
                TextButton(onClick = { all = true }, enabled = !all) { Text("All channels") }
                TextButton(onClick = { dateOpen = !dateOpen }) { Text(day.ifEmpty { "UTC day" }) }
                if (day.isNotEmpty()) TextButton(onClick = { day = "" }) { Text("Clear day") }
            }
            if (dateOpen) OutlinedTextField(day, { day = it }, label = { Text("UTC day (YYYY-MM-DD)") }, singleLine = true)
            if (suggestions.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
                suggestions.forEach { sender -> TextButton(onClick = { setInput(query.withSender(sender.nick)) }) { Text(sender.nick) } }
            }
            if (index.isNotEmpty()) Text(index, color = colors.textSecondary)
        } else Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = ::back) { Text("Back to results") }
            TextButton(onClick = { live(current.channel) }) { Text("Return to live · ${current.channel}") }
        }
        if (busy) Text("Loading…", color = colors.textSecondary)
        val problem = failure
        if (problem != null) {
            Text(problem)
            TextButton(onClick = { retry++ }) { Text("Retry") }
            if (request != null && current == null) TextButton(onClick = { request = null }) { Text("Restart search") }
        }
        if (queryProblem != null) Text(queryProblem)
        else if (!busy && failure == null && matches.isEmpty()) Text("No messages matched.")
        val scroll = if (current == null) list else rememberLazyListState(context.indexOfFirst { it.rowId == current.rowId }.coerceAtLeast(0))
        if (current != null && context.isNotEmpty()) LaunchedEffect(context) {
            scroll.scrollToItem((context.indexOfFirst { it.rowId == current.rowId } - 2).coerceAtLeast(0))
        }
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = 80.dp)) {
            items(if (current == null) matches else context, key = { it.rowId }) { row ->
                val match = row.rowId == current?.rowId
                Column(Modifier.fillMaxWidth().clickable(enabled = current == null && !busy) { selected = row }.padding(12.dp)) {
                    Text("${row.channel} · ${row.nick} · ${Instant.ofEpochMilli(row.t)}", color = colors.textSecondary)
                    Text(IrcFormatting.strip(row.text), fontWeight = if (match) FontWeight.Bold else FontWeight.Normal,
                        color = if (match) colors.link else colors.heading)
                }
            }
            if (current == null && next != null && !busy && failure == null) item {
                TextButton(onClick = { request = next }) { Text("Load more") }
            }
        }
    }
}
