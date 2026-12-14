package com.kevinpostal.fiberirc.ui.people

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.calls.callErrorText
import com.kevinpostal.fiberirc.data.calls.callLabel
import com.kevinpostal.fiberirc.data.calls.CallError
import com.kevinpostal.fiberirc.data.calls.CallReach
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.people.ContactRef
import com.kevinpostal.fiberirc.data.people.DirectoryRow
import com.kevinpostal.fiberirc.data.people.PeopleStore
import com.kevinpostal.fiberirc.data.people.linkCandidate
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.actions.ModerationController
import com.kevinpostal.fiberirc.ui.shell.BufferScreen
import com.kevinpostal.fiberirc.ui.shell.ChatSlots
import com.kevinpostal.fiberirc.ui.shell.HubToasts
import com.kevinpostal.fiberirc.ui.shell.ShellController
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

private val UrlRegex = Regex("""https?://\S+""")

/**
 * One person's screen (Phase 5): header with status subline, network chips for linked members, a
 * call button driven by dial reachability, ⋯ menu, Chat | About segments, the signed-out and
 * on-call banners. Chat embeds [BufferScreen] for the member's query buffer; About lists status,
 * name, networks, calls, the same-person candidate, shared channels, shared links and the note.
 */
@Composable
fun PersonScreen(
    rowKey: String,
    people: PeopleStore,
    calls: CallCenter,
    clients: List<IrcClient>,
    revision: Long,
    controller: ShellController,
    stores: AccountStores,
    deviceSettings: DeviceSettingsStore,
    moderation: ModerationController,
    slots: ChatSlots,
    toasts: HubToasts,
    blockList: BlockListStore,
    onOpenChannel: (IrcClient, com.kevinpostal.fiberirc.data.irc.IrcBuffer) -> Unit,
    onQuickSwitch: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows = rememberDirectoryRows(
        people, calls, clients, revision,
        queryBadges = emptyMap(),
    )
    PeopleAvailabilityRefresh(people, rows)
    val row = remember(rows, rowKey) { rows.firstOrNull { it.key == rowKey } }
    if (row == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.people_cancel)) }
        }
        return
    }
    val friends by people.friends.collectAsState()
    val contacts by people.contacts.collectAsState()
    val availability by people.availability.collectAsState()
    val recentCalls by calls.recent.collectAsState()
    val outgoing by calls.outgoing.collectAsState()
    val activeCall by calls.active.collectAsState()
    val now = rememberNow()
    val nowSec = rememberNow(1_000L)

    var memberIndex by rememberSaveable(rowKey) { mutableIntStateOf(0) }
    val member = row.members.getOrNull(memberIndex) ?: row.primary
    var tab by rememberSaveable(rowKey) { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var netMenuOpen by remember { mutableStateOf(false) }
    var confirmIgnore by remember { mutableStateOf(false) }
    var dismissTick by remember { mutableStateOf(0) }

    val statusText = remember(row, now) { personStatusText(row, now) }
    val reach = remember(availability, member) {
        reachFor(availability, member.net.networkId, member.nick)
    }
    val outgoingForMember = outgoing?.let { callInvolvesMembers(it, listOf(member)) } ?: false
    val activeForMemberCall = activeCall?.takeIf { callInvolvesMembers(it, row.members) }
    val action = remember(reach, outgoingForMember, activeForMemberCall, activeCall) {
        personCallAction(reach, outgoingForMember, activeForMemberCall != null, activeCall != null)
    }
    val friend = remember(friends, member) {
        friendForMember(friends, member.net.networkId, member.nick)
    }
    val client = remember(clients, member, revision) {
        clients.firstOrNull { it.settings.networkId == member.net.networkId }
    }

    // Opening the screen marks unseen missed incoming calls with any member seen.
    LaunchedEffect(rowKey) {
        calls.markSeen(row.memberRefs())
    }
    // Chat embeds the query buffer's thread without pushing a route: the person screen owns the
    // back stack, so the show must not record history or fire onShown.
    LaunchedEffect(rowKey, member) {
        client?.let { controller.show(it.queryBuffer(member.nick), it, userInitiated = false, recordHistory = false) }
    }

    Column(modifier.fillMaxSize().background(c.background).testTag("personScreen")) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = null)
            }
            PersonAvatar(row = row, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    personSubline(row, statusText),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.members.size > 1) {
                    Box {
                        TextButton(onClick = { netMenuOpen = true }) {
                            Text("${member.nick} · ${member.net.name}")
                        }
                        DropdownMenu(expanded = netMenuOpen, onDismissRequest = { netMenuOpen = false }) {
                            row.members.forEachIndexed { index, m ->
                                DropdownMenuItem(
                                    text = { Text("${m.nick} · ${m.net.name}") },
                                    onClick = {
                                        memberIndex = index
                                        netMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
            PersonCallButton(
                action = action,
                outgoingId = outgoing?.id,
                activeCall = activeForMemberCall,
                now = nowSec,
                onCall = {
                    scope.launch { calls.start(member.net.networkId, member.nick) }
                },
                onCancel = { id -> scope.launch { calls.cancel(id) } },
                onActiveTap = {
                    scope.launch { toasts.show(context.getString(R.string.people_on_call)) }
                },
                onDisabledTap = {
                    scope.launch {
                        toasts.show(
                            when (action) {
                                PersonCallAction.DISABLED_NEEDS_FRIEND ->
                                    context.getString(R.string.people_call_needs_friend, row.displayName)
                                PersonCallAction.DISABLED_BUSY ->
                                    callErrorText(CallError.IN_PROGRESS, row.displayName)
                                else -> context.getString(R.string.people_call_offline, row.displayName)
                            },
                        )
                    }
                },
            )
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.people_more_actions))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (friend != null) stringResource(R.string.people_remove_friend)
                                else stringResource(R.string.people_add_friend),
                            )
                        },
                        onClick = {
                            menuOpen = false
                            scope.launch {
                                if (friend != null) {
                                    val removed = friend
                                    runCatching { people.remove(removed) }.onSuccess {
                                        val result = toasts.show(
                                            context.getString(R.string.people_removed_friend, removed.nick),
                                            context.getString(R.string.people_undo),
                                            duration = androidx.compose.material3.SnackbarDuration.Long,
                                        )
                                        if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                            runCatching { people.add(removed.networkId, removed.nick) }
                                        }
                                    }
                                } else {
                                    people.add(member.net.networkId, member.nick)
                                        .onSuccess { (added, _) ->
                                            toasts.show(context.getString(R.string.people_added_friend, added.nick))
                                        }
                                }
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.people_view_profile)) },
                        onClick = {
                            menuOpen = false
                            tab = 1
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.people_ignore_nick, member.nick)) },
                        onClick = {
                            menuOpen = false
                            confirmIgnore = true
                        },
                    )
                }
            }
        }

        if (row.status?.signedOut == true) {
            Text(
                context.getString(R.string.people_signed_out_banner, row.primary.nick),
                style = MaterialTheme.typography.bodySmall,
                color = c.accent,
                modifier = Modifier.fillMaxWidth().background(c.inputArea)
                    .padding(horizontal = Grid.margin, vertical = 8.dp),
            )
        }
        val bannerCall = activeCall?.takeIf { callInvolvesMembers(it, row.members) }
        if (bannerCall != null) {
            val elapsed = callElapsed(bannerCall, nowSec)
            Text(
                context.getString(R.string.people_on_call_with, row.displayName, elapsed),
                style = MaterialTheme.typography.bodySmall,
                color = c.online,
                modifier = Modifier.fillMaxWidth().background(c.inputArea)
                    .padding(horizontal = Grid.margin, vertical = 8.dp),
            )
        }

        TabRow(selectedTabIndex = tab) {
            Tab(
                selected = tab == 0,
                onClick = { tab = 0 },
                text = { Text(stringResource(R.string.people_chat_tab)) },
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = { Text(stringResource(R.string.people_about_tab)) },
            )
        }

        if (tab == 0) {
            val recent = remember(row, recentCalls) { latestCallForRow(row, recentCalls) }
            if (recent != null) {
                PersonRecentCallRow(
                    call = recent,
                    displayName = row.displayName,
                    reach = reach,
                    hasActiveCall = activeCall != null,
                    onCallBack = {
                        scope.launch { calls.start(member.net.networkId, member.nick) }
                    },
                )
            }
            BufferScreen(
                controller = controller,
                stores = stores,
                deviceSettings = deviceSettings,
                moderation = moderation,
                slots = slots,
                onQuickSwitch = onQuickSwitch,
                onNavigateUp = null,
                onShowMembers = null,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            PersonAbout(
                row = row,
                member = member,
                clients = clients,
                people = people,
                allRows = rows,
                recentCalls = recentCalls,
                contacts = contacts,
                now = now,
                dismissTick = dismissTick,
                onDismissLink = {
                    people.dismissLink(it)
                    dismissTick++
                },
                onOpenChannel = onOpenChannel,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }

    if (confirmIgnore) {
        AlertDialog(
            onDismissRequest = { confirmIgnore = false },
            title = { Text(stringResource(R.string.people_ignore_nick, member.nick)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmIgnore = false
                        scope.launch {
                            runCatching { blockList.block(member.nick) }.onFailure { return@launch }
                            val result = toasts.show(
                                context.getString(R.string.people_ignored, member.nick),
                                context.getString(R.string.people_undo),
                                duration = androidx.compose.material3.SnackbarDuration.Long,
                            )
                            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                runCatching { blockList.unblock(member.nick) }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.people_ignore)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmIgnore = false }) {
                    Text(stringResource(R.string.people_cancel))
                }
            },
        )
    }
}

