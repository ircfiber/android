package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kevinpostal.fiberirc.ui.components.ContextMenu
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.ui.components.CountBadge
import com.kevinpostal.fiberirc.ui.components.classicBevel
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub Home tab's server strip (iOS `HubServerStrip`): one unit per network in rail order — a selection pill, a 40dp
 * rounded tile with the network's initials on its own hue, and the name below — then a dashed ＋ tile. The selected tile
 * is the theme accent and rounder. An offline tile's ring uses the danger colour and nothing else here is red but the
 * [HubBadges.networkBadge]. A tap lists that server below; a long press opens the sidebar's server menu.
 */
@Composable
fun ServerStrip(
    controller: ShellController,
    stores: AccountStores,
    servers: List<IrcClient>,
    selectedNetwork: String?,
    onSelectNetwork: (String) -> Unit,
    pending: Map<BufferKey, PendingCounts>,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
) {
    val revision by controller.manager.revision.collectAsState()
    val infos by controller.manager.networkInfos.collectAsState()
    var menu by remember { mutableStateOf<IrcClient?>(null) }
    val prefs by stores.bufferPrefs.values.collectAsState()
    val collapsed = stores.networkLayout.collapsed.collectAsState().value
    val layout = controller.hub.layout
    val folders = layout.folders.filter { folder -> servers.any { it.settings.networkId in folder.networkIds } }
    val visible = servers.filter { cl -> folders.none { !it.expanded && cl.settings.networkId in it.networkIds } }
    val list = rememberLazyListState()
    LaunchedEffect(selectedNetwork, servers.size) {
        val i = visible.indexOfFirst { stripKey(it) == selectedNetwork }.let { if (it < 0) -1 else it + folders.size }
        if (i >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == i }) list.scrollToItem(i)
    }
    val device by controller.appearanceSettings.collectAsState()
    val tiles: LazyListScope.() -> Unit = {
        items(folders, key = { "folder:${it.id}" }) { folder ->
            androidx.compose.material3.TextButton(enabled = !controller.hub.saving, onClick = {
                controller.saveHub(layout.copy(folders = layout.folders.map {
                    if (it == folder) it.copy(expanded = !it.expanded) else it
                }))
            }) { Text("${folder.name.ifBlank { "Folder" }} · ${if (folder.expanded) "Collapse" else "Expand"}") }
        }
        items(visible, key = { stripKey(it) }) { client ->
            val key = stripKey(client)
            // This tile's live flags plus its share of the background-push counts ([HubBadges.withPending]). The
            // buffers change in place, so the row's own scope must read the revision.
            val flags = remember(client, revision, prefs, pending) { HubBadges.withPending(
                client.buffers.map { b ->
                    val muted = controller.effective(BufferPrefsStore.Key.MUTE, client, b)
                    KeyedHubBuffer(
                        BufferKey.of(client, b),
                        HubBuffer(
                            isServer = b.kind == IrcBufferKind.SERVER,
                            isQuery = b.kind == IrcBufferKind.QUERY,
                            unread = b.unreadCount,
                            highlights = b.highlightCount,
                            // Web `showsUnreadCount`: the pref is on and the buffer is not muted.
                            showsUnread = controller.effective(BufferPrefsStore.Key.SHOW_UNREAD_COUNT, client, b) && !muted,
                            archived = false,
                        ),
                        muted,
                    )
                },
                // Only this server's noted counts: another server's new conversation must not badge this tile.
                pending.filterKeys { it.network == key },
            ) }
            ServerTile(
                name = folders.firstOrNull { key in it.networkIds }?.let { "${it.name} / ${client.settings.networkName}" } ?: client.settings.networkName,
                icon = infos.firstOrNull { it.id == client.settings.networkId }?.iconUrl?.let { controller.api.iconSource(it) },
                selected = selectedNetwork == key,
                glass = device.liquidGlass,
                offline = client.state == IrcState.DISCONNECTED,
                badge = HubBadges.format(HubBadges.networkBadge(flags.map { it.buffer })),
                dimmed = client.settings.networkId in collapsed,
                onTap = { onSelectNetwork(key) },
                onLongPress = { menu = client },
            )
        }
        item(key = "add") { AddTile { controller.navigation.addNetwork(null) } }
    }
    val strip = modifier.background(LocalFiberIrcColors.current.navBar).testTag("serverStrip")
    if (vertical) LazyColumn(
        strip.width(84.dp),
        state = list,
        contentPadding = PaddingValues(bottom = com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset.current),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = tiles,
    ) else LazyRow(
        strip.fillMaxWidth().height(68.dp),
        state = list,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = tiles,
    )
    menu?.let { target ->
        val index = servers.indexOf(target)
        if (index >= 0) ContextMenu(onDismiss = { menu = null }, row = null) {
            RowMenu(controller, stores, servers, BufferRow.Network(index),
                info = { c -> infos.firstOrNull { it.id == c.settings.networkId } }, dismiss = { menu = null })
        }
    }
}

