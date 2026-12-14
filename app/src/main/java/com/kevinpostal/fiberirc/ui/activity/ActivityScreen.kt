package com.kevinpostal.fiberirc.ui.activity

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.activity.ActivityFilter
import com.kevinpostal.fiberirc.data.activity.FeedBuffer
import com.kevinpostal.fiberirc.data.activity.FeedItem
import com.kevinpostal.fiberirc.data.activity.MentionRow
import com.kevinpostal.fiberirc.data.activity.UnreadHighlight
import com.kevinpostal.fiberirc.data.activity.activityFacets
import com.kevinpostal.fiberirc.data.activity.activityTime
import com.kevinpostal.fiberirc.data.activity.collapseRuns
import com.kevinpostal.fiberirc.data.activity.dayLabel
import com.kevinpostal.fiberirc.data.activity.excerptHits
import com.kevinpostal.fiberirc.data.activity.filterMentions
import com.kevinpostal.fiberirc.data.activity.mentionRows
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.people.PeopleStore
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.people.rememberNow
import com.kevinpostal.fiberirc.ui.shell.BufferKey
import com.kevinpostal.fiberirc.ui.shell.HubRouter
import com.kevinpostal.fiberirc.ui.shell.HubTab
import com.kevinpostal.fiberirc.ui.shell.ShellController
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** The feed's assembled inputs: every mention plus the names and words that tint and filter it. */
internal data class ActivityFeedData(
    val rows: List<MentionRow>,
    val words: List<String>,
    val meNicks: Map<String, String>,
    val networkNames: Map<String, String>,
    val clients: List<IrcClient>,
    val multiNet: Boolean,
)

/**
 * Every mention, newest first: the channels' still-unseen highlights resolved from their loaded lines,
 * plus the remembered history (ports `mentionRows`). History rows carry their `msgid` so a tap can
 * reveal the exact line.
 */
@Composable
internal fun rememberActivityFeed(
    controller: ShellController,
    stores: AccountStores,
    people: PeopleStore,
): ActivityFeedData {
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    stores.bufferPrefs.values.collectAsState().value
    stores.archiveList.keys.collectAsState().value
    stores.blockList.masks.collectAsState().value
    val accountWords by stores.accountSettings.highlightWords.collectAsState()
    val policyView by stores.notificationPolicy.view.collectAsState()
    val history = people.mentions
    val records = remember(history, controller.manager.revision.value) { history?.all.orEmpty() }
    val words = remember(policyView, accountWords) {
        policyView?.policy?.highlight?.words?.map { it.w } ?: accountWords
    }
    val meNicks = remember(clients) { clients.associate { it.settings.networkId to it.nick } }
    val networkNames = remember(clients) { clients.associate { it.settings.networkId to it.settings.networkName } }
    val rows = remember(clients, records, words, stores) {
        val buffers = HashMap<String, FeedBuffer>()
        val unread = ArrayList<UnreadHighlight>()
        for (client in clients) {
            for (buffer in client.buffers) {
                if (buffer.kind != IrcBufferKind.CHANNEL) continue
                val networkId = client.settings.networkId
                val marker = buffer.readMarker?.toEpochMilli()
                buffers["$networkId:${buffer.name.lowercase()}"] = FeedBuffer(
                    networkId = networkId,
                    name = buffer.name,
                    readMarker = marker,
                    archived = stores.archiveList.isArchived(networkId, buffer.name),
                    hidden = false,
                )
                // Lines are time-ordered: the unread tail stops at the read marker.
                for (line in buffer.lines.asReversed()) {
                    val t = line.time.toEpochMilli()
                    if (marker != null && t <= marker) break
                    if (line.kind != IrcLineKind.MESSAGE &&
                        line.kind != IrcLineKind.ACTION &&
                        line.kind != IrcLineKind.NOTICE
                    ) continue
                    val sender = line.sender ?: continue
                    if (sender.equals(client.nick, ignoreCase = true)) continue
                    if (stores.blockList.isBlocked(sender)) continue
                    if (!client.isHighlight(line, client.nick)) continue
                    unread.add(UnreadHighlight(networkId, buffer.name, t, sender, line.text))
                }
            }
        }
        mentionRows(
            history = records,
            unread = unread,
            buffers = buffers,
            isIgnored = { stores.blockList.isBlocked(it) },
            me = { meNicks[it] ?: "" },
        )
    }
    return ActivityFeedData(rows, words, meNicks, networkNames, clients, networkNames.values.toSet().size > 1)
}

