package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.IndeterminateCheckBox
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.data.api.NetworkInfo
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.ContextMenu
import com.kevinpostal.fiberirc.ui.components.CountBadge
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.MenuSeparator
import com.kevinpostal.fiberirc.ui.components.classicBevel
import com.kevinpostal.fiberirc.ui.components.itemOnScreen
import com.kevinpostal.fiberirc.ui.components.leadingMark
import com.kevinpostal.fiberirc.ui.theme.Appearance
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/**
 * The hub Home tab's channel list (iOS `BufferListViewController`): [selectedNetwork]'s pins, its row with its
 * channels, conversations, Archives group and "Join a channel" row, then "Add a network" ([BufferListModel]).
 * Tapping a row opens its thread (the caller decides via [onRowTap]). Long-pressing a row offers its actions. It
 * scrolls under the floating tab bar.
 */
@Composable
fun ChannelList(
    controller: ShellController,
    stores: AccountStores,
    selectedNetwork: String?,
    selectedKey: BufferKey?,
    onRowTap: (IrcClient, IrcBuffer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    // Recompose on every client event and on each store the rows read.
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    val pins by stores.pinList.keys.collectAsState()
    val archived by stores.archiveList.keys.collectAsState()
    val collapsed by stores.networkLayout.collapsed.collectAsState()
    stores.networkLayout.networkOrder.collectAsState().value
    stores.bufferPrefs.values.collectAsState().value
    val infos by controller.manager.networkInfos.collectAsState()
    val prefs = controller.hub
    val listed = controller.drawerRows().filter { row ->
        selectedNetwork == null || row == BufferRow.PinnedHeader || row == BufferRow.AddNetwork ||
            rowClient(clients, row)?.let(::stripKey) == selectedNetwork
    }
    val sections = mutableMapOf<Int, Pair<String, String>>()
    val rows = buildList<BufferRow> {
        if ("unread" !in prefs.folded) {
            val unread = clients.flatMapIndexed { i, cl ->
                if (selectedNetwork != null && stripKey(cl) != selectedNetwork) emptyList() else cl.buffers.mapNotNull { b ->
                    if (b.kind == IrcBufferKind.SERVER || controller.hidden(cl, b) || stores.archiveList.isArchived(cl.settings.networkId, b.name) ||
                        controller.effective(BufferPrefsStore.Key.MUTE, cl, b) || (b.highlightCount == 0 &&
                            (b.unreadCount == 0 || !controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, cl, b)))) null
                    else BufferRow.Buffer(i, b)
                }
            }.sortedByDescending { it.buffer.highlightCount > 0 }
            if (unread.isNotEmpty()) {
                sections[size] = "unreadRows" to "Unread"
                if ("unreadRows" in prefs.folded) add(unread.first()) else addAll(unread)
            }
        }
        val pinned = listed.any { it is BufferRow.Pinned }
        val seen = HashSet<String>()
        for (row in listed) {
            if (!pinned && row == BufferRow.PinnedHeader) continue
            if (row is BufferRow.Buffer) {
                val cl = clients[row.client]
                val name = when {
                    row.buffer.kind == IrcBufferKind.QUERY -> "Direct messages"
                    !row.buffer.joined && cl.lastJoinRefusal(row.buffer) == null -> "Left channels"
                    else -> "Channels"
                }
                val id = "${stripKey(cl)}:$name"
                if (seen.add(id)) sections[size] = id to name
                else if (id in prefs.folded) continue
            }
            add(row)
        }
    }
    val bottomInset = LocalBottomBarInset.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun info(cl: IrcClient): NetworkInfo? =
        if (cl.settings.networkId.isEmpty()) null else infos.firstOrNull { it.id == cl.settings.networkId }

    fun isUnread(b: IrcBuffer, cl: IrcClient) =
        b.unreadCount > 0 && controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, cl, b)

    fun edgeKind(row: BufferRow): EdgeKind {
        if (row !is BufferRow.Pinned && row !is BufferRow.Buffer && row !is BufferRow.Network) return EdgeKind.NONE
        val (cl, b) = controller.target(row) ?: return EdgeKind.NONE
        if (b.highlightCount > 0) return EdgeKind.HIGHLIGHT
        return if (isUnread(b, cl)) EdgeKind.UNREAD else EdgeKind.NONE
    }

    fun bufferContent(b: IrcBuffer, cl: IrcClient, inactive: Boolean): RowContent {
        val unread = isUnread(b, cl)
        val isSelected = rowKeyOf(cl, b)?.let { it == selectedKey } == true
        return RowContent(
            text = b.name,
            icon = if (b.kind == IrcBufferKind.CHANNEL && 'k' in b.channelModes) Icons.Filled.Lock else null,
            minHeight = 40.dp,
            textColor = if (unread) c.bufferUnreadText else if (inactive) c.bufferInactiveText else c.bufferText,
            unreadBar = unread,
            highlights = b.highlightCount,
            selected = isSelected,
            stateDescription = if (b.highlightCount > 0) "${b.highlightCount} mentions" else if (unread) "Unread" else null,
        )
    }

    fun content(row: BufferRow): RowContent = when (row) {
        BufferRow.Audio -> RowContent(text = "Audio", icon = null, minHeight = Grid.tapTarget, background = c.networkRow)
        is BufferRow.AudioRoom -> RowContent(text = row.room.name, icon = null, minHeight = 40.dp)
        is BufferRow.AudioPerson -> RowContent(text = row.participant.username, icon = null, minHeight = 40.dp)
        BufferRow.PinnedHeader -> RowContent.header("Pinned", Icons.Filled.PushPin)
        is BufferRow.ArchivesHeader -> RowContent.header(
            "Archives",
            if (row.expanded) Icons.Outlined.IndeterminateCheckBox else Icons.Outlined.AddBox,
        ).copy(stateDescription = if (row.expanded) "Expanded" else "Collapsed", isHeader = false)
        is BufferRow.JoinChannel -> RowContent(text = "Join a channel", icon = Icons.Outlined.AddCircleOutline, minHeight = 40.dp)
        BufferRow.AddNetwork -> RowContent(
            text = "Add a network", icon = Icons.Outlined.AddCircleOutline, minHeight = Grid.tapTarget,
            background = c.networkRow,
        )
        is BufferRow.Network -> {
            val cl = clients[row.client]
            val base = bufferContent(cl.serverBuffer, cl, inactive = cl.state != IrcState.CONNECTED)
            val failedLink = cl.state == IrcState.DISCONNECTED && cl in controller.failed
            val tls = info(cl)?.tls?.let { it != "disabled" } ?: cl.settings.useTLS
            base.copy(
                text = cl.settings.networkName,
                networkAvatar = cl.settings.networkName,
                networkIcon = info(cl)?.iconUrl?.let { controller.api.iconSource(it) },
                minHeight = Grid.tapTarget,
                background = c.networkRow,
                icon = if (failedLink) Icons.Filled.Warning else if (tls) Icons.Filled.VerifiedUser else Icons.Filled.Public,
                iconColor = if (failedLink) c.offline else null,
                isCollapsed = if (cl.settings.networkId.isEmpty()) null else cl.settings.networkId in collapsed,
            )
        }
        is BufferRow.Pinned -> bufferContent(row.buffer, clients[row.client], row.buffer.kind == IrcBufferKind.CHANNEL && !row.buffer.joined)
        is BufferRow.Buffer -> bufferContent(row.buffer, clients[row.client], row.buffer.kind == IrcBufferKind.CHANNEL && !row.buffer.joined)
        is BufferRow.Archived -> bufferContent(row.buffer, clients[row.client], inactive = true)
    }

    fun tapped(row: BufferRow) {
        when (row) {
            BufferRow.PinnedHeader, BufferRow.Audio, is BufferRow.AudioRoom, is BufferRow.AudioPerson -> {}
            is BufferRow.ArchivesHeader -> controller.toggleArchives(clients[row.client].settings.networkId)
            is BufferRow.JoinChannel -> controller.promptJoinChannel(clients[row.client])
            BufferRow.AddNetwork -> controller.navigation.addNetwork(null)
            else -> controller.target(row)?.let { (cl, b) -> onRowTap(cl, b) }
        }
    }

    // Unread rows scrolled off each edge (a row counts once its middle leaves the viewport). `listState.layoutInfo`
    // is a new instance every layout pass even when nothing visible changed, so reading it straight in the
    // composable body free-runs recomposition↔layout; `derivedStateOf` only recomposes when `above`/`below`
    // actually differ.
    val edges by remember(rows) {
        derivedStateOf {
            val layout = listState.layoutInfo
            var above = EdgeKind.NONE
            var below = EdgeKind.NONE
            val visible = layout.visibleItemsInfo
            if (visible.isNotEmpty()) {
                val top = layout.viewportStartOffset
                val bottom = layout.viewportEndOffset - layout.afterContentPadding
                val firstIndex = visible.first().index
                val lastIndex = visible.last().index
                rows.forEachIndexed { i, row ->
                    val kind = edgeKind(row)
                    if (kind == EdgeKind.NONE) return@forEachIndexed
                    val item = visible.firstOrNull { it.index == i }
                    val isAbove = if (item != null) item.offset + item.size / 2 < top else i < firstIndex
                    val isBelow = if (item != null) item.offset + item.size / 2 > bottom else i > lastIndex
                    if (isAbove && above != EdgeKind.HIGHLIGHT) above = kind
                    if (isBelow && below != EdgeKind.HIGHLIGHT) below = kind
                }
            }
            above to below
        }
    }
    val (above, below) = edges

    fun scrollToEdge(topEdge: Boolean) {
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: return
        val last = visible.last().index
        val candidates = rows.indices.filter { edgeKind(rows[it]) != EdgeKind.NONE && if (topEdge) it < first else it > last }
        val i = (if (topEdge) candidates.lastOrNull() else candidates.firstOrNull()) ?: return
        scope.launch { listState.animateScrollToItem(i) }
    }

    var origin by remember { mutableStateOf(Offset.Zero) }
    /** The long-pressed row and its area on the screen. */
    var menu by remember { mutableStateOf<Pair<BufferRow, Rect?>?>(null) }

    Box(modifier.fillMaxSize().background(c.drawerBackground).testTag("bufferList").onGloballyPositioned { origin = it.positionOnScreen() }) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset)) {
            itemsIndexed(rows) { i, row ->
                val section = sections[i]
                if (section != null) {
                    val (id, title) = section
                    val folded = id in prefs.folded
                    BufferCell(RowContent.header(title, if (folded) Icons.Outlined.AddBox else Icons.Outlined.IndeterminateCheckBox)
                        .copy(isHeader = false, stateDescription = if (folded) "Collapsed" else "Expanded"),
                        onClick = { prefs.toggle(id) }, onLongClick = null, onDisclosure = null)
                    if (folded) return@itemsIndexed
                }
                BufferCell(
                    content = content(row),
                    onClick = if (row == BufferRow.PinnedHeader) null else ({ tapped(row) }),
                    onLongClick = if (row is BufferRow.AudioRoom || row is BufferRow.AudioPerson || row == BufferRow.Audio) {
                        null
                    } else ({ menu = row to listState.itemOnScreen(i, origin) }),
                    onDisclosure = (row as? BufferRow.Network)?.let { n ->
                        clients.getOrNull(n.client)?.takeIf { it.settings.networkId.isNotEmpty() }?.let { cl ->
                            { controller.toggleCollapsed(cl) }
                        }
                    },
                )
            }
        }
        menu?.let { (row, area) ->
            ContextMenu(onDismiss = { menu = null }, row = area) {
                RowMenu(controller, stores, clients, row, info = { info(it) }, dismiss = { menu = null })
            }
        }
        if (above != EdgeKind.NONE) UnreadEdge(above, top = true, onClick = { scrollToEdge(true) }, Modifier.align(Alignment.TopCenter))
        if (below != EdgeKind.NONE) {
            UnreadEdge(below, top = false, onClick = { scrollToEdge(false) }, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset))
        }
    }
}

