package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub Home tab's server strip (the pitch's horizontal server strip): one tile per network in
 * [BufferListModel] order, an All tile, and an add tile. The active tile fills with the theme accent; an
 * offline server gets a dashed alarm-red ring (the only red on screen); each tile badges its
 * [HubBadges.networkBadge]. Tapping a tile filters the channel list below to that server (tapping it again
 * goes back to all); long-pressing toggles its [NetworkLayoutStore][com.kevinpostal.fiberirc.data.prefs.NetworkLayoutStore]
 * collapse, which the channel list honors.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ServerStrip(
    controller: ShellController,
    stores: AccountStores,
    selectedNetwork: String?,
    onSelectNetwork: (String?) -> Unit,
    pending: Map<BufferKey, PendingCounts>,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    val collapsed by stores.networkLayout.collapsed.collectAsState()
    stores.networkLayout.networkOrder.collectAsState().value
    stores.bufferPrefs.values.collectAsState().value
    val order = controller.drawerRows().filterIsInstance<BufferRow.Network>().mapNotNull { clients.getOrNull(it.client) }

    LazyRow(modifier.fillMaxWidth().testTag("serverStrip")) {
        item(key = "all") {
            StripTile(
                name = "All servers",
                label = "All",
                selected = selectedNetwork == null,
                offline = false,
                badge = null,
                dimmed = false,
                onTap = { onSelectNetwork(null) },
                onLongPress = null,
            )
        }
        items(order, key = { stripKey(it) }) { client ->
            val key = stripKey(client)
            // This tile's live flags plus its share of the background-push counts ([HubBadges.withPending]).
            val flags = HubBadges.withPending(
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
            )
            StripTile(
                name = client.settings.networkName,
                label = client.settings.networkName,
                selected = selectedNetwork == key,
                offline = client.state == IrcState.DISCONNECTED,
                badge = HubBadges.format(HubBadges.networkBadge(flags.map { it.buffer })),
                dimmed = client.settings.networkId in collapsed,
                onTap = { onSelectNetwork(if (selectedNetwork == key) null else key) },
                onLongPress = { controller.toggleCollapsed(client) },
            )
        }
        item(key = "add") {
            Column(
                Modifier.width(56.dp).combinedClickable(
                    onClick = { controller.navigation.addNetwork(null) },
                    onLongClick = null,
                ).testTag("serverAdd").semantics { contentDescription = "Add a network" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(c.networkRow),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = c.textSecondary)
                }
                Spacer(Modifier.height(2.dp))
                Text("Add", color = c.textSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StripTile(
    name: String,
    label: String,
    selected: Boolean,
    offline: Boolean,
    badge: String?,
    dimmed: Boolean,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
) {
    val c = LocalFiberIrcColors.current
    Column(
        Modifier.width(56.dp).alpha(if (dimmed) 0.45f else 1f)
            .combinedClickable(onClick = onTap, onLongClick = onLongPress)
            .testTag("serverTile").semantics { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .background(if (selected) c.accent else Color.Transparent)
                    .padding(2.dp)
                    .then(if (offline) Modifier.dashedRing(c.offline) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (label == "All") {
                    Icon(Icons.Filled.Public, contentDescription = null, tint = if (selected) c.badgeText else c.textSecondary, modifier = Modifier.size(24.dp))
                } else {
                    LetterAvatar(nick = label, size = 36.dp)
                }
            }
            if (badge != null) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .background(c.badge, RoundedCornerShape(8.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(badge, color = c.badgeText, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            color = if (selected) c.textPrimary else c.textSecondary,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The pitch's dashed alarm-red ring for offline servers (the only red on screen). */
private fun Modifier.dashedRing(color: Color): Modifier = drawBehind {
    val stroke = 3.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(size.minDimension / 2),
        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
    )
}
