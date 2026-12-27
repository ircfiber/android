package com.kevinpostal.fiberirc.ui.management

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.kevinpostal.fiberirc.data.irc.ChannelListEntry
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.ui.chat.SearchFold
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import com.kevinpostal.fiberirc.ui.shell.BufferLink
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import java.text.Collator

/** What the channel list shows for a search (ports `ChannelListing`). */
object ChannelListing {
    /**
     * Entries whose name or topic contains [query] (case- and diacritic-insensitive; blank matches all),
     * most users first, then by name.
     */
    fun rows(entries: List<ChannelListEntry>, query: String): List<ChannelListEntry> {
        val q = query.trim(' ', '\t')
        val hits = if (q.isEmpty()) entries else {
            val needle = SearchFold.fold(q)
            entries.filter { SearchFold.fold(it.name).contains(needle) || SearchFold.fold(it.topic).contains(needle) }
        }
        // `localizedCaseInsensitiveCompare`: the locale's collation, case ignored.
        val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
        return hits.sortedWith { a, b ->
            if (a.users != b.users) b.users.compareTo(a.users) else collator.compare(a.name, b.name)
        }
    }
}

/**
 * The network's channels (`LIST`, from "Browse Channels…" and `/list`; ports `ChannelListViewController`): a search
 * in the bar over names and topics, rows `"#chan · N users"` over the topic in two lines, most users first. Tapping
 * a channel closes the screen and joins and selects it ([AppRouter.open] with [BufferLink.Join]).
 */
@Composable
fun ChannelListScreen(client: IrcClient, onClose: () -> Unit) {
    var entries by remember { mutableStateOf(emptyList<ChannelListEntry>()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    DisposableEffect(client) {
        var active = true
        client.listChannels(
            onPage = { page ->
                if (active) entries = entries + page.map { ChannelListEntry(it.name, it.users, IrcFormatting.strip(it.topic)) }
            },
            completion = { if (active) loading = false },
        )
        onDispose { active = false }
    }
    var order by remember { mutableStateOf("Members") }
    var selected by remember { mutableStateOf<ChannelListEntry?>(null) }
    val rows = remember(entries, query, order) {
        val matched = ChannelListing.rows(entries, query)
        when (order) {
            "Name" -> matched.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            "Topic" -> matched.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.topic })
            else -> matched
        }
    }
    selected?.let { entry ->
        var key by remember(entry) { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(onDismissRequest = { selected = null }, title = { Text("Join ${entry.name}") },
            text = { androidx.compose.material3.OutlinedTextField(key, { key = it }, label = { Text("Key (optional)") },
                singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = {
                selected = null
                if (key.isEmpty()) AppRouter.open(BufferLink.Join(client.settings.networkId, entry.name)) else {
                    client.joinChannel(entry.name, key)
                    AppRouter.open(BufferLink.Buffer(com.kevinpostal.fiberirc.data.irc.IrcSessionManager.networkKey(client), entry.name))
                }
                onClose()
            }, enabled = key.none { it.isWhitespace() || it.isISOControl() }) { Text("Join") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { selected = null }) { Text("Cancel") } })
    }
    val colors = LocalFiberIrcColors.current

    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(colors.panelAlt)) {
        NavBar(
            "Channels on ${client.settings.networkName}",
            leading = { NavCloseButton(onClose) },
            below = {
                SearchField(
                    query,
                    { query = it },
                    "Search names and topics",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter),
                    onSearch = {},
                )
            },
        )
        androidx.compose.foundation.layout.Row {
            for (label in listOf("Members", "Name", "Topic")) androidx.compose.material3.TextButton(onClick = { order = label }) {
                Text(if (label == order) "By $label" else label)
            }
        }
        LazyColumn(Modifier.fillMaxSize().testTag("channelList")) {
            items(rows, key = { it.name }) { entry ->
                Column(
                    Modifier.fillMaxWidth()
                        .clickable { selected = entry }
                        .padding(horizontal = Grid.margin, vertical = Grid.gutter),
                ) {
                    Text(
                        "${entry.name} · ${entry.users} users",
                        color = colors.chatText,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.topic.isNotEmpty()) {
                        Text(
                            entry.topic,
                            color = colors.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Separator(start = Grid.margin)
            }
            item(key = "status") {
                if (loading || rows.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(Grid.section), contentAlignment = Alignment.Center) {
                        Text(
                            if (loading) "Loading channels…" else "No channels",
                            color = colors.textSecondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
