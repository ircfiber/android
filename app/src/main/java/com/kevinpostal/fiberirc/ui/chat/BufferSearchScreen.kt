package com.kevinpostal.fiberirc.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.data.prefs.TimestampFormat
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.OutlinedButton
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.nickColor
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

/** Page requests one "Search older messages" run may send. */
private const val OLDER_PAGE_BUDGET = 10

/**
 * Gear → Search (ports `BufferSearchViewController`): the messages in one conversation that contain the query, newest
 * first, with the matches highlighted. It searches the rows this device holds; through the bouncer, "Search older
 * messages" pages in earlier history (up to 10 pages, stopping at the first page that adds a match). Tapping a result
 * calls [onSelect] with its line: the chat comes back scrolled to that message and flashes it.
 */
@Composable
fun BufferSearchScreen(
    api: com.kevinpostal.fiberirc.data.api.SiteApi,
    client: IrcClient,
    buffer: IrcBuffer,
    blockList: BlockListStore,
    accountSettings: AccountSettingsStore,
    deviceSettings: DeviceSettingsStore,
    onSelect: (IrcLine) -> Unit,
    onLive: (String) -> Unit,
    onClose: () -> Unit,
    initial: String = "",
) {
    val masks by blockList.masks.collectAsState()
    val display by accountSettings.display.collectAsState()
    val device by deviceSettings.settings.collectAsState()
    val colors = LocalFiberIrcColors.current

    var query by remember(initial) { mutableStateOf(initial) }
    var results by remember { mutableStateOf(emptyList<BufferSearch.Match>()) }
    /** Bumped by live rows (debounced re-search) and by events that change the footer. */
    var liveRevision by remember { mutableIntStateOf(0) }
    var chromeRevision by remember { mutableIntStateOf(0) }
    var pagingOlder by remember { mutableStateOf(false) }
    var olderPagesLeft by remember { mutableIntStateOf(0) }
    var resultsBeforeOlder by remember { mutableIntStateOf(0) }

    fun runSearch() {
        results = BufferSearch.matches(buffer.lines, query) { line ->
            buffer.kind != com.kevinpostal.fiberirc.data.irc.IrcBufferKind.QUERY &&
                blockList.matchesIdentity(line.sender.orEmpty(), line.senderMask)
        }
        chromeRevision++
    }

    fun finishOlderSearch() {
        pagingOlder = false
        olderPagesLeft = 0
        chromeRevision++
    }

    /** Requests the next page, or ends the run when the budget is spent or nothing can be requested. */
    fun loadNextOlderPage() {
        if (olderPagesLeft > 0 && client.requestOlderHistory(buffer)) {
            olderPagesLeft--
            chromeRevision++
        } else {
            finishOlderSearch()
        }
    }

    val listener = remember(client, buffer) {
        val target = buffer
        object : IrcClientListener {
            override fun onHistoryLoaded(client: IrcClient, buffer: IrcBuffer, added: Int) {
                if (buffer !== target) return
                runSearch()
                if (!pagingOlder) return
                // Keep paging until a page adds a match, the budget runs out, or there is nothing older.
                if (results.size == resultsBeforeOlder && !target.historyExhausted) loadNextOlderPage() else finishOlderSearch()
            }

            /** Paging opens once the bouncer's attach replay is in. */
            override fun onAttachReplayFinished(client: IrcClient) {
                chromeRevision++
            }

            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                if (buffer === target) liveRevision++
            }

            override fun onStateChanged(client: IrcClient, state: IrcState, error: Throwable?) {
                if (state != IrcState.CONNECTED) {
                    pagingOlder = false
                    olderPagesLeft = 0
                }
                chromeRevision++
            }
        }
    }
    DisposableEffect(client, listener) {
        client.addObserver(listener)
        onDispose { client.removeObserver(listener) }
    }
    // Paged-in history stays while it is searched.
    DisposableEffect(buffer) {
        buffer.searching = true
        onDispose { buffer.searching = false }
    }
    var searchedOnce by remember { mutableStateOf(false) }
    // Typing and live rows re-run the search once things settle; the first run is immediate.
    LaunchedEffect(query, liveRevision, masks) {
        if (searchedOnce) delay(150)
        searchedOnce = true
        runSearch()
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val blank = query.isBlank()
    var allowance by remember { mutableStateOf<String?>(null) }
    var canSearchArchive by remember { mutableStateOf(false) }
    var archive by remember { mutableStateOf(false) }
    LaunchedEffect(api, buffer) {
        val me = api.me().getOrNull()
        allowance = com.kevinpostal.fiberirc.ui.settings.historyAllowance(me?.historyPlan)
        canSearchArchive = buffer.kind == com.kevinpostal.fiberirc.data.irc.IrcBufferKind.CHANNEL &&
            client.settings.viaBouncer && client.settings.networkId.isNotBlank() &&
            me?.capabilities?.get("messageSearch") == kotlinx.serialization.json.JsonPrimitive(true)
        if (query.isEmpty()) archive = canSearchArchive && client.lockDecision(buffer.name) == com.kevinpostal.fiberirc.data.irc.IrcLockDecision.OFF
    }
    Column(Modifier.fillMaxSize().background(colors.background)) {
        NavBar(
            "Search",
            leading = { NavBackButton(onClose) },
            below = {
                SearchField(
                    query,
                    { query = it },
                    "Search ${buffer.name}",
                    Modifier.padding(horizontal = Grid.margin, vertical = Grid.unit).focusRequester(focus).testTag("bufferSearchField"),
                )
            },
        )
        allowance?.let { Text("Chat history allowance: $it", color = colors.textSecondary, modifier = Modifier.padding(Grid.margin)) }
        if (canSearchArchive) {
            OutlinedButton(onClick = { archive = !archive; query = "" }) {
                Text(if (archive) "Search on this device instead" else "Search channel history on the server")
            }
            if (archive) {
                ArchiveResultsPane(api, client.settings.networkId, buffer.name, query, { query = it }, blockList, onLive)
                return@Column
            }
        }
        if (results.isEmpty() && blank) {
            Box(Modifier.weight(1f).fillMaxWidth().imePadding(), contentAlignment = Alignment.Center) { EmptyText("Search the messages in ${buffer.name}.") }
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = LocalBottomBarInset.current)) {
            items(results) { match ->
                ResultRow(match, display.timestampFormat, device.showSeconds) { onSelect(match.line) }
                Separator(start = Grid.margin, color = colors.borderDark)
            }
            if (results.isEmpty()) item { EmptyText("No messages match “$query”.", Modifier.padding(vertical = Grid.section)) }
            if (!blank) {
                item {
                    chromeRevision // the footer follows the link and paging state
                    val loading = pagingOlder || buffer.historyLoading
                    var note: String? = null
                    var canPage = false
                    when {
                        buffer.historyDenied -> note = "Older messages unavailable. Check access and reconnect."
                        buffer.historyExhausted -> note = "Searched the whole conversation."
                        loading -> note = "Searching older messages…"
                        client.canRequestOlderHistory(buffer) -> canPage = true
                        client.settings.viaBouncer && client.state != IrcState.CONNECTED ->
                            note = "Connect to search older messages."
                        else -> note = "Only messages on this device are searched."
                    }
                    // With no results the empty state says so; the footer keeps the note and the older-history control.
                    val count = if (results.isEmpty()) null else if (results.size == 1) "1 result" else "${results.size} results"
                    val status = listOfNotNull(count, note).joinToString(" · ")
                    Column(
                        Modifier.fillMaxWidth().padding(Grid.margin),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
                    ) {
                        if (status.isNotEmpty()) {
                            Text(status, style = MaterialTheme.typography.labelMedium, color = colors.textTertiary, textAlign = TextAlign.Center)
                        }
                        if (canPage) {
                            OutlinedButton(onClick = {
                                pagingOlder = true
                                olderPagesLeft = OLDER_PAGE_BUDGET
                                resultsBeforeOlder = results.size
                                loadNextOlderPage()
                            }) { Text("Search older messages") }
                        }
                        if (loading) CircularProgressIndicator()
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalFiberIrcColors.current.textSecondary,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(horizontal = Grid.section),
    )
}

/** One search result: sender and time, then the message around the match with every match marked. */
@Composable
private fun ResultRow(match: BufferSearch.Match, format: TimestampFormat, showSeconds: Boolean, onClick: () -> Unit) {
    val colors = LocalFiberIrcColors.current
    val sender = match.line.sender ?: ""
    val time = whenText(match.line.time, format, showSeconds)
    val typography = MaterialTheme.typography
    val header = remember(match, time, colors) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = nickColor(sender, colors.dark))) { append(sender) }
            withStyle(SpanStyle(color = colors.textTertiary)) { append((if (sender.isEmpty()) "" else "  ") + time) }
        }
    }
    val body = remember(match, colors) {
        BufferSearch.snippet(match).annotated(
            SpanStyle(fontWeight = FontWeight.Bold, background = colors.accent.copy(alpha = 0.3f)),
        )
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.background)
            .clickable(onClick = onClick)
            .padding(horizontal = Grid.margin, vertical = Grid.gutter)
            .semantics { contentDescription = listOf(sender, match.text).filter { it.isNotEmpty() }.joinToString(": ") },
        verticalArrangement = Arrangement.spacedBy(Grid.unit),
    ) {
        Text(header, style = typography.labelMedium)
        Text(body, style = typography.bodyMedium, color = colors.chatText, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** The time for today's messages, else the date and time. */
private fun whenText(t: Instant, format: TimestampFormat, showSeconds: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = MessageTime.string(t, format, showSeconds, zone)
    val date = t.atZone(zone).toLocalDate()
    if (date == LocalDate.now(zone)) return time
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date) + " " + time
}
