package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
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
    val selected = router.selectedNetwork?.takeIf { key -> servers.any { stripKey(it) == key } }
    androidx.compose.runtime.SideEffect { controller.pinScope = selected }
    Column(modifier.fillMaxSize().background(LocalFiberIrcColors.current.background)) {
        NavBar(if (selected == null) "All servers" else "Home", trailing = {
            if (selected != null) androidx.compose.material3.TextButton(onClick = { router.selectNetwork("") }) { androidx.compose.material3.Text("All servers") }
            else if (controller.holiday != null) androidx.compose.material3.TextButton(onClick = { controller.hubPage = "holiday" }) { androidx.compose.material3.Text("Seasonal card") }
            androidx.compose.material3.TextButton(onClick = { controller.hubPage = "layout" }) { androidx.compose.material3.Text("Layout") }
        })
        AgentHomeAction(router)
        HubRail(controller, router)
        val device by controller.appearanceSettings.collectAsState()
        val config = androidx.compose.ui.platform.LocalConfiguration.current
        val vertical = device.sidebarsInLandscape && config.screenWidthDp > config.screenHeightDp
        val strip: @Composable () -> Unit = {
            ServerStrip(controller, stores, servers, selected, { key ->
                if (key == selected) router.selectNetwork("") else {
                    router.selectNetwork(key)
                    servers.firstOrNull { stripKey(it) == key }?.let(controller::focusNetwork)
                }
            }, pending, vertical = vertical)
        }
        if (!vertical) strip()
        androidx.compose.foundation.layout.Row(Modifier.weight(1f)) {
            if (vertical && device.sidebarLeft) strip()
            ChannelList(controller, stores, selected, shown, onRowTap, Modifier.weight(1f))
            if (vertical && !device.sidebarLeft) strip()
        }
        androidx.compose.foundation.layout.Box(Modifier.padding(bottom = com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset.current)) {
            HubRail(controller, router, footer = true)
        }
    }
}
