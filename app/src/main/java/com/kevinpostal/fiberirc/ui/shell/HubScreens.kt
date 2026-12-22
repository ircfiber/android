package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.data.push.PendingCounts
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The hub's Home tab (iOS `HubHomeViewController`): the navigation bar, the server strip, and the selected server's
 * channel list, which scrolls under the tab bar. A row tap ([onRowTap]) opens its thread.
 */
@Composable
fun HubHomeTab(
    controller: ShellController,
    stores: AccountStores,
    router: HubRouter,
    shown: BufferKey?,
    onRowTap: (IrcClient, IrcBuffer) -> Unit,
    pending: Map<BufferKey, PendingCounts>,
    modifier: Modifier = Modifier,
) {
    controller.manager.revision.collectAsState().value
    val clients by controller.manager.clients.collectAsState()
    stores.networkLayout.networkOrder.collectAsState().value
    val servers = controller.drawerRows().filterIsInstance<BufferRow.Network>().mapNotNull { clients.getOrNull(it.client) }
    val selected = router.shownNetwork(servers.map(::stripKey))
    Column(modifier.fillMaxSize().background(LocalFiberIrcColors.current.background)) {
        NavBar("Home")
        ServerStrip(controller, stores, servers, selected, router::selectNetwork, pending)
        ChannelList(
            controller = controller,
            stores = stores,
            selectedNetwork = selected,
            selectedKey = shown,
            onRowTap = onRowTap,
            modifier = Modifier.weight(1f),
        )
    }
}
