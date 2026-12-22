package com.kevinpostal.fiberirc.ui.shell

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The hub's destination state (the tab router parallel to [AppRouter], which keeps routing links, not tabs):
 * the selected tab in rail order, one back stack per tab, and the server the Home tab shows. A row tap opens
 * its thread. Main-thread confined, like [ShellController].
 */
class HubRouter(private val prefs: SharedPreferences? = null) {
    var tab by mutableStateOf(HubTab.HOME)
        private set

    /** One back stack per tab (threads on Home/DMs/Activity, rooms on Voice). */
    var stacks by mutableStateOf(mapOf<HubTab, List<HubRoute>>())
        private set

    /**
     * The server whose channels the Home tab lists (a network id, or the network name when there is none), kept across
     * launches. Null, or a server that has gone, shows the first one ([shownNetwork]).
     */
    var selectedNetwork by mutableStateOf(prefs?.getString(KEY_SELECTED_NETWORK, null))
        private set

    /** The current tab's top route, or null on its root. */
    fun top(which: HubTab = tab): HubRoute? = stacks[which]?.lastOrNull()

    fun select(t: HubTab) {
        tab = t
    }

    /** Empties [t]'s stack: tapping the selected tab returns to its list. */
    fun popToRoot(t: HubTab = tab) {
        if (stacks[t].isNullOrEmpty()) return
        stacks = stacks - t
    }

    fun selectNetwork(id: String) {
        if (id == selectedNetwork) return
        selectedNetwork = id
        prefs?.edit()?.putString(KEY_SELECTED_NETWORK, id)?.apply()
    }

    /** The server to list among [networks] (rail order): the selected one, else the first. */
    fun shownNetwork(networks: List<String>): String? = selectedNetwork?.takeIf { it in networks } ?: networks.firstOrNull()

    /** Pushes [route] onto the current tab's stack (a row tap, a link, a switcher pick). */
    fun push(route: HubRoute) {
        val stack = stacks[tab].orEmpty()
        // Re-pushing the open thread is a no-op (a link or pick naming the shown buffer).
        val top = stack.lastOrNull()
        if (top is HubRoute.Thread && route is HubRoute.Thread && top.key.matches(route.key)) return
        if (top is HubRoute.Room && route is HubRoute.Room && top.roomId == route.roomId) return
        stacks = stacks + (tab to (stack + route))
    }

    /**
     * Pops the current tab's stack; an empty non-Home stack goes Home; an empty Home stack pops nothing
     * (false: the activity handles Back). Returns whether anything changed.
     */
    fun pop(): Boolean {
        val stack = stacks[tab].orEmpty()
        if (stack.isNotEmpty()) {
            stacks = stacks + (tab to stack.dropLast(1))
            return true
        }
        if (tab != HubTab.HOME) {
            tab = HubTab.HOME
            return true
        }
        return false
    }

    /** Removes [roomId]'s room screen from every stack (an ended call's room no longer exists). */
    fun dropRoom(roomId: String) {
        stacks = stacks.mapValues { (_, stack) -> stack.filterNot { it is HubRoute.Room && it.roomId == roomId } }
    }

    /** A row tap: pushes the thread unless it is already open. Returns the key the caller shows. */
    fun openThread(key: BufferKey): BufferKey {
        push(HubRoute.Thread(key))
        return key
    }

    private companion object {
        const val KEY_SELECTED_NETWORK = "hub.selectedNetwork"
    }
}
