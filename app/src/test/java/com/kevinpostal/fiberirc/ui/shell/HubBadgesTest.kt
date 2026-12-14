package com.kevinpostal.fiberirc.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ports `hubCounts.test.ts` (via iOS `HubBadge`): mentions outrank unreads, mute folds into `showsUnread`
 * (muted never badges), archived rows stay out of the DM/People feeds, display caps at 99+. The Activity
 * badge counts channel highlights for non-muted buffers only (DMs belong to People).
 */
class HubBadgesTest {
    private var nextKey = 0
    private fun buf(
        unread: Int = 0,
        highlights: Int = 0,
        showUnread: Boolean = true,
        muted: Boolean = false,
        isServer: Boolean = false,
        isQuery: Boolean = false,
        archived: Boolean = false,
    ) = HubBuffer(isServer, isQuery, unread, highlights, showUnread && !muted, archived)

    private fun keyed(
        unread: Int = 0,
        highlights: Int = 0,
        showUnread: Boolean = true,
        muted: Boolean = false,
        isServer: Boolean = false,
        isQuery: Boolean = false,
        archived: Boolean = false,
    ) = KeyedHubBuffer(
        BufferKey("net1", "buf${nextKey++}"),
        buf(unread, highlights, showUnread, muted, isServer, isQuery, archived),
        muted,
    )

    @Test
    fun bufferBadgePrefersHighlightsThenUnread() {
        assertEquals(2, HubBadges.bufferBadge(unread = 8, highlights = 2, showsUnread = true))
        assertEquals(8, HubBadges.bufferBadge(unread = 8, highlights = 0, showsUnread = true))
        assertEquals(0, HubBadges.bufferBadge(unread = 8, highlights = 0, showsUnread = false))
    }

    @Test
    fun bufferBadgeHonorsMutedAndServer() {
        // Mute folds into showsUnread (web `showsUnreadCount`); highlights are already zero in muted buffers.
        assertEquals(0, HubBadges.bufferBadge(unread = 8, highlights = 0, showsUnread = false))
        assertEquals(0, HubBadges.bufferBadge(unread = 8, highlights = 3, showsUnread = true, isServer = true))
    }

    @Test
    fun networkBadgeShowsOnlyMentionsUntilNoneLeft() {
        val buffers = listOf(
            buf(isServer = true, unread = 99, highlights = 3),
            buf(unread = 5),
            buf(isQuery = true, unread = 8, highlights = 1),
        )
        assertEquals(1, HubBadges.networkBadge(buffers))
        val quiet = listOf(
            buf(isServer = true, unread = 99, highlights = 3),
            buf(unread = 5),
            buf(isQuery = true, unread = 8),
        )
        assertEquals(13, HubBadges.networkBadge(quiet))
    }

    @Test
    fun networkBadgeHonorsShowUnreadAndMute() {
        val buffers = listOf(
            buf(unread = 5, showUnread = false),
            buf(unread = 7, muted = true),
            buf(unread = 4),
        )
        assertEquals(4, HubBadges.networkBadge(buffers))
    }

    @Test
    fun dmBadgeSumsVisibleConversations() {
        val buffers = listOf(
            buf(isQuery = true, unread = 3),
            buf(isQuery = true, unread = 8, highlights = 2),
            buf(isQuery = true, unread = 12, archived = true),
            buf(isQuery = true, unread = 9, muted = true),
            buf(unread = 6),
        )
        assertEquals(5, HubBadges.dmBadge(buffers))
    }

    @Test
    fun peopleBadgeAddsUnseenMissedCalls() {
        val buffers = listOf(
            buf(isQuery = true, unread = 3),
            buf(isQuery = true, unread = 8, highlights = 2),
        )
        assertEquals(5, HubBadges.peopleBadge(buffers, unseenMissedCalls = 0))
        assertEquals(7, HubBadges.peopleBadge(buffers, unseenMissedCalls = 2))
    }

    @Test
    fun activityBadgeCountsChannelHighlightsForNonMutedOnly() {
        val flags = listOf(
            keyed(unread = 6),
            keyed(unread = 8, highlights = 2),
            // Plain channel unreads and DMs are not activity, even with highlights.
            keyed(isQuery = true, unread = 3),
            keyed(isQuery = true, unread = 8, highlights = 2),
            // Muted channels never badge, even when a highlight slipped in.
            keyed(unread = 4, highlights = 3, muted = true),
            keyed(isQuery = true, unread = 12, archived = true),
            keyed(unread = 1, highlights = 1, archived = true),
        )
        assertEquals(2, HubBadges.activityBadge(flags))
    }

    @Test
    fun formatCapsAt99Plus() {
        assertNull(HubBadges.format(0))
        assertEquals("5", HubBadges.format(5))
        assertEquals("99", HubBadges.format(99))
        assertEquals("99+", HubBadges.format(100))
        assertEquals("99+", HubBadges.format(1234))
    }
}
