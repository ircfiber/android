package com.kevinpostal.fiberirc.ui.people

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.calls.CallState
import com.kevinpostal.fiberirc.data.calls.callLabel
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.people.DirectoryLast
import com.kevinpostal.fiberirc.data.people.DirectoryRow
import com.kevinpostal.fiberirc.data.people.PeopleFilter
import com.kevinpostal.fiberirc.data.people.PeopleSort
import com.kevinpostal.fiberirc.data.people.PeopleStore
import com.kevinpostal.fiberirc.data.people.PresenceKind
import com.kevinpostal.fiberirc.data.people.buildDirectory
import com.kevinpostal.fiberirc.data.people.contactKey
import com.kevinpostal.fiberirc.data.people.filterRows
import com.kevinpostal.fiberirc.data.people.groupRows
import com.kevinpostal.fiberirc.data.people.hiddenRows
import com.kevinpostal.fiberirc.data.people.onlineNow
import com.kevinpostal.fiberirc.data.people.sortRows
import com.kevinpostal.fiberirc.data.people.time
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.CountBadge
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.FilterChip
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.shell.HubToasts
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import java.time.Instant
import kotlinx.coroutines.launch

private const val SORT_PREFS = "people"
private const val SORT_KEY = "people_sort"

/** Shared directory assembly for the list and the person screen. */
@Composable
fun rememberDirectoryRows(
    people: PeopleStore,
    calls: CallCenter,
    clients: List<IrcClient>,
    revision: Long,
    queryBadges: Map<String, Int>,
): List<DirectoryRow> {
    val friends by people.friends.collectAsState()
    val contacts by people.contacts.collectAsState()
    val recentCalls by calls.recent.collectAsState()
    return remember(friends, contacts, recentCalls, clients, revision, queryBadges) {
        buildDirectory(people.directoryInput(calls = recentCalls, queryBadges = queryBadges))
    }
}

/** Drives dial-reachability refresh while the People UI is visible. */
@Composable
fun PeopleAvailabilityRefresh(
    people: PeopleStore,
    rows: List<DirectoryRow>,
) {
    // Re-probe when the set of people changes (not on every IRC revision), and every 60 s on the
    // latest rows (the loop reads them through rememberUpdatedState, not the first composition's).
    val members = rows.flatMap { row -> row.memberRefs() }
    val memberKeys = members.map { contactKey(it.networkId, it.nick) }.distinct().sorted()
    val latest by rememberUpdatedState(members)
    LaunchedEffect(memberKeys) {
        people.refreshAvailability(latest)
    }
    LaunchedEffect(people) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            people.refreshAvailability(latest)
        }
    }
}

