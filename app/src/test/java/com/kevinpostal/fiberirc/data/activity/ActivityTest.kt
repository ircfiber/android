package com.kevinpostal.fiberirc.data.activity

import com.kevinpostal.fiberirc.data.irc.AppForegroundMonitoring
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcEncryptionConfig
import com.kevinpostal.fiberirc.data.irc.IrcTransport
import com.kevinpostal.fiberirc.data.irc.ConnectionEvent
import com.kevinpostal.fiberirc.data.irc.PathMonitoring
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class HistoryTransport : IrcTransport {
    private val channel = Channel<ConnectionEvent>(Channel.UNLIMITED)
    override val events: Flow<ConnectionEvent> = channel.receiveAsFlow()
    val sentLines = ArrayList<String>()
    override fun connect(host: String, port: Int, tls: Boolean) {}
    override fun send(line: String) {
        sentLines.add(line)
    }
    override fun disconnect() {}
    fun feed(line: String) {
        channel.trySend(ConnectionEvent.Line(line))
    }
}

private class HistoryPath : PathMonitoring {
    override var isSatisfied = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
}

private class HistoryForeground : AppForegroundMonitoring {
    override var isForeground = true
    override var isActive = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
}

private class MemoryStorage : MentionStorage {
    var records: List<MentionRecord> = emptyList()
    override fun load() = records
    override fun save(records: List<MentionRecord>) {
        this.records = records
    }
    override fun clear() {
        records = emptyList()
    }
}