/** Up to three initials of a server name (web `hubTileInitials`). */
internal fun tileInitials(name: String): String {
    val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return if (words.size >= 2) words.take(3).joinToString("") { it.take(1) }.uppercase() else name.take(2).uppercase()
}

/** A server's own hue as a dark saturated fill, the same in every theme (web `hubTileHue`: a 31× hash of the name). */
internal fun tileColor(name: String): Color {
    var h = 0
    var i = 0
    while (i < name.length) {
        val scalar = name.codePointAt(i)
        h = h * 31 + scalar
        i += Character.charCount(scalar)
    }
    return Color.hsv((h.toUInt() % 360u).toFloat(), 0.55f, 0.45f)
}

@Composable
private fun ServerTile(
    name: String,
    icon: String?,
    selected: Boolean,
    glass: Boolean,
    offline: Boolean,
    badge: String?,
    dimmed: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val state = listOfNotNull("Offline".takeIf { offline }, badge?.let { "$it unread" }).joinToString(", ")
    TileUnit(name, selected, onTap, onLongPress, Modifier.testTag("serverTile"), state) {
        if (selected || badge != null) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(4.dp, if (selected) 32.dp else 8.dp)
                    .background(c.textPrimary, RoundedCornerShape(2.dp)),
            )
        }
        val shape = RoundedCornerShape(if (c.classic) 0.dp else if (selected) 16.dp else 12.dp)
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset(x = 2.dp, y = 2.dp)
                .size(40.dp)
                .alpha(if (dimmed && !selected) 0.75f else 1f)
                .clip(shape)
                .background(if (selected) c.accent else tileColor(name))
                // The glass highlight along the top edge.
                .then(
                    when {
                        c.classic -> Modifier.classicBevel(c)
                        glass -> Modifier.background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.16f), 0.15f to Color.Transparent))
                        else -> Modifier
                    },
                )
                .then(
                    if (offline) Modifier.border(2.dp, c.offline, shape)
                    else if (c.classic) Modifier
                    else Modifier.border(0.5.dp, Color.White.copy(alpha = 0.22f), shape),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) coil3.compose.AsyncImage(icon, null, Modifier.size(40.dp))
            else Text(tileInitials(name), color = if (selected) c.onAccent else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (badge != null) CountBadge(badge, Modifier.align(Alignment.TopEnd).offset(x = (-2).dp, y = 26.dp))
    }
}

/** The ＋ tile: a dashed success-green square with an Add label. */
@Composable
private fun AddTile(onTap: () -> Unit) {
    val c = LocalFiberIrcColors.current
    TileUnit("Add", selected = false, onTap, null, Modifier.testTag("serverAdd"), description = "Add a network") {
        Box(
            Modifier.align(Alignment.TopCenter).offset(x = 2.dp, y = 2.dp).size(40.dp).drawBehind {
                val stroke = 2.dp.toPx()
                drawRoundRect(
                    c.online,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = if (c.classic) CornerRadius.Zero else CornerRadius(12.dp.toPx()),
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                )
            },
            contentAlignment = Alignment.Center,
        ) { Text("+", color = c.online, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
    }
}

/** One 54×58dp strip unit: [tile] over the one-line [name]. */
@Composable
private fun TileUnit(
    name: String,
    selected: Boolean,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier,
    state: String = "",
    description: String = name,
    tile: @Composable BoxScope.() -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tips = LocalHubPeople.current?.stores?.accountSettings?.sidebarTooltips?.collectAsState()?.value == true
    Box(
        modifier.hoverable(interaction, enabled = tips)
            .size(54.dp, 58.dp)
            .combinedClickable(interactionSource = null, indication = null, role = Role.Button, onLongClick = onLongPress, onClick = onTap)
            .semantics {
                contentDescription = description
                this.selected = selected
                if (state.isNotEmpty()) stateDescription = state
            },
    ) {
        tile()
        if (hovered && tips) androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
            androidx.compose.material3.Surface { Text(description, Modifier.padding(8.dp)) }
        }
        Text(
            name,
            color = if (selected) c.textPrimary else c.textSecondary,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).width(50.dp).padding(bottom = 1.dp),
        )
    }
}