/**
 * The People list (ports iOS `HubPeopleViewController`): a `NavBar` with the Sort menu and the
 * add-friend button over a search field, the Everyone/Friends/Unread/Needs-reply chips, the online
 * avatar strip, grouped person sections, a collapsed Bots and services section, swipe Add/Remove
 * friend and Ignore (confirm), and per-filter empty states.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(
    people: PeopleStore,
    calls: CallCenter,
    clients: List<IrcClient>,
    revision: Long,
    queryBadges: Map<String, Int>,
    toasts: HubToasts,
    blockList: BlockListStore,
    onOpenPerson: (rowKey: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows = rememberDirectoryRows(people, calls, clients, revision, queryBadges)
    PeopleAvailabilityRefresh(people, rows)
    val now = rememberNow()
    val recentCalls by calls.recent.collectAsState()
    val friends by people.friends.collectAsState()

    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(PeopleFilter.ALL) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var showAddFriend by remember { mutableStateOf(false) }
    var botsExpanded by rememberSaveable { mutableStateOf(false) }
    var ignoreTarget by remember { mutableStateOf<DirectoryRow?>(null) }
    var sort by remember {
        val raw = context.getSharedPreferences(SORT_PREFS, android.content.Context.MODE_PRIVATE)
            .getString(SORT_KEY, PeopleSort.RECENT.name)
        mutableStateOf(runCatching { PeopleSort.valueOf(raw ?: "") }.getOrDefault(PeopleSort.RECENT))
    }

    val persons = remember(rows, query) { filterRows(rows, PeopleFilter.ALL, query) }
    val counts = remember(rows, query) {
        mapOf(
            PeopleFilter.ALL to filterRows(rows, PeopleFilter.ALL, query).size,
            PeopleFilter.FRIENDS to filterRows(rows, PeopleFilter.FRIENDS, query).size,
            PeopleFilter.UNREAD to filterRows(rows, PeopleFilter.UNREAD, query).size,
            PeopleFilter.WAITING to filterRows(rows, PeopleFilter.WAITING, query).size,
        )
    }
    val visible = remember(persons, filter) { sortRows(filterRows(persons, filter, ""), sort) }
    val groups = remember(visible, sort, now) { groupRows(visible, sort, now) }
    val bots = remember(rows, query) { sortRows(hiddenRows(rows, query), sort) }
    val strip = remember(rows) {
        onlineNow(rows).filter { it.isFriend }.sortedWith(
            compareBy({ it.displayName.lowercase() }, { it.primary.nick.lowercase() }),
        )
    }
    val searching = query.isNotBlank()

    Column(modifier.fillMaxSize().background(c.background)) {
        NavBar(
            title = stringResource(R.string.people_title),
            trailing = {
                Box {
                    NavTextButton(
                        text = stringResource(R.string.people_sort),
                        onClick = { sortMenuOpen = true },
                    )
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        for (s in PeopleSort.values()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when (s) {
                                            PeopleSort.RECENT -> stringResource(R.string.people_sort_recent)
                                            PeopleSort.NAME -> stringResource(R.string.people_sort_name)
                                            PeopleSort.ONLINE -> stringResource(R.string.people_sort_online)
                                        },
                                    )
                                },
                                trailingIcon = {
                                    if (s == sort) Icon(Icons.Rounded.Check, contentDescription = null, tint = c.link)
                                },
                                onClick = {
                                    sort = s
                                    context.getSharedPreferences(SORT_PREFS, android.content.Context.MODE_PRIVATE)
                                        .edit().putString(SORT_KEY, s.name).apply()
                                    sortMenuOpen = false
                                },
                            )
                        }
                    }
                }
                NavButton(
                    icon = Icons.Outlined.PersonAdd,
                    contentDescription = stringResource(R.string.people_add_friend),
                    onClick = { showAddFriend = true },
                )
            },
            below = {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.people_search_hint),
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                )
            },
        )
        // One line of chips that scrolls sideways when the counts or the font scale outgrow the width.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (f in PeopleFilter.values()) {
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = {
                        Text(
                            when (f) {
                                PeopleFilter.ALL -> stringResource(R.string.people_filter_all)
                                PeopleFilter.FRIENDS -> stringResource(R.string.people_filter_friends)
                                PeopleFilter.UNREAD -> stringResource(R.string.people_filter_unread)
                                PeopleFilter.WAITING -> stringResource(R.string.people_filter_waiting)
                            } + " (${counts[f] ?: 0})",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    modifier = Modifier.testTag(
                        when (f) {
                            PeopleFilter.ALL -> "peopleFilter.all"
                            PeopleFilter.FRIENDS -> "peopleFilter.friends"
                            PeopleFilter.UNREAD -> "peopleFilter.unread"
                            PeopleFilter.WAITING -> "peopleFilter.waiting"
                        },
                    ),
                )
            }
        }
        if (visible.isEmpty() && bots.isEmpty()) {
            PeopleEmptyState(filter = filter, searching = searching, modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
            val headers = groups.map { groupTitle(it.id, it.rows.size, sort) }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().testTag("peopleList"),
                contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
            ) {
                // The friends online now (no heading on iOS): 40 pt round avatars with a dot and a nick.
                if ((filter == PeopleFilter.ALL || filter == PeopleFilter.FRIENDS) && !searching && strip.isNotEmpty()) {
                    item(key = "online-now") {
                        LazyRow(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                        ) {
                            items(strip, key = { "online:${it.key}" }) { row ->
                                Column(
                                    Modifier.width(64.dp).clickable { onOpenPerson(row.key) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box {
                                        LetterAvatar(row.primary.nick, 40.dp, shape = CircleShape)
                                        Box(
                                            Modifier.align(Alignment.BottomEnd).size(10.dp)
                                                .background(c.online, CircleShape)
                                                .border(1.5.dp, c.background, CircleShape),
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        row.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = c.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                for ((group, header) in groups.zip(headers)) {
                    if (header != null) {
                        stickyHeader(key = "group-${group.id}") {
                            SectionHeader(header.uppercase())
                        }
                    }
                    items(visible.filter { group.rows.contains(it) }, key = { it.key }) { row ->
                        PersonRow(
                            row = row,
                            clients = clients,
                            friends = friends,
                            recentCalls = recentCalls,
                            now = now,
                            people = people,
                            blockList = blockList,
                            toasts = toasts,
                            onOpenPerson = onOpenPerson,
                            onConfirmIgnore = { ignoreTarget = it },
                        )
                    }
                }
                if (bots.isNotEmpty()) {
                    item(key = "bots-header") {
                        SectionHeader(
                            if (botsExpanded) stringResource(R.string.people_hide_bots)
                            else stringResource(R.string.people_show_bots, bots.size),
                            Modifier.clickable { botsExpanded = !botsExpanded },
                        )
                    }
                    if (botsExpanded) {
                        items(bots, key = { "bot-${it.key}" }) { row ->
                            PersonRow(
                                row = row,
                                clients = clients,
                                friends = friends,
                                recentCalls = recentCalls,
                                now = now,
                                people = people,
                                blockList = blockList,
                                toasts = toasts,
                                onOpenPerson = onOpenPerson,
                                onConfirmIgnore = { ignoreTarget = it },
                            )
                        }
                    }
                }
            }
        }
    }

    ignoreTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { ignoreTarget = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        ignoreTarget = null
                        scope.launch {
                            runCatching { blockList.block(target.primary.nick) }.onFailure { return@launch }
                            toasts.showUndo(
                                scope,
                                context.getString(R.string.people_ignored, target.primary.nick),
                                context.getString(R.string.people_undo),
                            ) { runCatching { blockList.unblock(target.primary.nick) } }
                        }
                    },
                    destructive = true,
                ) { Text(stringResource(R.string.people_ignore)) }
            },
            dismissButton = {
                TextButton(onClick = { ignoreTarget = null }) {
                    Text(stringResource(R.string.people_cancel))
                }
            },
            title = { Text(stringResource(R.string.people_ignore_nick, target.primary.nick)) },
        )
    }

    if (showAddFriend) {
        AddFriendSheet(
            people = people,
            clients = clients,
            toasts = toasts,
            toastScope = scope,
            onDismiss = { showAddFriend = false },
        )
    }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Box(modifier.fillMaxWidth().height(48.dp).background(c.background).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
    }
}

/** Uppercase group header with a count, as iOS shows it; null for the name sort's single group. */
@Composable
private fun groupTitle(id: String, count: Int, sort: PeopleSort): String? = when (sort) {
    PeopleSort.NAME -> null
    PeopleSort.ONLINE -> when (id) {
        "online" -> stringResource(R.string.people_group_online, count)
        "away" -> stringResource(R.string.people_group_away, count)
        "offline" -> stringResource(R.string.people_group_offline, count)
        else -> stringResource(R.string.people_group_other, count)
    }
    PeopleSort.RECENT -> when (id) {
        "today" -> stringResource(R.string.people_group_today, count)
        "yesterday" -> stringResource(R.string.people_group_yesterday, count)
        "earlier" -> stringResource(R.string.people_group_earlier, count)
        else -> stringResource(R.string.people_group_none, count)
    }
}