/** Mention history recording and the pure activity feed (ports `ActivityHome`/`ActivitySidebar` cases). */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityTest {
    private val dispatcher = UnconfinedTestDispatcher()

    private fun client(nick: String = "tester"): Pair<IrcClient, HistoryTransport> {
        val t = HistoryTransport()
        val c = IrcClient(
            ConnectionSettings(nick = nick, realName = "", autoJoinChannels = "", networkId = "n1"),
            t, HistoryPath(), HistoryForeground(), dispatcher, encryption = IrcEncryptionConfig.Plaintext,
        )
        c.connect()
        t.feed(":s 001 $nick :hi")
        return c to t
    }

    @Test
    fun recordsChannelHighlightsOnly() {
        val (c, t) = client()
        val storage = MemoryStorage()
        val history = MentionHistory(storage)
        history.observe(c)
        t.feed(":alice!u@h PRIVMSG #general :hey tester, look here")
        // Own lines, other channels' plain lines and queries never record.
        t.feed(":tester!u@h PRIVMSG #general :my own words tester")
        t.feed(":bob!u@h PRIVMSG #general :no highlights at all")
        t.feed(":carol!u@h PRIVMSG carol :hey tester")
        assertEquals(1, history.all.size)
        assertEquals("alice", history.all[0].nick)
        assertEquals("#general", history.all[0].buffer)
        c.dispose()
    }

    @Test
    fun ignoresIgnoredSendersAndCapsHistory() {
        val (c, t) = client()
        val storage = MemoryStorage()
        var now = 100_000L
        val history = MentionHistory(storage, clock = { now })
        history.isIgnored = { it == "alice" }
        history.observe(c)

        t.feed(":alice!u@h PRIVMSG #general :hey tester")
        assertTrue(history.all.isEmpty())
        // 500 entries cap and 30-day retention.
        for (i in 1..600) {
            history.record(MentionRecord("n1", "#general", i.toLong(), null, "bob", "hey tester $i"))
        }
        assertEquals(500, history.all.size)
        now = 100_000L + 31L * 24 * 60 * 60 * 1000
        history.record(MentionRecord("n1", "#general", 1_000_000L, null, "bob", "hey tester"))
        assertTrue(history.all.all { it.t >= 100_000L + 24 * 60 * 60 * 1000 })
        c.dispose()
    }

    @Test
    fun dedupesOnNetworkBufferTime() {
        val storage = MemoryStorage()
        val history = MentionHistory(storage, clock = { 1_000_000L })

        history.record(MentionRecord("n1", "#a", 5L, "m1", "bob", "first"))
        history.record(MentionRecord("n1", "#a", 5L, "m2", "bob", "second"))
        assertEquals(1, history.all.size)
        assertEquals("second", history.all[0].text)
    }

    private fun buffers(vararg defs: Triple<String, String, Long?>) = defs.associate { (net, buf, marker) ->
        "$net:${buf.lowercase()}" to FeedBuffer(net, buf, marker, archived = false, hidden = false)
    }

    @Test
    fun mentionRowsMergeHistoryAndUnreadNewestFirst() {
        val rows = mentionRows(
            history = listOf(
                MentionRecord("n1", "#a", 100L, null, "bob", "hey tester"),
                MentionRecord("n1", "#gone", 300L, null, "bob", "hey tester"),
            ),
            unread = listOf(UnreadHighlight("n1", "#a", 200L, "carol", "tester look")),
            buffers = buffers(Triple("n1", "#a", 50L)),
            isIgnored = { false },
            me = { "tester" },
        )
        assertEquals(listOf(200L, 100L), rows.map { it.t })
        assertTrue(rows[0].unread)
        assertTrue(rows[1].unread)
        assertEquals("carol", rows[0].nick)
    }

    @Test
    fun mentionRowsDropArchivedHiddenMissingAndIgnored() {
        val rows = mentionRows(
            history = listOf(
                MentionRecord("n1", "#arch", 100L, null, "bob", "hey tester"),
                MentionRecord("n1", "#hid", 100L, null, "bob", "hey tester"),
                MentionRecord("n1", "#gone", 100L, null, "bob", "hey tester"),
                MentionRecord("n1", "#ok", 100L, null, "spammer", "hey tester"),
                MentionRecord("n1", "#ok", 90L, null, "bob", "hey tester"),
            ),
            unread = emptyList(),
            buffers = mapOf(
                "n1:#arch" to FeedBuffer("n1", "#arch", null, archived = true, hidden = false),
                "n1:#hid" to FeedBuffer("n1", "#hid", null, archived = false, hidden = true),
                "n1:#ok" to FeedBuffer("n1", "#ok", null, archived = false, hidden = false),
            ),
            isIgnored = { it == "spammer" },
            me = { "tester" },
        )
        assertEquals(1, rows.size)
        assertEquals(90L, rows[0].t)
    }

    @Test
    fun mutedBuffersKeepTheirRowsInTheFeed() {
        // The feed has no mute input by design: a muted channel's mention stays visible here while
        // HubBadges.activityBadge excludes it (covered there).
        val rows = mentionRows(
            history = listOf(MentionRecord("n1", "#muted", 100L, null, "bob", "hey tester")),
            unread = emptyList(),
            buffers = buffers(Triple("n1", "#muted", null)),
            isIgnored = { false },
            me = { "tester" },
        )
        assertEquals(1, rows.size)
        assertEquals("#muted", rows[0].buffer)
    }

    @Test
    fun filtersMentionViews() {
        val rows = listOf(
            MentionRow("1", "n1", "", "#a", 3L, "bob", "hey tester", true),
            MentionRow("2", "n1", "", "#a", 2L, "carol", "word awake", false),
            MentionRow("3", "n1", "", "#b", 1L, "dave", "nothing here", false),
        )
        assertEquals(3, filterMentions(rows, ActivityFilter.All, listOf("awake")).size)
        assertEquals(1, filterMentions(rows, ActivityFilter.Me, emptyList()) { "tester" }.size)
        assertEquals(1, filterMentions(rows, ActivityFilter.Words, listOf("awake")).size)
        assertEquals(2, filterMentions(rows, ActivityFilter.Channel("n1:#a"), emptyList()).size)
        assertEquals(1, filterMentions(rows, ActivityFilter.Who("BOB"), emptyList()).size)
        assertEquals(1, filterMentions(rows, ActivityFilter.Word("awake"), emptyList()).size)
    }

    @Test
    fun facetsCountChannelsSendersAndWords() {
        val rows = listOf(
            MentionRow("1", "n1", "", "#a", 3L, "bob", "hey tester awake", true),
            MentionRow("2", "n1", "", "#a", 2L, "carol", "word awake", true),
            MentionRow("3", "n1", "", "#b", 1L, "bob", "nothing", false),
        )
        val (channels, people, words) = activityFacets(rows, listOf("awake"), now = 10L)
        assertEquals(listOf("n1:#a", "n1:#b"), channels.map { it.key })

        assertEquals(2, channels[0].unread)
        assertEquals(listOf("bob", "carol"), people.map { it.nick })
        assertEquals(2, words.single().count)
    }

    @Test
    fun collapseRunsFoldSameDaySameBuffer() {
        val rows = listOf(
            MentionRow("1", "n1", "", "#a", 3_000L, "bob", "one", false),
            MentionRow("2", "n1", "", "#a", 2_000L, "bob", "two", false),
            MentionRow("3", "n1", "", "#b", 1_000L, "bob", "three", false),
        )
        val items = collapseRuns(rows)
        assertEquals(3, items.size)
        assertTrue(items[0] is FeedItem.Row)
        val more = items[1] as FeedItem.More
        assertEquals(1, more.count)
        assertEquals("#a", more.buffer)
        assertTrue(items[2] is FeedItem.Row)
    }

    @Test
    fun activityTimeFormatsRecency() {
        val now = 1_000_000_000L
        assertEquals("now", activityTime(now - 10_000, now))
        assertEquals("12m", activityTime(now - 12 * 60_000, now))
        assertEquals("", activityTime(null, now))
        assertEquals("Yesterday", activityTime(now - 20 * 60 * 60_000, now))
    }

    @Test
    fun wordRegexSkipsNickChars() {
        assertTrue(mentionsWord(MentionRow("1", "n1", "", "#a", 1L, "b", "hey awake!", true), "awake"))
        assertFalse(mentionsWord(MentionRow("1", "n1", "", "#a", 1L, "b", "awaken", true), "awake"))
        assertFalse(mentionsWord(MentionRow("1", "n1", "", "#a", 1L, "b", null, true), "awake"))
    }

    @Test
    fun channelKeyFoldsBufferCase() {
        assertEquals("n1:#general", channelKey(MentionRow("k", "n1", "", "#General", 1L, null, null, false)))
    }

    @Test
    fun queryLinesNeverRecord() {
        val (c, t) = client()
        val storage = MemoryStorage()
        val history = MentionHistory(storage)
        history.observe(c)
        c.queryBuffer("bob")
        t.feed(":bob!u@h PRIVMSG tester :hey tester secret")
        assertTrue(history.all.isEmpty())
        assertEquals(IrcBufferKind.QUERY, c.buffer("bob")?.kind)
        c.dispose()
    }

    @Test
    fun excerptHitsMarkNickAndWords() {
        val hits = excerptHits("hey tester, awake!", listOf("tester", "awake"))
        assertEquals(listOf(ExcerptHit(4, 10), ExcerptHit(12, 17)), hits)
    }

    @Test
    fun excerptHitsSkipNickCharsAndBlanks() {
        assertTrue(excerptHits("awaken", listOf("awake")).isEmpty())
        assertTrue(excerptHits("hey tester", listOf("  ", "")).isEmpty())
        assertTrue(excerptHits("", listOf("tester")).isEmpty())
        // Case-insensitive, like the chat's highlight tint.
        assertEquals(listOf(ExcerptHit(0, 6)), excerptHits("TESTER hi", listOf("tester")))
    }

    @Test
    fun dayLabelBucketsTodayYesterdayAndDate() {
        val zone = java.time.ZoneId.systemDefault()
        val noon = java.time.LocalDate.of(2026, 6, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Today", dayLabel(noon, noon))
        assertEquals("Yesterday", dayLabel(noon - 24 * 3_600_000L, noon))
        val older = dayLabel(noon - 5 * 86_400_000L, noon)
        assertTrue(older.matches(Regex("[A-Z][a-z]{2}, [A-Z][a-z]{2} \\d{1,2}")))
    }

    @Test
    fun sameActivityFilterMatchesActiveFilter() {
        assertTrue(sameActivityFilter(ActivityFilter.All, ActivityFilter.All))
        assertTrue(sameActivityFilter(ActivityFilter.Channel("n1:#a"), ActivityFilter.Channel("n1:#a")))
        assertFalse(sameActivityFilter(ActivityFilter.Channel("n1:#a"), ActivityFilter.Channel("n1:#b")))
        assertTrue(sameActivityFilter(ActivityFilter.Who("Bob"), ActivityFilter.Who("BOB")))
        assertTrue(sameActivityFilter(ActivityFilter.Word("Awake"), ActivityFilter.Word("awake")))
        assertFalse(sameActivityFilter(ActivityFilter.Me, ActivityFilter.Words))
        assertFalse(sameActivityFilter(ActivityFilter.Who("bob"), ActivityFilter.Word("bob")))
    }
}
