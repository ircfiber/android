package com.kevinpostal.fiberirc.data.irc

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MonitorTransport : IrcTransport {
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

private class MonitorPath : PathMonitoring {
    override var isSatisfied = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
}

private class MonitorForeground : AppForegroundMonitoring {
    override var isForeground = true
    override var isActive = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
}

/** MONITOR presence: caps, limits, watch-list sync, numerics, AWAY and the listener callback. */
@OptIn(ExperimentalCoroutinesApi::class)
class PresenceTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val t = MonitorTransport()
    private var c = IrcClient(
        ConnectionSettings(nick = "n", realName = "", autoJoinChannels = ""),
        t, MonitorPath(), MonitorForeground(), dispatcher, encryption = IrcEncryptionConfig.Plaintext,
    )
    private var presenceEvents = 0
    private val presenceListener = object : IrcClientListener {
        override fun presenceChanged(client: IrcClient) {
            presenceEvents++
        }
    }

    @After
    fun tearDown() {
        c.dispose()
    }

    private fun register(monitorIsupport: String? = null) {
        c.connect()
        t.sentLines.clear()
        t.feed(":s CAP * LS :server-time extended-monitor")
        assertTrue(t.sentLines.any { it.startsWith("CAP REQ") && it.contains("extended-monitor") })
        t.sentLines.clear()
        if (monitorIsupport != null) t.feed(":s 005 n $monitorIsupport :are supported")
        t.feed(":s 001 n :hi")
        t.sentLines.clear()
    }

    @Test
    fun monitorLimitFollowsIsupport() {
        register("MONITOR=100")
        assertEquals(100, c.monitorLimit)
        c.dispose()
    }

    @Test
    fun bareMonitorTokenMeans100() {
        register("MONITOR")
        assertEquals(100, c.monitorLimit)
        c.dispose()
    }

    @Test
    fun missingMonitorMeansNoPresence() {
        register("CHANTYPES=#")
        assertNull(c.monitorLimit)
        c.setMonitored(setOf("alice"))
        assertTrue(t.sentLines.none { it.startsWith("MONITOR") })
        assertNull(c.presence("alice"))
        c.dispose()
    }

    @Test
    fun setMonitoredSendsDiffedBatches() {
        register("MONITOR=100")
        c.setMonitored(setOf("alice", "bob", "carol"))
        assertEquals(listOf("MONITOR + alice,bob,carol"), t.sentLines)
        t.sentLines.clear()
        // No change: nothing sent.
        c.setMonitored(setOf("carol", "bob", "alice"))
        assertTrue(t.sentLines.isEmpty())
        // Diff: only the delta lines go out.
        c.setMonitored(setOf("bob", "dave"))
        assertEquals(listOf("MONITOR + dave", "MONITOR - alice,carol"), t.sentLines)
    }

    @Test
    fun watchListTruncatesToLimitInSortedOrder() {
        register("MONITOR=2")
        c.setMonitored(setOf("zebra", "apple", "mango"))
        assertEquals(listOf("MONITOR + apple,mango"), t.sentLines)
    }

    @Test
    fun registrationResendsMonitorClearAndFullSet() {
        register("MONITOR=100")
        c.setMonitored(setOf("alice"))
        t.sentLines.clear()
        // A new 001 re-arms the server-side list.
        t.feed(":s 001 n :hi again")
        assertEquals(listOf("MONITOR C", "MONITOR + alice"), t.sentLines)
    }

    @Test
    fun onlineOfflineAndUnmonitoredNumerics() {
        register("MONITOR=100")
        c.addObserver(presenceListener)
        t.feed(":s 730 n :alice!u@h,bob!u@h")
        assertEquals(true, c.presence("alice"))
        assertEquals(true, c.presence("BOB"))
        t.feed(":s 731 n :alice!u@h")
        assertEquals(false, c.presence("alice"))
        assertEquals(true, c.presence("bob"))
        t.feed(":s 734 n :bob :monitor list is full")
        assertNull(c.presence("bob"))
        assertTrue(presenceEvents >= 3)
    }

    @Test
    fun listNumericsAreIgnored() {
        register("MONITOR=100")
        c.addObserver(presenceListener)
        val before = presenceEvents
        t.feed(":s 732 n :alice!u@h")
        t.feed(":s 733 n :end of monitor list")
        assertNull(c.presence("alice"))
        assertEquals(before, presenceEvents)
    }

    @Test
    fun awayTracksByNickAndClears() {
        register("MONITOR=100")
        c.addObserver(presenceListener)
        t.feed(":s 730 n :alice!u@h")
        t.feed(":nick!u@h AWAY :out for lunch")
        assertEquals("out for lunch", c.away("NICK"))
        t.feed(":nick!u@h AWAY")
        assertNull(c.away("nick"))
        assertTrue(presenceEvents >= 2)
    }

    @Test
    fun offlineClearsAway() {
        register("MONITOR=100")
        t.feed(":s 730 n :alice!u@h")
        t.feed(":alice!u@h AWAY :gone")
        assertEquals("gone", c.away("alice"))
        t.feed(":s 731 n :alice!u@h")
        assertEquals(false, c.presence("alice"))
        assertNull(c.away("alice"))
    }

    @Test
    fun foldMatchesRfc1459() {
        assertEquals("oak{}", ircFold("Oak[]"))
        assertEquals("a|b^", ircFold("A\\B~"))
    }

    @Test
    fun nothingSentWithoutMonitorSupport() {
        register("CHANTYPES=#")
        c.setMonitored(setOf("alice"))
        assertTrue(t.sentLines.none { it.startsWith("MONITOR") })
    }

    @Test
    fun longWatchListsChunkUnder400Bytes() {
        register("MONITOR=100")
        val nicks = (1..60).map { "nick%02d".format(it) }
        c.setMonitored(nicks.toSet())
        assertTrue(t.sentLines.size >= 2)
        for (line in t.sentLines) {
            assertTrue(line.toByteArray().size <= 400)
            assertTrue(line.startsWith("MONITOR + "))
        }
        assertFalse(c.presence("nick01") ?: false)
    }
}
