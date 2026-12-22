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
     * Items whose name contains [query] (case-insensitive; blank matches all), names starting with it first
     * (ignoring a leading `#`/`&` on the name), each group in the given order.
     */
    fun <T> matches(items: List<T>, query: String, name: (T) -> String): List<T> {
        val q = query.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }.lowercase()
        if (q.isEmpty()) return items
        val prefixed = ArrayList<T>()
        val contained = ArrayList<T>()
        for (item in items) {
            val n = name(item).lowercase()
            if (n.startsWith(q) || n.dropWhile { it == '#' || it == '&' }.startsWith(q)) {
                prefixed.add(item)
            } else if (n.contains(q)) {
                contained.add(item)
            }
        }
        return prefixed + contained
    }
}

/** One switcher row: [buffer] on [client]; [name] is the buffer's name, the network's for its server buffer. */
class QuickSwitchEntry(val client: IrcClient, val buffer: IrcBuffer, val name: String)

/**
 * "Jump to channel" (iOS `QuickSwitcherViewController`, ⌘K there; here Ctrl+K or a long press on the chat's channels
 * button): a sheet with a search field over every buffer in the drawer's order, narrowed as you type. The IME's Search
 * (or Enter) opens the first match; Escape or ✕ closes.
 */
@Composable
fun QuickSwitcher(
    entries: List<QuickSwitchEntry>,
    onPick: (IrcClient, IrcBuffer) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    var query by rememberSaveable { mutableStateOf("") }
    val rows = remember(entries, query) { QuickSwitch.matches(entries, query) { it.name } }
    val focus = remember { FocusRequester() }
    fun pick(e: QuickSwitchEntry) {
        onDismiss()
        onPick(e.client, e.buffer)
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
                                    Key.Enter, Key.NumPadEnter -> { rows.firstOrNull()?.let(::pick); true }
                                    else -> false
                                }
                            },
                        onSearch = { rows.firstOrNull()?.let(::pick) },
                    )
                },
            )
            LazyColumn(contentPadding = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues()) {
                itemsIndexed(rows, key = { i, _ -> i }) { _, e ->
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
                            fontWeight = if (e.buffer.unreadCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (e.buffer.kind != IrcBufferKind.SERVER) {
                            Text(e.client.settings.networkName, color = c.textSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                    }
                    Separator(start = Grid.margin, color = c.borderDark)
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