@Composable
private fun PersonCallButton(
    action: PersonCallAction,
    outgoingId: String?,
    activeCall: CallView?,
    now: Long,
    onCall: () -> Unit,
    onCancel: (id: String) -> Unit,
    onActiveTap: () -> Unit,
    onDisabledTap: () -> Unit,
) {
    when (action) {
        PersonCallAction.CALL -> Button(onClick = onCall, modifier = Modifier.testTag("personCallButton")) {
            Text(stringResource(R.string.people_call))
        }
        PersonCallAction.CALLING -> {
            val id = outgoingId
            Button(
                onClick = { if (id != null) onCancel(id) },
                modifier = Modifier.testTag("personCallButton"),
            ) {
                Text(stringResource(R.string.people_calling))
            }
        }
        PersonCallAction.ON_CALL -> {
            val elapsed = activeCall?.let { callElapsed(it, now) }.orEmpty()
            Button(onClick = onActiveTap, modifier = Modifier.testTag("personCallButton")) {
                Text("● $elapsed")
            }
        }
        PersonCallAction.DISABLED_OFFLINE, PersonCallAction.DISABLED_NEEDS_FRIEND,
        PersonCallAction.DISABLED_BUSY -> {
            // Disabled visuals, but a tap explains why (offline / needs-friend / busy).
            Box(Modifier.clickable { onDisabledTap() }) {
                Button(onClick = {}, enabled = false, modifier = Modifier.testTag("personCallButton")) {
                    Text(stringResource(R.string.people_call))
                }
            }
        }
    }
}

