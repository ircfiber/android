package com.kevinpostal.fiberirc.data.push

import com.kevinpostal.fiberirc.ui.shell.BufferKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PushBadges]: background pushes count per buffer; mention inference, suppression and clearing. */
class PushBadgesTest {
    private fun data(
        buffer: String = "#Chat",
        sender: String = "alice",
        body: String = "alice: hello there",
        ownNick: String = "me",
        category: String = PushPayload.CATEGORY_BUFFER_MESSAGE,
        silent: Boolean = false,
    ): PushPayload = PushPayload.parse(
        mapOf(
            "networkId" to "net1",
            "buffer" to buffer,
            "sender" to sender,
            "ownNick" to ownNick,
            "msgid" to "m1",
            "t" to "1730000000123",
            "title" to sender,
            "subtitle" to "net",
            "body" to body,
            "threadId" to "net1:${buffer.lowercase()}",
            "category" to category,
            "badge" to "3",
            "silent" to silent.toString(),
        ),
    )!!

    @Test
    fun plainChannelMessageCountsUnreadOnly() {
        val p = data()
        assertFalse(p.isMentionLike())
        val badges = PushBadges()
        badges.note(p)
        assertEquals(mapOf(BufferKey("net1", "#chat") to PendingCounts(1, 0)), badges.pending.value)
    }

    @Test
    fun channelMentionCountsAHighlight() {
        val p = data(body = "alice: me, look here")
        assertTrue(p.isMentionLike())
        val badges = PushBadges()
        badges.note(p)
        assertEquals(mapOf(BufferKey("net1", "#chat") to PendingCounts(1, 1)), badges.pending.value)
    }

    @Test
    fun nickMatchNeedsAWordEdge() {
        // Own nick "al" is inside "alice", not a mention of us.
        assertFalse(data(body = "alice: hello there", ownNick = "al").isMentionLike())
        assertTrue(data(body = "alice: al, hi", ownNick = "al").isMentionLike())
        assertFalse(data(body = "alice: hi", ownNick = "").isMentionLike())
    }

    @Test
    fun directMessageCountsUnreadOnly() {
        val p = data(buffer = "alice", sender = "alice", body = "hey you")
        assertFalse(p.isChannel)
        assertFalse(p.isMentionLike())
        val badges = PushBadges()
        badges.note(p)
        assertEquals(mapOf(BufferKey("net1", "alice") to PendingCounts(1, 0)), badges.pending.value)
    }

    @Test
    fun inviteCountsAHighlight() {
        val p = data(category = PushPayload.CATEGORY_CHANNEL_INVITE, body = "alice invited you to #chat")
        assertTrue(p.isMentionLike())
        val badges = PushBadges()
        badges.note(p)
        assertEquals(mapOf(BufferKey("net1", "#chat") to PendingCounts(1, 1)), badges.pending.value)
    }

    @Test
    fun silentPushesAreNeverNoted() {
        val badges = PushBadges()
        badges.note(data(silent = true))
        assertTrue(badges.pending.value.isEmpty())
        assertFalse(data(silent = true).isMentionLike())
    }

    @Test
    fun notesAccumulateAndFoldBufferCase() {
        val badges = PushBadges()
        badges.note(data())
        badges.note(data(body = "alice: me again"))
        badges.note(data(buffer = "#CHAT"))
        assertEquals(mapOf(BufferKey("net1", "#chat") to PendingCounts(3, 1)), badges.pending.value)
    }

    @Test
    fun shownClearsTheBufferCaseInsensitively() {
        val badges = PushBadges()
        badges.note(data())
        badges.note(data(buffer = "alice", sender = "alice", body = "hey"))
        badges.shown(BufferKey("net1", "#CHAT"))
        assertEquals(mapOf(BufferKey("net1", "alice") to PendingCounts(1, 0)), badges.pending.value)
    }

    @Test
    fun clearWipesEveryNetwork() {
        val badges = PushBadges()
        badges.note(data())
        badges.clear()
        assertTrue(badges.pending.value.isEmpty())
    }
}