private fun filterLabel(filter: ActivityFilter, channelName: (String) -> String?, context: Context): String =
    when (filter) {
        ActivityFilter.All -> ""
        ActivityFilter.Me -> context.getString(R.string.activity_me)
        ActivityFilter.Words -> context.getString(R.string.activity_words)
        is ActivityFilter.Channel -> channelName(filter.key) ?: filter.key
        is ActivityFilter.Who -> context.getString(R.string.activity_from_nick, filter.nick)
        is ActivityFilter.Word -> "“${filter.word}”"
    }

/** The feed as the list shows it: collapsed runs plus the expanded rest rows, grouped into day sections. */
private data class DisplayDay(val label: String, val rows: List<DisplayEntry>)

private sealed interface DisplayEntry {
    data class Row(val row: MentionRow) : DisplayEntry
    data class More(val leadKey: String, val count: Int, val buffer: String) : DisplayEntry
}

private fun displayDays(
    filtered: List<MentionRow>,
    expanded: Set<String>,
    now: Long,
): List<DisplayDay> {
    val days = ArrayList<DisplayDay>()
    var rows = ArrayList<DisplayEntry>()
    var lastDay: String? = null
    fun dayHeader(t: Long) {
        val day = dayLabel(t, now)
        if (day != lastDay) {
            lastDay = day
            rows = ArrayList()
            days.add(DisplayDay(day, rows))
        }
    }
    val collapsed = collapseRuns(filtered)
    var i = 0
    while (i < collapsed.size) {
        val item = collapsed[i]
        if (item is FeedItem.Row) {
            dayHeader(item.row.t)
            rows.add(DisplayEntry.Row(item.row))
            val more = collapsed.getOrNull(i + 1)
            if (more is FeedItem.More && more.buffer == item.row.buffer) {
                if (expanded.contains(item.row.key)) {
                    val rest = filtered.filter {
                        it.key != item.row.key &&
                            it.networkId == item.row.networkId &&
                            it.buffer.equals(item.row.buffer, ignoreCase = true) &&
                            dayLabel(it.t, now) == dayLabel(item.row.t, now)
                    }.take(more.count)
                    for (row in rest) rows.add(DisplayEntry.Row(row))
                } else {
                    rows.add(DisplayEntry.More(item.row.key, more.count, more.buffer))
                }
                i += 2
                continue
            }
        }
        i++
    }
    return days
}

