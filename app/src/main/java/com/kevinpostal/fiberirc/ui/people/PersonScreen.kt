package com.kevinpostal.fiberirc.ui.people

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pending
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.calls.CallError
import com.kevinpostal.fiberirc.data.calls.CallReach
import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.calls.callErrorText
import com.kevinpostal.fiberirc.data.calls.callLabel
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
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.Button
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.shell.BufferScreen
import com.kevinpostal.fiberirc.ui.shell.ChatSlots
import com.kevinpostal.fiberirc.ui.shell.HubToasts
import com.kevinpostal.fiberirc.ui.shell.ShellController
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

private val UrlRegex = Regex("""https?://\S+""")

/**
 * One person's screen (ports iOS `PersonViewController`): a `NavBar` with the name, back and menu
 * buttons, a header with the round avatar, status subline and call button, Chat | About segments,
 * and the signed-out and on-call banners. Chat embeds [BufferScreen] for the member's query buffer
 * (its own bar stays off); About is inset grouped cards laid out below the bar.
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
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    about: Boolean = false,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows = rememberDirectoryRows(
        people, calls, clients, revision,
        queryBadges = emptyMap(),
    )
    PeopleAvailabilityRefresh(people, rows)
    val row = remember(rows, rowKey) { rows.firstOrNull { row -> row.key == rowKey || row.members.any {
        "${it.net.networkId}:${it.nick}".equals(rowKey, true)
    } } }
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

    var memberIndex by rememberSaveable(rowKey) { mutableIntStateOf(row.members.indexOfFirst {
        "${it.net.networkId}:${it.nick}".equals(rowKey, true)
    }.coerceAtLeast(0)) }
    val member = row.members.getOrNull(memberIndex) ?: row.primary
    var tab by rememberSaveable(rowKey) { mutableIntStateOf(if (about) 1 else 0) }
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

    // A linked person can span networks: acknowledge only the identity being viewed.
    LaunchedEffect(rowKey, member, recentCalls) {
        calls.markSeen(listOf(ContactRef(member.net.networkId, member.nick)))
    }
    // Chat embeds the query buffer's thread without pushing a route: the person screen owns the
    // back stack, so the show must not record history or fire onShown.
    LaunchedEffect(rowKey, member, client, tab) {
        if (tab == 0 && client != null) {
            val b = client.queryBuffer(member.nick)
            if (about) { onBack(); controller.show(b, client) }
            else {
                controller.hub.hide(com.kevinpostal.fiberirc.ui.shell.BufferKey.of(client, b).string, false)
                if (stores.archiveList.isArchived(member.net.networkId, b.name)) controller.setArchived(false, client, b)
                controller.show(b, client, userInitiated = false, recordHistory = false)
            }
        }
    }

    Column(modifier.fillMaxSize().background(c.background).testTag("personScreen")) {
        NavBar(
            title = row.displayName,
            leading = { NavBackButton(onClick = onBack) },
            trailing = {
                Box {
                    NavButton(
                        icon = Icons.Outlined.Pending,
                        contentDescription = stringResource(R.string.people_more_actions),
                        onClick = { menuOpen = true },
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (client != null) {
                            DropdownMenuItem(text = { Text("Whois") }, onClick = { menuOpen = false; if (about) onBack(); controller.navigation.whois(client, member.nick) })
                            if (!client.serviceIdentity(member.nick, "")) DropdownMenuItem(text = { Text("Ping") }, onClick = {
                                menuOpen = false; client.requestCtcp(client.queryBuffer(member.nick), member.nick, "PING")
                            })
                        }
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
                                            toasts.showUndo(
                                                scope,
                                                context.getString(R.string.people_removed_friend, removed.nick),
                                                context.getString(R.string.people_undo),
                                            ) { runCatching { people.add(removed.networkId, removed.nick) } }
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
                            destructive = true,
                            onClick = {
                                menuOpen = false
                                confirmIgnore = true
                            },
                        )
                    }
                }
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LetterAvatar(row.displayName, 44.dp, shape = CircleShape)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    personSubline(row, statusText),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                )
                if (row.members.size > 1) {
                    Box {
                        Text(
                            "${member.nick} · ${member.net.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.link,
                            modifier = Modifier.clickable { netMenuOpen = true }
                                .padding(vertical = 4.dp),
                        )
                        DropdownMenu(expanded = netMenuOpen, onDismissRequest = { netMenuOpen = false }) {
                            row.members.forEachIndexed { index, m ->
                                DropdownMenuItem(
                                    text = { Text("${m.nick} · ${m.net.name}") },
                                    trailingIcon = {
                                        if (index == memberIndex) Icon(Icons.Rounded.Check, contentDescription = null, tint = c.link)
                                    },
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
            Spacer(Modifier.width(12.dp))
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
        }

        SegmentedControl(
            options = listOf(
                stringResource(R.string.people_chat_tab),
                stringResource(R.string.people_about_tab),
            ),
            selectedIndex = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 16.dp).testTag("personTabs"),
        )
        if (row.status?.signedOut == true) {
            PersonBanner(
                context.getString(R.string.people_signed_out_banner, row.primary.nick),
            )
        }
        val bannerCall = activeCall?.takeIf { callInvolvesMembers(it, row.members) }
        if (bannerCall != null) {
            val elapsed = callElapsed(bannerCall, nowSec)
            PersonBanner(
                context.getString(R.string.people_on_call_with, row.displayName, elapsed),
            )
        }
        Spacer(Modifier.height(8.dp))

        if (tab == 0) {
            val history = remember(row, recentCalls) { recentCalls.filter { callInvolvesMembers(it, row.members) } }
            if (history.isNotEmpty()) androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 140.dp),
            ) {
                items(history.size, key = { history[it].id }) { i ->
                    val recent = history[i]
                    PersonRecentCallRow(
                        call = recent, displayName = recent.nick,
                        reach = reachFor(availability, recent.networkId, recent.nick),
                        hasActiveCall = activeCall != null || outgoing != null || blockList.isBlocked(recent.nick),
                        onCallBack = { calls.contactAction(recent.networkId, recent.nick, null) },
                    )
                }
            }
            if (!about && controller.current?.client === client && controller.current?.buffer?.name.equals(member.nick, true)) BufferScreen(
                controller = controller,
                linked = row.members.map { ContactRef(it.net.networkId, it.nick) },
                stores = stores,
                deviceSettings = deviceSettings,
                moderation = moderation,
                slots = slots,
                navigationBar = false,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            val resources = LocalResources.current
            val dismissedLinks = remember(dismissTick) { people.dismissedLinks }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().background(c.groupedBackground),
                contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
            ) {
                personAbout(
                    resources = resources,
                    row = row,
                    member = member,
                    clients = clients,
                    people = people,
                    allRows = rows,
                    recentCalls = recentCalls,
                    contacts = contacts,
                    now = now,
                    dismissedLinks = dismissedLinks,
                    onDismissLink = {
                        people.dismissLink(it)
                        dismissTick++
                    },
                    onOpenChannel = onOpenChannel,
                )
            }
        }
    }

    if (confirmIgnore) {
        AlertDialog(
            onDismissRequest = { confirmIgnore = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmIgnore = false
                        scope.launch {
                            runCatching { blockList.block(member.nick) }.onFailure {
                                controller.showError("Couldn’t ignore ${member.nick}", it)
                                return@launch
                            }
                            toasts.showUndo(
                                scope,
                                context.getString(R.string.people_ignored, member.nick),
                                context.getString(R.string.people_undo),
                            ) { runCatching { blockList.unblock(member.nick) }.onFailure { controller.showError("Couldn’t undo ignore", it) } }
                        }
                    },
                    destructive = true,
                ) { Text(stringResource(R.string.people_ignore)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmIgnore = false }) {
                    Text(stringResource(R.string.people_cancel))
                }
            },
            title = { Text(stringResource(R.string.people_ignore_nick, member.nick)) },
        )
    }
}

/** The grey rounded banner under the header (signed-out warning, on-call timer). */
@Composable
private fun PersonBanner(text: String) {
    val c = LocalFiberIrcColors.current
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = c.textPrimary,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)
            .background(c.hover, RoundedCornerShape(8.dp))
            .padding(horizontal = Grid.gutter, vertical = Grid.unit),
    )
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
    val c = LocalFiberIrcColors.current
    val width = Modifier.widthIn(min = 118.dp)
    // iOS keeps the button tappable while greyed out: the tap explains why it cannot dial.
    when (action) {
        PersonCallAction.CALL -> Button(
            onClick = onCall,
            color = c.online,
            compact = true,
            modifier = width.testTag("personCallButton"),
        ) {
            Text(stringResource(R.string.people_call))
        }
        PersonCallAction.CALLING -> {
            val id = outgoingId
            Button(
                onClick = { if (id != null) onCancel(id) },
                color = c.textSecondary,
                compact = true,
                modifier = width.testTag("personCallButton"),
            ) {
                Text(stringResource(R.string.people_calling))
            }
        }
        PersonCallAction.ON_CALL -> {
            val elapsed = activeCall?.let { callElapsed(it, now) }.orEmpty()
            Button(
                onClick = onActiveTap,
                color = c.online,
                compact = true,
                modifier = width.testTag("personCallButton"),
            ) {
                Text("● ${stringResource(R.string.people_on_call)} $elapsed")
            }
        }
        PersonCallAction.DISABLED_OFFLINE, PersonCallAction.DISABLED_NEEDS_FRIEND,
        PersonCallAction.DISABLED_BUSY ->
            Button(
                onClick = onDisabledTap,
                color = c.textSecondary,
                compact = true,
                modifier = width.alpha(0.5f).testTag("personCallButton"),
            ) {
                Text(stringResource(R.string.people_call))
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
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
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

/** The About tab as inset grouped cards (iOS's plain stack is laid out below the bar instead). */
private fun LazyListScope.personAbout(
    resources: Resources,
    row: DirectoryRow,
    member: com.kevinpostal.fiberirc.data.people.DirectoryMember,
    clients: List<IrcClient>,
    people: PeopleStore,
    allRows: List<DirectoryRow>,
    recentCalls: List<CallView>,
    contacts: List<com.kevinpostal.fiberirc.data.people.Contact>,
    now: Long,
    dismissedLinks: Set<String>,
    onDismissLink: (pair: String) -> Unit,
    onOpenChannel: (IrcClient, com.kevinpostal.fiberirc.data.irc.IrcBuffer) -> Unit,
) {
    val away = row.members.mapNotNull { m ->
        clients.firstOrNull { it.settings.networkId == m.net.networkId }?.away(m.nick)
    }.firstOrNull { it.isNotEmpty() }
    if (!away.isNullOrEmpty()) {
        settingsSection(
            key = "status",
            header = resources.getString(R.string.people_about_status),
            rows = listOf({
                Text(
                    away,
                    style = MaterialTheme.typography.bodyLarge,
                    color = LocalFiberIrcColors.current.textPrimary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }),
        )
    }
    if (row.realname.length >= 2) {
        settingsSection(
            key = "name",
            header = resources.getString(R.string.people_about_name),
            rows = listOf({
                Text(
                    row.realname,
                    style = MaterialTheme.typography.bodyLarge,
                    color = LocalFiberIrcColors.current.textPrimary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }),
        )
    }
    settingsSection(
        key = "networks",
        header = resources.getString(R.string.people_about_networks),
        rows = row.members.map<_, @Composable () -> Unit> { m ->
            {
                PersonNetworkRow(member = m, clients = clients, linkable = row.members.size > 1, people = people)
            }
        },
    )
    val memberCalls = recentCalls.filter { callInvolvesMembers(it, row.members) }
        .sortedByDescending { it.endedAt ?: it.answeredAt ?: it.createdAt }.take(10)
    if (memberCalls.isNotEmpty()) {
        settingsSection(
            key = "calls",
            header = resources.getString(R.string.people_about_calls),
            rows = memberCalls.map<_, @Composable () -> Unit> { call ->
                {
                    val label = callLabel(call, row.displayName, now)
                    Text(
                        "📞 ${label.text} · ${activityTime(call.endedAt ?: call.answeredAt ?: call.createdAt, now)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (label.missed) LocalFiberIrcColors.current.error else LocalFiberIrcColors.current.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            },
        )
    }
    val candidate = linkCandidate(row, allRows, dismissedLinks)
    if (candidate != null) {
        settingsSection(
            key = "link",
            header = resources.getString(R.string.people_same_person),
            rows = listOf({
                PersonLinkCandidate(
                    row = row,
                    member = member,
                    candidate = candidate,
                    people = people,
                    onDismissLink = onDismissLink,
                )
            }),
        )
    }
    val sharedChannels = clients.flatMap { client ->
        client.buffers.filter { buffer ->
            buffer.kind == IrcBufferKind.CHANNEL && buffer.member(member.nick) != null
        }.map { client to it }
    }.distinctBy { (client, buffer) -> "${client.settings.networkId}:${buffer.name.lowercase()}" }
    if (sharedChannels.isNotEmpty()) {
        settingsSection(
            key = "channels",
            header = resources.getString(R.string.people_about_channels),
            rows = sharedChannels.map<_, @Composable () -> Unit> { (client, buffer) ->
                {
                    SettingsRow(
                        title = buffer.name,
                        titleColor = LocalFiberIrcColors.current.link,
                        onClick = { onOpenChannel(client, buffer) },
                    )
                }
            },
        )
    }
    val queryLines = clients.firstOrNull { it.settings.networkId == member.net.networkId }
        ?.buffer(member.nick)?.lines.orEmpty()
    val links = queryLines.flatMap { line -> UrlRegex.findAll(line.text).map { it.value } }
        .takeLast(20).reversed()
    if (links.isNotEmpty()) {
        settingsSection(
            key = "links",
            header = resources.getString(R.string.people_about_links),
            rows = links.map<_, @Composable () -> Unit> { link ->
                {
                    val uriHandler = LocalUriHandler.current
                    SettingsRow(
                        title = link,
                        titleColor = LocalFiberIrcColors.current.link,
                        onClick = { runCatching { uriHandler.openUri(link) } },
                    )
                }
            },
        )
    }
    settingsSection(
        key = "note",
        header = resources.getString(R.string.people_about_note),
        footer = resources.getString(R.string.people_note_private),
        rows = listOf({
            PersonNoteField(member = member, people = people, contacts = contacts)
        }),
    )
}

@Composable
private fun PersonNetworkRow(
    member: com.kevinpostal.fiberirc.data.people.DirectoryMember,
    clients: List<IrcClient>,
    linkable: Boolean,
    people: PeopleStore,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var unlinkError by remember(member) { mutableStateOf(false) }
    val mClient = clients.firstOrNull { it.settings.networkId == member.net.networkId }
    val account = member.friend?.account?.takeIf { it.isNotEmpty() }
        ?: mClient?.buffers?.firstNotNullOfOrNull { buffer ->
            buffer.takeIf { it.kind == IrcBufferKind.CHANNEL }
                ?.member(member.nick)?.account?.takeIf { it.isNotEmpty() }
        }.orEmpty()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(member.nick, style = MaterialTheme.typography.bodyLarge, color = c.textPrimary)
            Text(
                "${member.net.name} · " + if (account.isNotEmpty()) {
                    "${context.getString(R.string.people_verified)} ✓"
                } else {
                    context.getString(R.string.people_not_signed_in) + " ⚠"
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.textSecondary,
            )
            if (!member.net.hasMonitor) {
                Text(
                    context.getString(R.string.people_no_monitor, member.net.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                )
            }
        }
        if (linkable) {
            if (unlinkError) Text("Unlink failed. Try again.", color = c.error)
            TextButton(
                onClick = {
                    scope.launch { unlinkError = people.unlink(member.net.networkId, member.nick).isFailure }
                },
            ) { Text(stringResource(R.string.people_unlink)) }
        }
    }
}

@Composable
private fun PersonLinkCandidate(
    row: DirectoryRow,
    member: com.kevinpostal.fiberirc.data.people.DirectoryMember,
    candidate: DirectoryRow,
    people: PeopleStore,
    onDismissLink: (pair: String) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    var linkError by remember(member, candidate.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        if (linkError) Text("Link failed. Try again.", color = c.error)
        Text(
            "Is ${candidate.primary.nick} on ${candidate.primary.net.name} also ${row.displayName}? " +
                "Linking puts both into one conversation.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.textPrimary,
        )
        Row {
            TextButton(
                onClick = {
                    scope.launch {
                        linkError = people.link(
                            ContactRef(member.net.networkId, member.nick),
                            ContactRef(candidate.primary.net.networkId, candidate.primary.nick),
                        ).isFailure
                    }
                },
            ) { Text(stringResource(R.string.people_link_yes)) }
            TextButton(onClick = { onDismissLink(linkPairKey(row, candidate)) }) {
                Text(stringResource(R.string.people_link_no))
            }
        }
    }
}

@Composable
private fun PersonNoteField(
    member: com.kevinpostal.fiberirc.data.people.DirectoryMember,
    people: PeopleStore,
    contacts: List<com.kevinpostal.fiberirc.data.people.Contact>,
) {
    val contact = remember(contacts, member) {
        contacts.firstOrNull {
            it.networkId == member.net.networkId && it.nick.equals(member.nick, ignoreCase = true)
        }
    }
    val key = com.kevinpostal.fiberirc.data.people.contactKey(member.net.networkId, member.nick)
    val errors by people.noteErrors.collectAsState()
    var noteText by rememberSaveable(key) { mutableStateOf(contact?.note.orEmpty()) }
    OutlinedTextField(
        value = noteText,
        onValueChange = {
            noteText = it.take(500)
            people.setNote(member.net.networkId, member.nick, noteText)
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("personNote"),
        minLines = 3,
    )
    errors[key]?.let { Text(it, color = LocalFiberIrcColors.current.error) }
    TextButton(onClick = { people.setNote(member.net.networkId, member.nick, noteText, immediately = true) }) {
        Text(if (key in errors) "Retry saving note" else "Save note")
    }
}
