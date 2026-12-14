package com.kevinpostal.fiberirc.ui.shell

import com.kevinpostal.fiberirc.data.push.PendingCounts
import org.junit.Assert.assertEquals
import org.junit.Test

/** [HubBadges.withPending]: background-push counts fold into the roll-ups without breaking their rules. */
class HubPendingTest {
    private fun live(
        network: String,
        buffer: String,
        unread: Int = 0,
        highlights: Int = 0,
        showUnread: Boolean = true,
        muted: Boolean = false,
        isServer: Boolean = false,
        isQuery: Boolean = false,
        archived: Boolean = false,
    ) = KeyedHubBuffer(
        BufferKey(network, buffer),
        HubBuffer(isServer, isQuery, unread, highlights, showUnread && !muted, archived),
        muted,
    )

    @Test
    fun emptyPendingPassesLiveFlagsThrough() {
        val base = listOf(live("n1", "#a", unread = 2), live("n1", "bob", unread = 1, isQuery = true))
        assertEquals(base.map { it.buffer }, HubBadges.withPending(base, emptyMap()))
    }

    @Test
    fun notedCountsAddToTheLiveRow() {
        val base = listOf(live("n1", "#general", unread = 2))
        val merged = HubBadges.withPending(base, mapOf(BufferKey("n1", "#GENERAL") to PendingCounts(1, 1)))
        assertEquals(listOf(HubBuffer(false, false, 3, 1, true, false)), merged)
        // The roll-ups see the bump: a highlight outranks the unread sums.
        assertEquals(1, HubBadges.networkBadge(merged))
        assertEquals(1, HubBadges.activityBadge(merged))
    }

    @Test
    fun mutedRowsDropNotesAndNeverSynthesize() {
        val base = listOf(live("n1", "#muted", unread = 4, muted = true))
        val pending = mapOf(BufferKey("n1", "#muted") to PendingCounts(5, 5))
        assertEquals(listOf(base.single().buffer), HubBadges.withPending(base, pending))
        assertEquals(0, HubBadges.networkBadge(HubBadges.withPending(base, pending)))
    }

    @Test
    fun serverRowsNeverBadgeFromNotes() {
        val base = listOf(live("n1", "Net", isServer = true))
        val pending = mapOf(BufferKey("n1", "net") to PendingCounts(2, 2))
        val merged = HubBadges.withPending(base, pending)
        assertEquals(listOf(base.single().buffer), merged)
        assertEquals(0, HubBadges.networkBadge(merged))
    }

    @Test
    fun unknownConversationJoinsAsAVisibleDM() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "alice") to PendingCounts(2, 0)))
        assertEquals(listOf(HubBuffer(false, true, 2, 0, true, false)), merged)
        assertEquals(2, HubBadges.dmBadge(merged))
        assertEquals(2, HubBadges.activityBadge(merged))
        assertEquals(2, HubBadges.networkBadge(merged))
    }

    @Test
    fun unknownChannelMentionJoinsAsActivity() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "#new") to PendingCounts(1, 1)))
        assertEquals(listOf(HubBuffer(false, false, 1, 1, true, false)), merged)
        assertEquals(0, HubBadges.dmBadge(merged))
        assertEquals(1, HubBadges.activityBadge(merged))
        assertEquals(1, HubBadges.networkBadge(merged))
    }

    @Test
    fun unknownPlainChannelUnreadBadgesTheTileButNotActivity() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "#new") to PendingCounts(3, 0)))
        assertEquals(0, HubBadges.activityBadge(merged))
        assertEquals(3, HubBadges.networkBadge(merged))
    }

    @Test
    fun archivedLiveRowsKeepTheirFeedRulesAfterABump() {
        val base = listOf(live("n1", "bob", unread = 1, isQuery = true, archived = true))
        val merged = HubBadges.withPending(base, mapOf(BufferKey("n1", "bob") to PendingCounts(1, 0)))
        assertEquals(0, HubBadges.dmBadge(merged))
        assertEquals(0, HubBadges.activityBadge(merged))
        // The tile still sees the unread sum (archived only quiets the feeds).
        assertEquals(2, HubBadges.networkBadge(merged))
    }
}
