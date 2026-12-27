package com.kevinpostal.fiberirc.data.api

import com.kevinpostal.fiberirc.data.prefs.wireRows
import org.junit.Assert.*
import org.junit.Test

class ArchiveQueryTest {
    private fun query(text: String, day: String = "") = ArchiveQuery("network", "#c", false, text, day)

    @Test fun senderAndDateFiltersAreIndependentAndStrict() {
        val q = query("lunch from:@alice today", "2024-02-29")
        assertNull(q.problem)
        assertEquals("alice", q.sender)
        assertEquals("lunch today", q.phrase)
        assertEquals("lunch from:bob today", q.withSender("bob"))
        assertNotNull(query("from:x from:y").problem)
        assertNotNull(query("hello", "2026-02-29").problem)
        assertNotNull(query("from:a!mask").problem)
    }

    @Test fun compactHistoryPreservesStableIdsAndRejectsDisplayModels() {
        val wire = """[{"n":"a","c":"PRIVMSG","x":"hello","t":12345,"eid":91,"i":"msg-id","hm":"a!u@h"}]"""
        val row = wireRows(wire, "#a")!!.single()
        assertEquals("91", row.tags["eid"])
        assertEquals("msg-id", row.tags["msgid"])
        assertEquals("u", row.user)
        assertEquals(listOf("#a", "hello"), row.params)
        assertNull(wireRows(wire.replace("\"x\"", "\"decrypted\""), "#a"))
    }
}