private fun callElapsed(call: CallView, now: Long): String {
    val s = ((now - (call.answeredAt ?: call.createdAt)) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun PersonRecentCallRow(
    call: CallView,
    displayName: String,
    reach: CallReach,
    hasActiveCall: Boolean,
    onCallBack: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val label = callLabel(call, displayName, System.currentTimeMillis())
        Text(
            "📞 ${label.text} · ${activityTime(call.endedAt ?: call.answeredAt ?: call.createdAt, System.currentTimeMillis())}",
            style = MaterialTheme.typography.bodySmall,
            color = if (label.missed) c.error else c.textSecondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (label.callback && reach == CallReach.AVAILABLE && !hasActiveCall) {
            TextButton(onClick = onCallBack) {
                Text(stringResource(R.string.people_call_back))
            }
        }
    }
}

@Composable
private fun PersonAbout(
    row: DirectoryRow,
    member: com.kevinpostal.fiberirc.data.people.DirectoryMember,
    clients: List<IrcClient>,
    people: PeopleStore,
    allRows: List<DirectoryRow>,
    recentCalls: List<CallView>,
    contacts: List<com.kevinpostal.fiberirc.data.people.Contact>,
    now: Long,
    dismissTick: Int,
    onDismissLink: (pair: String) -> Unit,
    onOpenChannel: (IrcClient, com.kevinpostal.fiberirc.data.irc.IrcBuffer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val scroll = rememberScrollState()

    val memberCalls = remember(row, recentCalls) {
        recentCalls.filter { callInvolvesMembers(it, row.members) }
            .sortedByDescending { it.endedAt ?: it.answeredAt ?: it.createdAt }.take(10)
    }
    val dismissed = remember(dismissTick) { people.dismissedLinks }
    val candidate = remember(row, allRows, dismissed) { linkCandidate(row, allRows, dismissed) }
    val sharedChannels = remember(clients, member) {
        clients.flatMap { client ->
            client.buffers.filter { buffer ->
                buffer.kind == IrcBufferKind.CHANNEL && buffer.member(member.nick) != null
            }.map { client to it }
        }.distinctBy { (client, buffer) -> "${client.settings.networkId}:${buffer.name.lowercase()}" }
    }
    val queryLines = remember(clients, member) {
        clients.firstOrNull { it.settings.networkId == member.net.networkId }
            ?.buffer(member.nick)?.lines.orEmpty()
    }
    val links = remember(queryLines) {
        queryLines.flatMap { line -> UrlRegex.findAll(line.text).map { it.value } }
            .takeLast(20).reversed()
    }
    val contact = remember(contacts, member) {
        contacts.firstOrNull {
            it.networkId == member.net.networkId && it.nick.equals(member.nick, ignoreCase = true)
        }
    }
    var noteText by remember(contact?.note, member) { mutableStateOf(contact?.note.orEmpty()) }

    Column(modifier.verticalScroll(scroll).padding(horizontal = Grid.margin, vertical = 8.dp)) {
        val away = row.members.mapNotNull { m ->
            clients.firstOrNull { it.settings.networkId == m.net.networkId }?.away(m.nick)
        }.firstOrNull { it.isNotEmpty() }
        if (!away.isNullOrEmpty()) {
            AboutHeader(stringResource(R.string.people_about_status))
            Text(away, style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
            Spacer(Modifier.height(12.dp))
        }
        if (row.realname.length >= 2) {
            AboutHeader(stringResource(R.string.people_about_name))
            Text(row.realname, style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
            Spacer(Modifier.height(12.dp))
        }
        AboutHeader(stringResource(R.string.people_about_networks))
        for (m in row.members) {
            val mClient = clients.firstOrNull { it.settings.networkId == m.net.networkId }
            val account = m.friend?.account?.takeIf { it.isNotEmpty() }
                ?: mClient?.buffers?.firstNotNullOfOrNull { buffer ->
                    buffer.takeIf { it.kind == IrcBufferKind.CHANNEL }
                        ?.member(m.nick)?.account?.takeIf { it.isNotEmpty() }
                }.orEmpty()
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.nick, style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
                    Text(
                        "${m.net.name} · " + if (account.isNotEmpty()) {
                            "${context.getString(R.string.people_verified)} ✓"
                        } else {
                            context.getString(R.string.people_not_signed_in) + " ⚠"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = c.textSecondary,
                    )
                    if (!m.net.hasMonitor) {
                        Text(
                            context.getString(R.string.people_no_monitor, m.net.name),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )
                    }
                }
                if (row.members.size > 1) {
                    TextButton(
                        onClick = { scope.launch { people.unlink(m.net.networkId, m.nick) } },
                    ) { Text(stringResource(R.string.people_unlink)) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (memberCalls.isNotEmpty()) {
            AboutHeader(stringResource(R.string.people_about_calls))
            for (call in memberCalls) {
                val label = callLabel(call, row.displayName, now)
                Text(
                    "📞 ${label.text} · ${activityTime(call.endedAt ?: call.answeredAt ?: call.createdAt, now)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (label.missed) c.error else c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        if (candidate != null) {
            AboutHeader(stringResource(R.string.people_same_person))
            Text(
                context.getString(R.string.people_link_yes) + " / " + context.getString(R.string.people_link_no),
                style = MaterialTheme.typography.bodySmall,
                color = c.textSecondary,
            )
            Text(
                "${candidate.displayName} · ${candidate.primary.nick} · ${candidate.primary.net.name}",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textPrimary,
            )
            Row {
                TextButton(
                    onClick = {
                        scope.launch {
                            people.link(
                                ContactRef(member.net.networkId, member.nick),
                                ContactRef(candidate.primary.net.networkId, candidate.primary.nick),
                            )
                        }
                    },
                ) { Text(stringResource(R.string.people_link_yes)) }
                TextButton(onClick = { onDismissLink(linkPairKey(row, candidate)) }) {
                    Text(stringResource(R.string.people_link_no))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (sharedChannels.isNotEmpty()) {
            AboutHeader(stringResource(R.string.people_about_channels))
            for ((client, buffer) in sharedChannels) {
                Text(
                    buffer.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.link,
                    modifier = Modifier.clickable { onOpenChannel(client, buffer) }
                        .padding(vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        if (links.isNotEmpty()) {
            AboutHeader(stringResource(R.string.people_about_links))
            for (link in links) {
                Text(
                    link,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.link,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { runCatching { uriHandler.openUri(link) } }
                        .padding(vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        AboutHeader(stringResource(R.string.people_about_note))
        TextField(
            value = noteText,
            onValueChange = {
                noteText = it
                people.setNote(member.net.networkId, member.nick, it)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.people_note_private),
            style = MaterialTheme.typography.bodySmall,
            color = c.textSecondary,
        )
    }
}

@Composable
private fun AboutHeader(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = LocalFiberIrcColors.current.textSecondary,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}