/**
 * The Activity feed (ports `ActivityHome`): every mention of you and your highlight words in channels,
 * newest first, with sticky day headers, collapsed same-channel runs, and a filter sheet. A tap switches
 * to Home, opens the channel, and reveals the exact line.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(
    controller: ShellController,
    stores: AccountStores,
    people: PeopleStore,
    router: HubRouter,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val feed = rememberActivityFeed(controller, stores, people)
    var filter by remember { mutableStateOf<ActivityFilter>(ActivityFilter.All) }
    var sheetOpen by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    val now = rememberNow()
    val filtered = remember(feed.rows, filter, feed.words) {
        filterMentions(feed.rows, filter, feed.words) { feed.meNicks[it] ?: "" }
    }
    val facets = remember(feed.rows, feed.words, now) {
        activityFacets(feed.rows, feed.words, now)
    }
    val unreadCount = remember(feed.rows) { feed.rows.count { it.unread } }
    val channelNames = remember(facets) { facets.first.associate { it.key to it.buffer } }

    fun openMention(row: MentionRow) {
        val client = feed.clients.firstOrNull { it.settings.networkId == row.networkId } ?: return
        val buffer = client.buffer(row.buffer) ?: return
        router.select(HubTab.HOME)
        router.openThread(BufferKey.of(client, buffer))
        controller.show(buffer, client)
        val line = if (row.msgid != null) {
            buffer.lines.firstOrNull { it.msgid == row.msgid }
        } else null
            ?: buffer.lines.lastOrNull { it.time.toEpochMilli() == row.t }
        if (line != null) controller.reveal(line)
    }

    Column(modifier.fillMaxSize().background(c.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.activity_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = c.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Box {
                IconButton(onClick = { sheetOpen = true }) {
                    Icon(Icons.Filled.FilterList, contentDescription = stringResource(R.string.activity_filter))
                }
                if (filter != ActivityFilter.All) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp)
                            .size(8.dp).background(Brand.amber, CircleShape),
                    )
                }
            }
        }
        if (filter != ActivityFilter.All) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.activity_showing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.textSecondary,
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = true,
                    onClick = { filter = ActivityFilter.All },
                    label = { Text(filterLabel(filter, channelNames::get, context)) },
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { filter = ActivityFilter.All }) {
                    Text(stringResource(R.string.activity_clear))
                }
            }
        }
        if (filtered.isEmpty()) {
            ActivityEmptyState(
                filtered = filter != ActivityFilter.All,
                onOpenHighlightWords = { controller.navigation.openHighlightWords() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            val days = remember(filtered, expanded, now) { displayDays(filtered, expanded, now) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("activityList")) {
                for (day in days) {
                    stickyHeader(key = "day-${day.label}") {
                        Text(
                            day.label.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = c.textSecondary,
                            modifier = Modifier.fillMaxWidth()
                                .background(c.background)
                                .padding(horizontal = Grid.margin, vertical = 4.dp),
                        )
                    }
                    items(day.rows, key = { entry ->
                        when (entry) {
                            is DisplayEntry.Row -> entry.row.key
                            is DisplayEntry.More -> "more-${entry.leadKey}"
                        }
                    }) { entry ->
                        when (entry) {
                            is DisplayEntry.Row -> ActivityMentionRow(
                                row = entry.row,
                                meNick = feed.meNicks[entry.row.networkId] ?: "",
                                words = feed.words,
                                networkName = feed.networkNames[entry.row.networkId],
                                multiNet = feed.multiNet,
                                now = now,
                                onOpen = ::openMention,
                            )
                            is DisplayEntry.More -> Text(
                                context.getString(R.string.activity_more_in_channel, entry.count, entry.buffer),
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.link,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { expanded = expanded + entry.leadKey }
                                    .padding(start = Grid.margin + 52.dp, end = Grid.margin, top = 2.dp, bottom = 6.dp),
                            )
                        }
                    }
                }
                item(key = "footer") {
                    Text(
                        stringResource(R.string.activity_history_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.textSecondary,
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = Grid.margin, vertical = 16.dp),
                    )
                }
            }
        }
    }
    if (sheetOpen) {
        ActivityFilterSheet(
            active = filter,
            rows = feed.rows,
            facets = facets,
            unreadCount = unreadCount,
            words = feed.words,
            meNicks = feed.meNicks,
            networkNames = feed.networkNames,
            stores = stores,
            onPick = { picked ->
                filter = picked
                sheetOpen = false
            },
            onDismiss = { sheetOpen = false },
        )
    }
}

@Composable
private fun ActivityEmptyState(
    filtered: Boolean,
    onOpenHighlightWords: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    Column(
        modifier.padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Icon(Icons.Filled.Check, contentDescription = null, tint = c.online, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (filtered) R.string.activity_empty_filtered else R.string.activity_empty),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = c.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.activity_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = c.textSecondary,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onOpenHighlightWords) {
            Text(stringResource(R.string.activity_edit_highlight_words))
        }
        Spacer(Modifier.weight(1f))
    }
}

/** One mention row: avatar, nick in channel, excerpt with amber hits, and time (ports `ActivityHome`). */
@Composable
private fun ActivityMentionRow(
    row: MentionRow,
    meNick: String,
    words: List<String>,
    networkName: String?,
    multiNet: Boolean,
    now: Long,
    onOpen: (MentionRow) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val stripped = remember(row.text) { row.text?.let { IrcFormatting.strip(it) } }
    val hits = remember(stripped, meNick, words) {
        if (stripped == null) emptyList()
        else excerptHits(stripped, listOf(meNick) + words)
    }
    val excerpt = remember(stripped, hits) {
        if (stripped == null) null
        else AnnotatedString.Builder(stripped).apply {
            for (h in hits) {
                addStyle(
                    SpanStyle(color = Brand.amber, background = Brand.amber.copy(alpha = 0.22f)),
                    h.start.coerceIn(0, stripped.length),
                    h.end.coerceIn(0, stripped.length),
                )
            }
        }.toAnnotatedString()
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min)
            .clickable { onOpen(row) }
            .testTag("activity.${row.networkId}.${row.buffer}.${row.t}")
            .padding(vertical = 8.dp),
    ) {
        if (row.unread) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(Brand.amber))
        } else {
            Spacer(Modifier.width(3.dp))
        }
        Spacer(Modifier.width(8.dp))
        LetterAvatar(nick = row.nick ?: "?", size = 28.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.nick ?: row.buffer,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    " " + context.getString(R.string.activity_in_channel, row.buffer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (multiNet && networkName != null) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        networkName,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.textSecondary,
                        maxLines = 1,
                        modifier = Modifier.border(1.dp, c.border, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
                if (row.unread) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(7.dp).background(Brand.amber, CircleShape))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    activityTime(row.t, now),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.textSecondary,
                )
            }
            Spacer(Modifier.height(2.dp))
            if (excerpt == null) {
                Text(
                    stringResource(R.string.activity_missing_text),
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = c.textSecondary,
                )
            } else {
                Text(
                    excerpt,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = if (row.unread) c.textPrimary else c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(Grid.margin))
    }
}
