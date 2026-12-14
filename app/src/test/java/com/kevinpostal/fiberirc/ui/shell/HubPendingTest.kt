package com.kevinpostal.fiberirc.ui.shell

import com.kevinpostal.fiberirc.data.push.PendingCounts
import org.junit.Assert.assertEquals
import org.junit.Test

/** [HubBadges.withPending]: channel-mention folding only; query notes are dropped, never synthesized. */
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

    private fun buffersOf(flags: List<KeyedHubBuffer>) = flags.map { it.buffer }

    @Test
    fun emptyPendingPassesLiveFlagsThrough() {
        val base = listOf(live("n1", "#a", unread = 2), live("n1", "bob", unread = 1, isQuery = true))
        assertEquals(base, HubBadges.withPending(base, emptyMap()))
    }

    @Test
    fun notedChannelMentionsAddToTheLiveRow() {
        val base = listOf(live("n1", "#general", unread = 2))
        val merged = HubBadges.withPending(base, mapOf(BufferKey("n1", "#GENERAL") to PendingCounts(1, 1)))
        assertEquals(listOf(HubBuffer(false, false, 3, 1, true, false)), buffersOf(merged))
        // The roll-ups see the bump: a highlight outranks the unread sums.
        assertEquals(1, HubBadges.networkBadge(buffersOf(merged)))
        assertEquals(1, HubBadges.activityBadge(merged))
    }

    @Test
    fun queryNotesAreDroppedEvenForLiveRows() {
        val base = listOf(live("n1", "bob", unread = 1, isQuery = true))
        val merged = HubBadges.withPending(base, mapOf(BufferKey("n1", "BOB") to PendingCounts(2, 2)))
        assertEquals(listOf(base.single().buffer), buffersOf(merged))
        assertEquals(1, HubBadges.dmBadge(buffersOf(merged)))
    }

    @Test
    fun unknownConversationsNeverSynthesize() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "alice") to PendingCounts(2, 0)))
        assertEquals(emptyList<HubBuffer>(), buffersOf(merged))
        assertEquals(0, HubBadges.dmBadge(buffersOf(merged)))
        assertEquals(0, HubBadges.activityBadge(merged))
        assertEquals(0, HubBadges.networkBadge(buffersOf(merged)))
    }

    @Test
    fun unknownChannelMentionJoinsAsActivity() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "#new") to PendingCounts(1, 1)))
        assertEquals(listOf(HubBuffer(false, false, 1, 1, true, false)), buffersOf(merged))
        assertEquals(0, HubBadges.dmBadge(buffersOf(merged)))
        assertEquals(1, HubBadges.activityBadge(merged))
        assertEquals(1, HubBadges.networkBadge(buffersOf(merged)))
    }

    @Test
    fun unknownPlainChannelUnreadIsDropped() {
        val merged = HubBadges.withPending(emptyList(), mapOf(BufferKey("n1", "#new") to PendingCounts(3, 0)))
        assertEquals(emptyList<HubBuffer>(), buffersOf(merged))
        assertEquals(0, HubBadges.activityBadge(merged))
        assertEquals(0, HubBadges.networkBadge(buffersOf(merged)))
    }

    @Test
    fun mutedRowsDropNotesAndNeverSynthesize() {
        val base = listOf(live("n1", "#muted", unread = 4, muted = true))
        val pending = mapOf(BufferKey("n1", "#muted") to PendingCounts(5, 5))
        assertEquals(listOf(base.single().buffer), buffersOf(HubBadges.withPending(base, pending)))
        assertEquals(0, HubBadges.networkBadge(buffersOf(HubBadges.withPending(base, pending))))
    }

    @Test
    fun serverRowsNeverBadgeFromNotes() {
        val base = listOf(live("n1", "Net", isServer = true))
        val pending = mapOf(BufferKey("n1", "net") to PendingCounts(2, 2))
        val merged = HubBadges.withPending(base, pending)
        assertEquals(listOf(base.single().buffer), buffersOf(merged))
        assertEquals(0, HubBadges.networkBadge(buffersOf(merged)))
    }

    @Test
    fun archivedLiveRowsKeepTheirFeedRulesAfterABump() {
        val base = listOf(live("n1", "#arch", unread = 1, archived = true))
        val merged = HubBadges.withPending(base, mapOf(BufferKey("n1", "#ARCH") to PendingCounts(1, 1)))
        assertEquals(0, HubBadges.dmBadge(buffersOf(merged)))
        // The tile still sees the mention (archived only quiets the feeds).
        assertEquals(1, HubBadges.networkBadge(buffersOf(merged)))

    }
}
