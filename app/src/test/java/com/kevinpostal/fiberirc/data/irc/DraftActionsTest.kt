package com.kevinpostal.fiberirc.data.irc

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class DraftActionsTest {
    @Test fun privateQuoteStaysOnOneLineAndRejectsCredentials() {
        assertEquals("<alice> one two — ", DraftActions.privateText("alice", " one\r\ntwo\u2028", false))
        assertNull(DraftActions.privateText("alice", "NickServ IDENTIFY not-a-password", false))
        assertNull(DraftActions.privateText("alice", "\u000304red", false))
    }

    @Test fun quotingKeepsExistingTextAndDoesNotOverwriteCommandsOrEdits() {
        val row = IrcLine(Instant.EPOCH, "a", "one\n/quit", IrcLineKind.MESSAGE)
        assertEquals("> a: one\n> /quit\nold draft", DraftActions.quote(row, "old draft", false))
        assertNull(DraftActions.quote(row, "/msg b unfinished", false))
        assertNull(DraftActions.quote(row, "editing", true))
    }

    @Test fun recallDoesNotExposeCommandsOrCrossConversations() {
        val channel = IrcBuffer("#a", IrcBufferKind.CHANNEL)
        val other = IrcBuffer("#b", IrcBufferKind.CHANNEL)
        channel.rememberSent("message")
        channel.rememberSent("/ns identify secret")
        channel.rememberSent("message")
        assertEquals("message", channel.recalled(0))
        assertNull(channel.recalled(1))
        assertNull(other.recalled(0))
    }
}