/** The network a row belongs to; null for the rows every network shares. */
private fun rowClient(clients: List<IrcClient>, row: BufferRow): IrcClient? = when (row) {
    is BufferRow.Network -> clients.getOrNull(row.client)
    is BufferRow.Pinned -> clients.getOrNull(row.client)
    is BufferRow.Buffer -> clients.getOrNull(row.client)
    is BufferRow.Archived -> clients.getOrNull(row.client)
    is BufferRow.ArchivesHeader -> clients.getOrNull(row.client)
    is BufferRow.JoinChannel -> clients.getOrNull(row.client)
    BufferRow.PinnedHeader, BufferRow.AddNetwork, BufferRow.Audio, is BufferRow.AudioRoom, is BufferRow.AudioPerson -> null
}

/** The strip key of one network: its id, or its name when there is none (mirrors [BufferKey] fallback). */
internal fun stripKey(client: IrcClient): String =
    client.settings.networkId.ifEmpty { client.settings.networkName }

private fun rowKeyOf(cl: IrcClient, b: IrcBuffer): BufferKey? = BufferKey.of(cl, b)

private enum class EdgeKind { NONE, UNREAD, HIGHLIGHT }

/** IRCCloud's off-screen unread strip: a 24dp hit strip with a 4dp bar on the edge (badge red / accent blue). */
@Composable
private fun UnreadEdge(kind: EdgeKind, top: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val c = LocalFiberIrcColors.current
    val label = when {
        top && kind == EdgeKind.UNREAD -> "Unread channels above"
        top -> "Mentions above"
        kind == EdgeKind.UNREAD -> "Unread channels below"
        else -> "Mentions below"
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(24.dp)
            .combinedClickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(if (top) "unreadAbove" else "unreadBelow"),
        contentAlignment = if (top) Alignment.TopCenter else Alignment.BottomCenter,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(if (kind == EdgeKind.HIGHLIGHT) c.mentionMark else c.link))
    }
}

