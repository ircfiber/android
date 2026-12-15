package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The hub's destination state (the tab router parallel to [AppRouter], which keeps routing links, not tabs):
 * the selected tab in rail order, one back stack per tab, the Home strip's network filter, and each tab's
 * previewed row. A row's first tap previews it (the pitch's preview below the row); tapping the same row
 * again opens its thread. Main-thread confined, like [ShellController].
 */
class HubRouter {
    var tab by mutableStateOf(HubTab.HOME)
        private set

    /** One back stack per tab (threads on Home/DMs/Activity, rooms on Voice). */
    var stacks by mutableStateOf(mapOf<HubTab, List<HubRoute>>())
        private set

    /** The Home strip's filter (a network id, or the network name when there is none); null shows all servers. */
    var selectedNetwork by mutableStateOf<String?>(null)
        private set

    /** Each tab's previewed row (its first tap); a second tap on it opens the thread. */
    var previews by mutableStateOf(mapOf<HubTab, BufferKey?>())
        private set

    /** The current tab's top route, or null on its root. */
    fun top(which: HubTab = tab): HubRoute? = stacks[which]?.lastOrNull()

    /** The current tab's previewed row, if its first tap has landed and no other row has since. */
    fun preview(which: HubTab = tab): BufferKey? = previews[which]

    fun select(t: HubTab) {
        tab = t
    }

    fun selectNetwork(id: String?) {
        selectedNetwork = id
    }

    /** Pushes [route] onto the current tab's stack (a second tap, a link, a switcher pick). */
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

    /**
     * A row tap on the current tab: the first tap previews the row (false), tapping the previewed row again
     * opens its thread (true; the caller pushes it via [openThread]). Tapping another row moves the preview.
     */
    fun previewTap(key: BufferKey): Boolean {
        val current = previews[tab]
        return if (current != null && current.matches(key)) {
            true
        } else {
            previews = previews + (tab to key)
            false
        }
    }

    /**
     * The second tap: pushes the thread unless it is already open. Returns the key the caller shows.
     * Clearing the tab's preview keeps Back returning to an unpreviewed list.
     */
    fun openThread(key: BufferKey): BufferKey {
        push(HubRoute.Thread(key))
        previews = previews + (tab to null)
        return key
    }
}
