package com.kevinpostal.fiberirc.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hub Voice tab's Live pill (the pitch's `voicepill`): visibility across tabs, the unmute gate
 * shared with the dock, and room routing on the Voice tab's back stack.
 */
class VoiceLivePillTest {
    @Test
    fun pillShowsForOwnedSessionOrPendingJoin() {
        assertTrue(voicePillVisible(ownedSession = true, pending = false))
        assertTrue(voicePillVisible(ownedSession = true, pending = true))
        assertTrue(voicePillVisible(ownedSession = false, pending = true))
        assertFalse(voicePillVisible(ownedSession = false, pending = false))
    }

    @Test
    fun mutingFromThePillIsAlwaysAllowed() {
        // Muting is local and safe: allowed even with no usable session.
        assertTrue(voiceUnmuteAllowed(muted = false, connected = false, deafened = false, serverMuted = false, canSpeak = false))
        assertTrue(voiceUnmuteAllowed(muted = false, connected = true, deafened = true, serverMuted = true, canSpeak = false))
    }

    @Test
    fun unmutingNeedsAConnectedPermittedSession() {
        assertTrue(voiceUnmuteAllowed(muted = true, connected = true, deafened = false, serverMuted = false, canSpeak = true))
        assertFalse(voiceUnmuteAllowed(muted = true, connected = false, deafened = false, serverMuted = false, canSpeak = true))
        assertFalse(voiceUnmuteAllowed(muted = true, connected = true, deafened = true, serverMuted = false, canSpeak = true))
        assertFalse(voiceUnmuteAllowed(muted = true, connected = true, deafened = false, serverMuted = true, canSpeak = true))
        assertFalse(voiceUnmuteAllowed(muted = true, connected = true, deafened = false, serverMuted = false, canSpeak = false))
    }

    @Test
    fun voiceTabPushesRoomsOnItsOwnStack() {
        val router = HubRouter()
        router.select(HubTab.VOICE)
        router.push(HubRoute.Room("lobby"))
        assertEquals(HubRoute.Room("lobby"), router.top())
        // Re-pushing the open room is a no-op.
        router.push(HubRoute.Room("lobby"))
        assertEquals(listOf(HubRoute.Room("lobby")), router.stacks[HubTab.VOICE])
        // A second room stacks above the first.
        router.push(HubRoute.Room("afterparty"))
        assertEquals(HubRoute.Room("afterparty"), router.top())
    }

    @Test
    fun leavingTheRoomPopsBackToTheRoomList() {
        val router = HubRouter()
        router.select(HubTab.VOICE)
        router.push(HubRoute.Room("lobby"))
        assertTrue(router.pop())
        assertNull(router.top())
    }

    @Test
    fun voiceStackSurvivesHomeThreads() {
        val router = HubRouter()
        val key = BufferKey("net1", "#general")
        router.select(HubTab.HOME)
        router.openThread(key)
        router.select(HubTab.VOICE)
        router.push(HubRoute.Room("lobby"))
        // Each tab keeps its own stack: Home still holds its thread under the Voice room.
        assertEquals(HubRoute.Room("lobby"), router.top(HubTab.VOICE))
        assertEquals(HubRoute.Thread(key), router.top(HubTab.HOME))
    }
}
