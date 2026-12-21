package com.kevinpostal.fiberirc.data.e2ee

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Peer-push intake, the watch frame, the `transport` report args and the events-socket round trip. */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eePeerPushTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    private fun types(events: List<JsonObject>) = events.map { (it["type"] as JsonPrimitive).content }

    @Test
    fun batchFrameForwardsMlsEventsInOrder() {
        val events = mlsEventsOf(
            """{"batch":[{"type":"mls_peers","v":1},{"type":"buffer_msg"},{"type":"mls_commit"}],"batchSize":3}""",
        )
        assertEquals(listOf("mls_peers", "mls_commit"), types(events))
    }

    @Test
    fun nonMlsBatchForwardsNothing() {
        assertTrue(mlsEventsOf("""{"batch":[{"type":"buffer_msg"},{"type":"stat_user"}],"batchSize":2}""").isEmpty())
        assertTrue(mlsEventsOf("""{"batch":[],"batchSize":0}""").isEmpty())
        // No "mls_ substring: skipped without parsing, even when shaped like a batch.
        assertTrue(mlsEventsOf("""{"batch":[{"type":"buffer_msg"}]}""").isEmpty())
    }

    @Test
    fun mlsPeersIsForwardedStandalone() {
        val events = mlsEventsOf("""{"type":"mls_peers","v":1,"networkId":"n","channel":"#a"}""")
        assertEquals(listOf("mls_peers"), types(events))
    }

    @Test
    fun pushReadyIsNeverForwardedButDetected() {
        val ready = """{"type":"mls_peer_push_ready","v":1}"""
        assertTrue(mlsEventsOf(ready).isEmpty())
        assertTrue(isPeerPushReady(ready))
        assertFalse(isPeerPushReady("""{"batch":[{"type":"buffer_msg"}],"batchSize":1}"""))
        // The substring elsewhere (a value, not a type) is not a ready frame.
        assertFalse(isPeerPushReady("""{"type":"buffer_msg","x":"see mls_peer_push_ready"}"""))
        assertTrue(isPeerPushReady("""{"batch":[{"type":"mls_peer_push_ready","v":1}],"batchSize":1}"""))
        assertFalse(isPeerPushReady("""{"type":"mls_peers","v":1}"""))
        assertFalse(isPeerPushReady("""{"type":"mls_commit""""))
        assertFalse(isPeerPushReady("not json"))
    }

    @Test
    fun watchPeersWritesTheExactFrame() {
        val watch = peersWatchOf(obj("""{"networkId":"net-1","channels":["#a","#b"]}"""))
        assertEquals(PeersWatch("net-1", listOf("#a", "#b")), watch)
        assertEquals(
            """{"cmd":"mls_peers_watch","v":1,"network":"net-1","channels":["#a","#b"]}""",
            watch!!.frame(),
        )
        // [] unwatches the network: still a valid (empty) watch set.
        assertEquals(
            """{"cmd":"mls_peers_watch","v":1,"network":"n","channels":[]}""",
            peersWatchOf(obj("""{"networkId":"n","channels":[]}"""))!!.frame(),
        )
        // 256 channels fit; 257 do not.
        val many = (1..256).map { "#c$it" }
        fun watchArgs(channels: List<String>) = buildJsonObject {
            put("networkId", "n")
            put("channels", JsonArray(channels.map(::JsonPrimitive)))
        }
        assertEquals(PeersWatch("n", many), peersWatchOf(watchArgs(many)))
        assertNull(peersWatchOf(watchArgs(many + "#overflow")))
    }

    @Test
    fun watchPeersRejectsABadShape() {
        assertNull(peersWatchOf(obj("""{}""")))
        assertNull(peersWatchOf(obj("""{"networkId":"","channels":[]}""")))
        assertNull(peersWatchOf(obj("""{"networkId":7,"channels":[]}""")))
        assertNull(peersWatchOf(obj("""{"networkId":"n"}""")))
        assertNull(peersWatchOf(obj("""{"networkId":"n","channels":"#a"}""")))
        assertNull(peersWatchOf(obj("""{"networkId":"n","channels":["#a",7]}""")))
        assertNull(peersWatchOf(obj("""{"networkId":"n","channels":[null]}""")))
    }

    @Test
    fun transportArgsCarryEpochOpenAndPushReady() {
        assertEquals(
            buildJsonObject { put("epoch", 3L); put("open", true); put("pushReady", true) },
            transportArgs(3, open = true, pushReady = true),
        )
        assertEquals(
            buildJsonObject { put("epoch", 1L); put("open", true); put("pushReady", false) },
            transportArgs(1, open = true, pushReady = false),
        )
        // pushReady is only ever reported with open.
        assertEquals(JsonPrimitive(false), transportArgs(1, open = false, pushReady = true)["pushReady"])
    }

    @Test
    fun transportReportIgnoresErrorReplies() = runTest {
        var calls = 0
        sendTransportReport { calls++; throw E2eeBridgeException("unknown_op", "old runtime") }
        sendTransportReport { calls++; throw E2eeBridgeException("bad_request", "no") }
        // Even an unexpected send failure never escapes a best-effort report.
        sendTransportReport { calls++; throw IllegalStateException("gone") }
        sendTransportReport { calls++ }
        assertEquals(4, calls)
    }

    @Test
    fun transportReportStillCancels() = runTest {
        try {
            sendTransportReport { throw CancellationException("gone") }
            fail("expected CancellationException")
        } catch (_: CancellationException) {
        }
    }

    // ── socket round trip ────────────────────────────────────────────────

    private data class Transport(val epoch: Long, val open: Boolean, val pushReady: Boolean)

    private lateinit var server: MockWebServer
    private val received = CopyOnWriteArrayList<String>()

    @Volatile private var serverSocket: WebSocket? = null
    private val serverListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            serverSocket = webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            received.add(text)
        }
    }

    private val opens = AtomicInteger()
    private val eventBatches = CopyOnWriteArrayList<List<JsonObject>>()
    private val transports = CopyOnWriteArrayList<Transport>()
    private val clientListener = object : E2eeEvents.Listener {
        override fun onOpen() {
            opens.incrementAndGet()
        }

        override fun onEvents(events: List<JsonObject>) {
            eventBatches.add(events)
        }

        override fun onTransport(epoch: Long, open: Boolean, pushReady: Boolean) {
            transports.add(Transport(epoch, open, pushReady))
        }

        override fun onUnauthorized() = fail("unexpected 401")
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /**
     * Real-time condition wait: the socket round trip runs on real OkHttp threads, so virtual-time `delay`
     * would burn the `runTest` timeout without yielding them any clock. `runCurrent` pumps the Main posts;
     * the [Thread.sleep] yields the background threads real time without advancing virtual time (a retry
     * backoff must never be fast-forwarded into a reconnect storm).
     */
    private fun TestScope.awaitTrue(desc: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        do {
            testScheduler.runCurrent()
            if (check()) {
                testScheduler.runCurrent()
                return
            }
            Thread.sleep(20)
        } while (System.currentTimeMillis() < deadline)
        fail("timed out waiting for $desc")
    }

    @Test
    fun socketLifecycleReportsTransportAndCarriesWatchFrames() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val events = E2eeEvents(OkHttpClient(), server.url("/").toString().trimEnd('/'), { "d1" }, clientListener)
        try {
            server.enqueue(MockResponse().withWebSocketUpgrade(serverListener))
            events.start()
            awaitTrue("server accept") { serverSocket != null }
            awaitTrue("open report") { transports.contains(Transport(1, true, false)) }
            assertEquals(1, opens.get())

            serverSocket!!.send("""{"type":"mls_peer_push_ready","v":1}""")
            awaitTrue("ready report") { transports.contains(Transport(1, true, true)) }
            testScheduler.runCurrent()
            assertTrue("ready is never forwarded", eventBatches.isEmpty())
            assertTrue(events.transportPushReady)

            serverSocket!!.send(
                """{"batch":[{"type":"mls_peers","v":1},{"type":"mls_commit"},{"type":"buffer_msg"}],"batchSize":3}""",
            )
            awaitTrue("batch forwarded") { eventBatches.isNotEmpty() }
            assertEquals(listOf("mls_peers", "mls_commit"), types(eventBatches.single()))

            // A non-MLS batch forwards nothing: a marker event behind it proves it was processed.
            serverSocket!!.send("""{"batch":[{"type":"buffer_msg","x":1}],"batchSize":1}""")
            serverSocket!!.send("""{"type":"mls_link"}""")
            awaitTrue("marker applied") { eventBatches.size == 2 }
            assertEquals(listOf("mls_link"), types(eventBatches[1]))

            val frame = PeersWatch("net-1", listOf("#a", "#b")).frame()
            assertTrue(events.send(frame))
            awaitTrue("watch frame on the wire") { received.contains(frame) }

            serverSocket!!.close(1000, null)
            awaitTrue("close report") { transports.contains(Transport(1, false, false)) }
            events.stop()
            assertFalse(events.send(frame))

            // A new socket never reuses its epoch.
            received.clear()
            server.enqueue(MockResponse().withWebSocketUpgrade(serverListener))
            events.start()
            awaitTrue("second open report") { transports.contains(Transport(2, true, false)) }
            assertEquals(2, opens.get())
            assertTrue(events.send(frame))
            awaitTrue("watch frame on the second socket") { received.contains(frame) }
        } finally {
            events.dispose()
            // Let the close handshake reach the server before it shuts down.
            serverSocket?.close(1000, null)
            Thread.sleep(500)
            Dispatchers.resetMain()
        }
    }
}