/** What a drawer row draws (`BufferCell.Content`). */
internal data class RowContent(
    val text: String,
    val icon: ImageVector?,
    val minHeight: Dp,
    /** Overrides the text colour for the icon (the offline warning). */
    val iconColor: Color? = null,
    /** Network identity: a letter avatar keyed by this name with [icon] as a small corner badge. */
    val networkAvatar: String? = null,
    val networkIcon: String? = null,
    /** Non-null only on a collapsible network row: whether its network is collapsed (trailing chevron). */
    val isCollapsed: Boolean? = null,
    val textColor: Color? = null,
    val bold: Boolean = false,
    val small: Boolean = false,
    val background: Color? = null,
    val selected: Boolean = false,
    val unreadBar: Boolean = false,
    val highlights: Int = 0,
    val isHeader: Boolean = false,
    val stateDescription: String? = null,
) {
    companion object {
        /** The Pinned and Archives headers: 32dp, small bold title. */
        fun header(text: String, icon: ImageVector) =
            RowContent(text = text, icon = icon, minHeight = 32.dp, small = true, bold = true, isHeader = true)
    }
}

/** Draw the state marker inside the existing 6dp gutter; the icon and text keylines never move. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BufferCell(content: RowContent, onClick: (() -> Unit)?, onLongClick: (() -> Unit)?, onDisclosure: (() -> Unit)?) {
    val c = LocalFiberIrcColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    val foreground = when {
        content.selected -> c.onSelected
        hovered || pressed -> c.textPrimary
        else -> content.textColor ?: c.bufferText
    }
    val background = when {
        content.selected -> c.selected
        hovered || pressed -> c.hover
        else -> content.background ?: c.drawerBackground
    }
    val edge = when {
        content.selected -> c.selectedEdge
        content.unreadBar -> c.link
        else -> Color.Transparent
    }
    val detail = when {
        content.selected && c.theme == Appearance.DRACULA -> Modifier.border(1.dp, c.accent, c.rowShape)
        edge != Color.Transparent -> Modifier.drawBehind { leadingMark(edge) }
        content.background != null && !content.selected -> Modifier.classicBevel(c)
        else -> Modifier
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = content.minHeight)
            .then(if (content.selected || hovered || pressed) Modifier.clip(c.rowShape) else Modifier)
            .background(background)
            .then(detail)
            .then(if (focused) Modifier.border(1.5.dp, if (content.selected) c.onSelected else c.focus, c.rowShape) else Modifier)
            .combinedClickable(
                interactionSource = interactions, indication = null, enabled = onClick != null,
                onClick = { onClick?.invoke() }, onLongClick = onLongClick,
            )
            .semantics {
                contentDescription = content.text
                content.stateDescription?.let { stateDescription = it }
                if (content.isHeader) heading()
                selected = content.selected
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(Grid.margin))
        Box(Modifier.width(Grid.leadingColumn), contentAlignment = Alignment.Center) {
            val iconTint = if (content.selected) c.onSelected else content.iconColor ?: foreground
            if (content.networkAvatar != null) {
                if (content.networkIcon != null) coil3.compose.AsyncImage(content.networkIcon, null, Modifier.size(Grid.leadingColumn))
                else LetterAvatar(nick = content.networkAvatar, size = Grid.leadingColumn)
                if (content.icon != null) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset(3.dp, 3.dp)
                            .size(14.dp)
                            .background(background, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(content.icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(9.dp))
                    }
                }
            } else if (content.icon != null) {
                Icon(content.icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.width(Grid.textKeyline - Grid.margin - Grid.leadingColumn))
        Text(
            content.text,
            color = foreground,
            fontSize = if (content.small) 14.sp else 15.sp,
            fontWeight = when {
                content.selected -> FontWeight.SemiBold
                content.unreadBar -> FontWeight.Bold
                content.bold -> FontWeight.SemiBold
                else -> FontWeight.Normal
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = Grid.unit),
        )
        if (content.highlights > 0) {
            Spacer(Modifier.width(Grid.gutter))
            CountBadge(if (content.highlights > 99) "99+" else content.highlights.toString())
        }
        if (content.isCollapsed != null && onDisclosure != null) {
            val label = if (content.isCollapsed) "Expand" else "Collapse"
            IconButton(onClick = onDisclosure, modifier = Modifier.size(Grid.tapTarget).testTag("networkDisclosure")) {
                Icon(
                    if (content.isCollapsed) Icons.Rounded.ChevronRight else Icons.Rounded.ExpandMore,
                    contentDescription = label,
                    tint = foreground,
                )
            }
        } else {
            Spacer(Modifier.width(Grid.margin))
        }
    }
}

/** A row's long-press menu: its own actions, then the actions every row offers. */
@Composable
internal fun RowMenu(
    controller: ShellController,
    stores: AccountStores,
    clients: List<IrcClient>,
    row: BufferRow,
    info: (IrcClient) -> NetworkInfo?,
    dismiss: () -> Unit,
) {
    val own = rowActions(controller, stores, clients, row, info = { info(it) })
    @Composable
    fun item(a: RowAction) = DropdownMenuItem(
        text = { Text(a.title) },
        leadingIcon = { Icon(a.icon, contentDescription = null) },
        enabled = a.enabled,
        destructive = a.destructive,
        onClick = {
            dismiss()
            a.perform()
        },
    )
    own.forEach { item(it) }
    if (own.isNotEmpty()) MenuSeparator()
    globalActions(controller, stores, clients, row).forEach { item(it) }
}