@Composable
private fun PeopleEmptyState(filter: PeopleFilter, searching: Boolean, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    val (title, hint) = when {
        searching -> R.string.people_empty_no_match_title to R.string.people_empty_no_match_hint
        else -> when (filter) {
            PeopleFilter.ALL -> R.string.people_empty_all_title to R.string.people_empty_all_hint
            PeopleFilter.FRIENDS -> R.string.people_empty_friends_title to R.string.people_empty_friends_hint
            PeopleFilter.UNREAD -> R.string.people_empty_unread_title to R.string.people_empty_unread_hint
            PeopleFilter.WAITING -> R.string.people_empty_waiting_title to R.string.people_empty_waiting_hint
        }
    }
    Column(modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = c.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = c.textSecondary, textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonRow(
    row: DirectoryRow,
    clients: List<IrcClient>,
    friends: List<com.kevinpostal.fiberirc.data.people.Friend>,
    recentCalls: List<com.kevinpostal.fiberirc.data.calls.CallView>,
    now: Long,
    people: PeopleStore,
    blockList: BlockListStore,
    toasts: HubToasts,
    onOpenPerson: (rowKey: String) -> Unit,
    onConfirmIgnore: (DirectoryRow) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val friend = remember(friends, row) {
        friendForMember(friends, row.primary.net.networkId, row.primary.nick)
    }
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    scope.launch {
                        if (friend != null) {
                            val removed = friend
                            runCatching { people.remove(removed) }.onSuccess {
                                toasts.showUndo(
                                    scope,
                                    context.getString(R.string.people_removed_friend, removed.nick),
                                    context.getString(R.string.people_undo),
                                ) { runCatching { people.add(removed.networkId, removed.nick) } }
                            }
                        } else {
                            people.add(row.primary.net.networkId, row.primary.nick)
                                .onSuccess { (added, _) ->
                                    toasts.show(context.getString(R.string.people_added_friend, added.nick))
                                }
                        }
                    }
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onConfirmIgnore(row)
                    false
                }
                else -> false
            }
        },
    )
    Column {
        SwipeToDismissBox(
            state = state,
            enableDismissFromStartToEnd = true,
            enableDismissFromEndToStart = true,
            backgroundContent = {
                // Material reports Settled (not null) at rest: paint only while a swipe is under way.
                val direction = state.dismissDirection
                if (direction != SwipeToDismissBoxValue.Settled) {
                    val (label, color) = when (direction) {
                        SwipeToDismissBoxValue.StartToEnd ->
                            if (friend != null) context.getString(R.string.people_remove) to c.error
                            else context.getString(R.string.people_add) to c.online
                        else -> context.getString(R.string.people_ignore) to c.error
                    }
                    Box(
                        Modifier.fillMaxSize().background(color).padding(horizontal = Grid.margin),
                        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                            Alignment.CenterStart
                        } else {
                            Alignment.CenterEnd
                        },
                    ) {
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            },
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(c.groupedCell)
                    .clickable { onOpenPerson(row.key) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("person.${row.primary.net.networkId}.${row.primary.nick}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PersonAvatar(row = row, size = 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            row.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (!row.primary.nick.equals(row.displayName, ignoreCase = true)) {
                            Text(
                                " ${row.primary.nick}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.textSecondary,
                                maxLines = 1,
                            )
                        }
                        if (row.isFriend) Text(" ★", color = Brand.amber)
                        if (row.status?.signedOut == true) Text(" ⚠", color = c.error)
                    }
                    PersonSecondLine(row = row, clients = clients, recentCalls = recentCalls, now = now)
                }
                val availability by people.availability.collectAsState()
                val available = row.members.firstOrNull { reachFor(availability, it.net.networkId, it.nick) == com.kevinpostal.fiberirc.data.calls.CallReach.AVAILABLE }
                if (available != null) clients.firstOrNull { it.settings.networkId == available.net.networkId }?.let { client ->
                    com.kevinpostal.fiberirc.ui.voice.ContactButton(client, available.nick, blockList.isBlocked(available.nick), known = true)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    row.last?.let {
                        Text(
                            activityTime(it.time, now),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.textSecondary,
                        )
                    }
                    if (row.badge > 0) {
                        Spacer(Modifier.height(4.dp))
                        CountBadge(badgeText(row.badge), color = c.error)
                    }
                }
            }
        }
    }
}

