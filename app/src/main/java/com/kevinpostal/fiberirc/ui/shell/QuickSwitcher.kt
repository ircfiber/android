package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** What the quick switcher shows for a query (ports `QuickSwitch`, `QuickSwitcherViewController.swift:4-21`). */
object QuickSwitch {
    /**
     * Rank prefix and substring hits before subsequences, then favor earlier subsequence completions.
     * A leading channel sigil is optional. Blank queries keep every item in its original order.
     */
    fun <T> matches(items: List<T>, query: String, name: (T) -> String): List<T> {
        val q = query.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }.lowercase()
        if (q.isEmpty()) return items
        val prefixed = ArrayList<T>()
        val contained = ArrayList<T>()
        val fuzzy = ArrayList<Pair<Int, T>>()
        for (item in items) {
            val n = name(item).lowercase()
            if (n.startsWith(q) || n.dropWhile { it == '#' || it == '&' }.startsWith(q)) {
                prefixed.add(item)
            } else if (n.contains(q)) {
                contained.add(item)
            } else {
                var cursor = 0
                for (letter in q) {
                    cursor = n.indexOf(letter, cursor) + 1
                    if (cursor == 0) break
                }
                if (cursor > 0) fuzzy.add(cursor to item)
            }
        }
        return prefixed + contained + fuzzy.sortedBy { it.first }.map { it.second }
    }
}

/** One switcher row: [buffer] on [client]; [name] is the buffer's name, the network's for its server buffer. */
class QuickSwitchEntry(val client: IrcClient, val buffer: IrcBuffer?, val name: String, val status: String = "")

/**
 * "Jump to channel" (iOS `QuickSwitcherViewController`, ⌘K there; here Ctrl+K or a long press on the chat's channels
 * button): a sheet with a search field over every buffer in the drawer's order, narrowed as you type. The IME's Search
 * (or Enter) opens the first match; Escape or ✕ closes.
 */
@Composable
fun QuickSwitcher(
    entries: List<QuickSwitchEntry>,
    onPick: (IrcClient, IrcBuffer) -> Unit,
    onPopup: ((IrcClient, IrcBuffer) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    var query by rememberSaveable { mutableStateOf("") }
    val rows = remember(entries, query) { QuickSwitch.matches(entries, query) { it.name } }
    val focus = remember { FocusRequester() }
    var selected by remember(query) { mutableStateOf(0) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(selected, rows.size) { if (selected in rows.indices) list.scrollToItem(selected) }
    fun pick(e: QuickSwitchEntry, popup: Boolean = false) {
        val target = e.buffer ?: e.client.queryBuffer(e.name)
        onDismiss()
        if (popup && target.kind == IrcBufferKind.QUERY && onPopup != null) onPopup(e.client, target) else onPick(e.client, target)
    }
    PageSheet(onDismiss) {
        Column(Modifier.fillMaxSize().background(c.panelAlt).testTag("quickSwitcher")) {
            NavBar(
                "Jump to channel",
                leading = { NavCloseButton(onDismiss, label = "Close") },
                below = {
                    SearchField(
                        query,
                        { query = it },
                        "Channel or nickname",
                        Modifier
                            .padding(horizontal = Grid.margin, vertical = Grid.unit)
                            .focusRequester(focus)
                            .onPreviewKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (e.key) {
                                    Key.Escape -> { onDismiss(); true }
                                    Key.DirectionDown -> { selected = (selected + 1).coerceAtMost(rows.lastIndex.coerceAtLeast(0)); true }
                                    Key.DirectionUp -> { selected = (selected - 1).coerceAtLeast(0); true }
                                    Key.Enter, Key.NumPadEnter -> { rows.getOrNull(selected)?.let { pick(it, e.isShiftPressed) }; true }
                                    else -> false
                                }
                            },
                        onSearch = { rows.getOrNull(selected)?.let { pick(it) } },
                    )
                },
            )
            LazyColumn(state = list, contentPadding = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues()) {
                itemsIndexed(rows, key = { i, _ -> i }) { i, e ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { pick(e) }
                            .heightIn(min = Grid.tapTarget)
                            .padding(horizontal = Grid.margin, vertical = Grid.gutter),
                        verticalArrangement = Arrangement.spacedBy(Grid.unit, Alignment.CenterVertically),
                    ) {
                        Text(
                            e.name,
                            color = c.chatText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected == i || (e.buffer?.unreadCount ?: 0) > 0) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(listOf(e.client.settings.networkName, e.status).filter { it.isNotEmpty() }.joinToString(" · "), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
                        if (onPopup != null && e.buffer?.kind != IrcBufferKind.CHANNEL) {
                            androidx.compose.material3.TextButton(onClick = { pick(e, true) }) { Text("Open in Messenger") }
                        }
                    }
                    Separator(start = Grid.margin, color = c.borderDark)
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
