package com.kevinpostal.fiberirc.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hub router: a row tap opens its thread, per-tab back stacks, Home as the root. */
class HubRouterTest {
    private val general = BufferKey("net1", "#general")
    private val random = BufferKey("net1", "#random")
    private val bob = BufferKey("net1", "bob")

    @Test
    fun startsOnHomeWithEmptyStacks() {
        val router = HubRouter()
        assertEquals(HubTab.HOME, router.tab)
        assertNull(router.top())
    }

    @Test
    fun aRowTapOpensItsThread() {
        val router = HubRouter()
        router.openThread(general)
        assertEquals(HubRoute.Thread(general), router.top())
        assertTrue(router.pop())
        assertNull(router.top())
    }

    @Test
    fun pushingTheOpenThreadIsANoOp() {
        val router = HubRouter()
        router.openThread(general)
        router.openThread(general)
        assertTrue(router.pop())
        assertNull(router.top())
    }

    @Test
    fun eachTabKeepsItsOwnStack() {
        val router = HubRouter()
        router.openThread(general)
        router.select(HubTab.PEOPLE)
        assertNull(router.top())
        router.openThread(bob)
        assertEquals(HubRoute.Thread(bob), router.top())

        router.select(HubTab.HOME)
        assertEquals(HubRoute.Thread(general), router.top())
    }

    @Test
    fun popFallsBackToHomeThenStops() {
        val router = HubRouter()
        router.select(HubTab.ACTIVITY)
        assertTrue(router.pop())
        assertEquals(HubTab.HOME, router.tab)
        assertFalse(router.pop())
    }

    @Test
    fun popUnwindsTheStack() {
        val router = HubRouter()
        router.openThread(general)
        router.push(HubRoute.Room("lobby"))
        assertEquals(HubRoute.Room("lobby"), router.top())
        assertTrue(router.pop())
        assertEquals(HubRoute.Thread(general), router.top())
    }


    @Test
    fun removalHidesAgentAndReturnsHomeWithoutLosingOtherStacks() {
        val router = HubRouter()
        router.openThread(general)
        router.select(HubTab.AGENTBOT)
        router.removeAgent()
        assertEquals(HubTab.HOME, router.tab)
        assertEquals(HubRoute.Thread(general), router.top())
        assertTrue(HubTab.AGENTBOT !in visibleHubTabs(false))
        assertTrue(HubTab.AGENTBOT in visibleHubTabs(true))
    }
}