private class RowAction(
    val title: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val perform: () -> Unit,
)

private fun rowActions(
    controller: ShellController,
    stores: AccountStores,
    clients: List<IrcClient>,
    row: BufferRow,
    info: (IrcClient) -> NetworkInfo?,
): List<RowAction> = when (row) {
    is BufferRow.Network -> clients.getOrNull(row.client)?.let { networkActions(controller, stores, it, info(it)) } ?: emptyList()
    is BufferRow.Pinned -> clients.getOrNull(row.client)?.let { bufferActions(controller, stores, row.buffer, it) } ?: emptyList()
    is BufferRow.Buffer -> clients.getOrNull(row.client)?.let { bufferActions(controller, stores, row.buffer, it) } ?: emptyList()
    is BufferRow.Archived -> clients.getOrNull(row.client)?.let { bufferActions(controller, stores, row.buffer, it) } ?: emptyList()
    else -> emptyList()
}

private fun networkActions(controller: ShellController, stores: AccountStores, cl: IrcClient, info: NetworkInfo?): List<RowAction> {
    val actions = ArrayList<RowAction>()
    val networkId = cl.settings.networkId
    if (info != null) {
        if (controller.canDisconnect(cl) && (info.connected == true || info.status in listOf("connecting", "retrying"))) {
            actions += RowAction(if (info.connected == true) "Disconnect" else "Stop retrying", Icons.Outlined.FlashOff) {
                controller.disconnectNetwork(cl)
            }
        }
        actions += RowAction(if (info.connected == true) "Reconnect" else "Connect", Icons.Outlined.Bolt) { controller.reconnectNetwork(cl) }
        actions += RowAction("Server log & services", Icons.Outlined.Settings) { controller.show(cl.serverBuffer, cl) }
    }
    if (networkId.isNotEmpty()) actions += RowAction("Edit Connection", Icons.Outlined.Edit) { controller.editConnection(cl) }
    if (networkId.isNotEmpty()) actions += RowAction("Move to folder or change icon…", Icons.Outlined.Settings) { controller.manageServer = cl }
    actions += RowAction("Clear backlog…", Icons.Outlined.DeleteSweep) { controller.clearHistory(cl, cl.serverBuffer) }
    if (networkId.isNotEmpty()) {
        val collapsed = networkId in stores.networkLayout.collapsed.value
        actions += RowAction(
            if (collapsed) "Expand" else "Collapse",
            if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
        ) { controller.toggleCollapsed(cl) }
    }
    actions += RowAction("Mark All as Read", Icons.Outlined.CheckCircle) {
        for (b in cl.buffers) cl.markRead(b)
        controller.updateMenuState()
    }
    if (info != null && controller.canDisconnect(cl)) {
        actions += RowAction("Delete", Icons.Outlined.Delete, destructive = true) { controller.confirmDeleteNetwork(cl) }
    }
    return actions
}

