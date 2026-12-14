package com.kevinpostal.fiberirc.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hub router: preview-then-open taps, per-tab back stacks, Home as the root. */
class HubRouterTest {
    private val general = BufferKey("net1", "#general")
    private val random = BufferKey("net1", "#random")
    private val bob = BufferKey("net1", "bob")

    @Test
    fun startsOnHomeWithEmptyStacks() {
        val router = HubRouter()
        assertEquals(HubTab.HOME, router.tab)
        assertNull(router.top())
        assertNull(router.preview())
    }

    @Test
    fun firstTapPreviewsSecondTapOpens() {
        val router = HubRouter()
        assertFalse(router.previewTap(general))
        assertEquals(general, router.preview())
        assertNull(router.top())

        // The second tap reports "open"; the caller pushes it (and shows the buffer).
        assertTrue(router.previewTap(general))
        assertNull(router.top())
        router.openThread(general)
        assertEquals(HubRoute.Thread(general), router.top())

        // Opening clears the preview; Back returns to the unpreviewed list.
        assertNull(router.preview())
        assertTrue(router.pop())
        assertNull(router.top())
    }

    @Test
    fun tappingAnotherRowMovesThePreviewWithoutOpening() {
        val router = HubRouter()
        assertFalse(router.previewTap(general))
        assertFalse(router.previewTap(random))
        assertEquals(random, router.preview())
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
    fun railOrderIsHomePeopleActivityVoice() {
        assertEquals(
            listOf(HubTab.HOME, HubTab.PEOPLE, HubTab.ACTIVITY, HubTab.VOICE),
            HubTab.values().toList(),
        )
}
}
