package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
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
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub Home tab's server strip (iOS `HubServerStrip`): one unit per network in rail order — a selection pill, a 40dp
 * rounded tile with the network's initials on its own hue, and the name below — then a dashed ＋ tile. The selected tile
 * is the theme accent and rounder. An offline tile's ring uses the danger colour and nothing else here is red but the
 * [HubBadges.networkBadge]. A tap lists that server below; a long press toggles its
 * [NetworkLayoutStore][com.kevinpostal.fiberirc.data.prefs.NetworkLayoutStore] collapse, which the list honors.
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
) {
    val revision by controller.manager.revision.collectAsState()
    val prefs by stores.bufferPrefs.values.collectAsState()
    val collapsed = stores.networkLayout.collapsed.collectAsState().value
    val list = rememberLazyListState()
    LaunchedEffect(selectedNetwork, servers.size) {
        val i = servers.indexOfFirst { stripKey(it) == selectedNetwork }
        if (i >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == i }) list.scrollToItem(i)
    }
    LazyRow(
        modifier.fillMaxWidth().height(68.dp).testTag("serverStrip"),
        state = list,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(servers, key = { stripKey(it) }) { client ->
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
                name = client.settings.networkName,
                selected = selectedNetwork == key,
                offline = client.state == IrcState.DISCONNECTED,
                badge = HubBadges.format(HubBadges.networkBadge(flags.map { it.buffer })),
                dimmed = client.settings.networkId in collapsed,
                onTap = { onSelectNetwork(key) },
                onLongPress = { controller.toggleCollapsed(client) },
            )
        }
        item(key = "add") { AddTile { controller.navigation.addNetwork(null) } }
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
    selected: Boolean,
    offline: Boolean,
    badge: String?,
    dimmed: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val state = listOfNotNull("Offline".takeIf { offline }, badge?.let { "$it unread" }).joinToString(", ")
    TileUnit(name, selected, onTap, onLongPress, Modifier.alpha(if (dimmed) 0.5f else 1f).testTag("serverTile"), state) {
        if (selected || badge != null) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(4.dp, if (selected) 32.dp else 8.dp)
                    .background(c.textPrimary, RoundedCornerShape(2.dp)),
            )
        }
        val shape = RoundedCornerShape(if (selected) 16.dp else 12.dp)
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset(x = 2.dp, y = 2.dp)
                .size(40.dp)
                .clip(shape)
                .background(if (selected) c.accent else tileColor(name))
                // The glass highlight along the top edge.
                .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.16f), 0.45f to Color.Transparent))
                .then(
                    if (offline) Modifier.border(2.dp, c.offline, shape)
                    else Modifier.border(0.5.dp, Color.White.copy(alpha = 0.22f), shape),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(tileInitials(name), color = if (selected) c.onAccent else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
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
                    cornerRadius = CornerRadius(12.dp.toPx()),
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
    Box(
        modifier
            .size(54.dp, 58.dp)
            .combinedClickable(interactionSource = null, indication = null, role = Role.Button, onLongClick = onLongPress, onClick = onTap)
            .semantics {
                contentDescription = description
                this.selected = selected
                if (state.isNotEmpty()) stateDescription = state
            },
    ) {
        tile()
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