private fun bufferActions(controller: ShellController, stores: AccountStores, b: IrcBuffer, cl: IrcClient): List<RowAction> {
    val networkId = cl.settings.networkId
    val pinned = stores.pinList.isPinned(networkId, b.name)
    val pin = RowAction(if (pinned) "Unpin" else "Pin", Icons.Outlined.PushPin) { controller.setPinned(!pinned, cl, b) }
    val archived = stores.archiveList.isArchived(networkId, b.name)
    val archive = RowAction(
        if (archived) "Reopen" else if (b.kind == IrcBufferKind.QUERY) "Close conversation" else "Archive",
        if (archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
    ) { controller.setArchived(!archived, cl, b) }
    val markRead = RowAction("Mark as Read", Icons.Outlined.CheckCircle) {
        cl.markRead(b)
        controller.updateMenuState()
    }
    val delete = RowAction("Delete", Icons.Outlined.Delete, destructive = true) { controller.confirmDelete(cl, b) }
    val accountActions = networkId.isNotEmpty()   // pins and archives belong to an account network
    return when (b.kind) {
        IrcBufferKind.CHANNEL -> if (b.joined) {
            // Offline the PART can't be sent.
            val connected = cl.state == IrcState.CONNECTED
            val leave = RowAction(
                if (connected) "Leave" else "Leave (Offline)",
                Icons.AutoMirrored.Outlined.Logout,
                destructive = true,
                enabled = connected,
            ) { controller.confirmLeave(cl, b) }
            val invite = RowAction("Invite to Channel…", Icons.Outlined.PersonAdd) { controller.promptInvite(cl, b) }
            val displayOptions = RowAction("Display Options", Icons.Outlined.Tune) {
                controller.navigation.displayOptions(cl, b)
            }
            listOf(leave, invite) + (if (accountActions) listOf(pin) else emptyList()) + listOf(markRead, displayOptions)
        } else {
            val rejoin = RowAction("Rejoin", Icons.AutoMirrored.Rounded.Undo) { cl.joinChannel(b.name, b.channelModeArgs['k']) }
            val dismiss = if (cl.lastJoinRefusal(b) != null) listOf(RowAction("Dismiss", Icons.Outlined.Archive) {
                controller.dismissRefusal(cl, b)
            }) else emptyList()
            listOf(rejoin) + dismiss + (if (accountActions) listOf(archive) else emptyList()) + listOf(delete)
        }
        IrcBufferKind.QUERY -> {
            val whois = RowAction("Whois", Icons.Outlined.Badge) {
                controller.navigation.whois(cl, b.name)
            }
            listOf(whois) + (if (accountActions) listOf(pin, archive) else emptyList()) + listOf(markRead, delete)
        }
        IrcBufferKind.SERVER -> emptyList()
    }
}

/**
 * The section on every row: Mark All as Read, Join a Channel… and Send a Message… (on the row's network, else
 * asked), Add a Network…, Delete Active Conversations…, Reorder Connections… (2 or more networks) and Reorder
 * Pins… (2 or more pins).
 */
private fun globalActions(controller: ShellController, stores: AccountStores, clients: List<IrcClient>, row: BufferRow): List<RowAction> {
    val client = rowClient(clients, row)
    val actions = arrayListOf(
        RowAction("Mark All as Read", Icons.Outlined.CheckCircle) { controller.markAllChannelsRead() },
        RowAction("Join a Channel…", Icons.Outlined.AddComment) { controller.promptJoinChannel(client) },
        RowAction("Send a Message…", Icons.Outlined.EditNote) { controller.promptSendMessage(client) },
        RowAction("Add a Network…", Icons.Outlined.Language) {
            controller.navigation.addNetwork(null)
        },
        RowAction("Delete Active Conversations…", Icons.Outlined.DeleteSweep) {
            controller.navigation.conversationCleanup()
        },
    )
    if (controller.networkItems().size >= 2) {
        actions += RowAction("Reorder Connections…", Icons.Outlined.SwapVert) {
            controller.reorderConnections()
        }
    }
    if (controller.visiblePins(controller.pinScope).size >= 2) {
        actions += RowAction("Reorder Pins…", Icons.Outlined.PushPin) {
            controller.reorderPins()
        }
    }
    return actions
}