/** Round avatar with the presence dot when status is known (iOS paints circles, not chat squares). */
@Composable
fun PersonAvatar(row: DirectoryRow, size: Dp) {
    val c = LocalFiberIrcColors.current
    Box {
        LetterAvatar(row.primary.nick, size, shape = CircleShape)
        val dot = Modifier.align(Alignment.BottomEnd).offset(1.dp, 1.dp).size(10.dp)
        when (row.status?.kind) {
            PresenceKind.ONLINE -> Box(dot.background(c.online, CircleShape).border(1.5.dp, c.background, CircleShape))
            PresenceKind.AWAY -> Box(dot.background(Brand.amber, CircleShape).border(1.5.dp, c.background, CircleShape))
            PresenceKind.OFFLINE -> Box(dot.border(1.5.dp, c.textSecondary, CircleShape))
            null -> Unit
        }
    }
}

@Composable
private fun PersonSecondLine(
    row: DirectoryRow,
    clients: List<IrcClient>,
    recentCalls: List<com.kevinpostal.fiberirc.data.calls.CallView>,
    now: Long,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    // "● On call" wins while any member is on an active call.
    val onCallMember = remember(recentCalls, row) {
        row.members.firstOrNull { member ->
            recentCalls.any {
                it.state == CallState.ACTIVE && it.networkId == member.net.networkId &&
                    it.nick.equals(member.nick, ignoreCase = true)
            }
        }
    }
    if (onCallMember != null) {
        Text(
            "● ${context.getString(R.string.people_on_call)}",
            style = MaterialTheme.typography.bodyMedium,
            color = c.online,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    // "{name} is typing…" while the query buffer carries an unexpired +typing state.
    val typingNick = remember(clients, row) {
        row.members.firstNotNullOfOrNull { member ->
            val buffer = clients.firstOrNull { it.settings.networkId == member.net.networkId }
                ?.buffer(member.nick) ?: return@firstNotNullOfOrNull null
            typingName(buffer, Instant.now())?.let { member to it }
        }
    }
    if (typingNick != null) {
        Text(
            context.getString(R.string.people_typing, typingNick.second),
            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
            color = c.link,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    when (val last = row.last) {
        is DirectoryLast.Message -> {
            val prefix = if (last.fromMe) context.getString(R.string.people_you_prefix) else ""
            Text(
                prefix + last.text,
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        is DirectoryLast.Call -> {
            val label = callLabel(last.call, row.displayName, now)
            Text(
                "📞 ${label.text}",
                style = MaterialTheme.typography.bodyMedium,
                color = if (label.missed) c.error else c.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        null -> Text(
            stringResource(R.string.people_no_messages),
            style = MaterialTheme.typography.bodyMedium,
            color = c.textSecondary,
            maxLines = 2,
        )
    }
}
