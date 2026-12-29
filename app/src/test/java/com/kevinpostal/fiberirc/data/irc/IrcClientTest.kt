package com.kevinpostal.fiberirc.data.irc

import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.prefs.wireRows
import com.kevinpostal.fiberirc.ui.shell.PersonCardPeerScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.time.Duration
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synchronous in-memory transport: records sent lines, `feed` injects a received line. */
private class FakeTransport : IrcTransport {
    private val channel = Channel<ConnectionEvent>(Channel.UNLIMITED)
    override val events: Flow<ConnectionEvent> = channel.receiveAsFlow()
    val sentLines = ArrayList<String>()
    var connected = false
        private set

    override fun connect(host: String, port: Int, tls: Boolean) {
        connected = true
    }

    fun simulateConnected() {
        channel.trySend(ConnectionEvent.Connected)
    }

    override fun send(line: String) {
        sentLines.add(line)
    }

    override fun disconnect() {
        connected = false
        channel.trySend(ConnectionEvent.Disconnected(null))
    }

    fun feed(line: String) {
        channel.trySend(ConnectionEvent.Line(line))
    }

    fun clearSent() = sentLines.clear()
}

/** Scriptable reachability: `set` flips the path and reports it like the real monitor would. */
private class FakePathMonitor : PathMonitoring {
    override var isSatisfied = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
    fun set(satisfied: Boolean) {
        isSatisfied = satisfied
        onChange?.invoke(satisfied)
    }
}

private class FakeForegroundMonitor : AppForegroundMonitoring {
    override var isForeground = true
    override var isActive = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() {}
    override fun cancel() {}
    fun set(foreground: Boolean) {
        isForeground = foreground
        isActive = foreground
        onChange?.invoke(foreground)
    }
}

/** Ports the protocol cases of `FiberIRCTests/IRCClientTests.swift`. */
@OptIn(ExperimentalCoroutinesApi::class)
class IrcClientTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private var settings = ConnectionSettings(nick = "n", realName = "", autoJoinChannels = "#ircfiber")
    private var t = FakeTransport()
    private val pm = FakePathMonitor()
    private val fg = FakeForegroundMonitor()
    // FakeTransport protocol tests run without encryption, explicitly.
    private var c = IrcClient(settings, t, pm, fg, dispatcher, encryption = IrcEncryptionConfig.Plaintext)

    /** A fresh client and transport (the iOS tests rebuild `c` after changing `settings`). */
    private fun rebuild(clock: () -> java.time.Instant = java.time.Instant::now, change: (ConnectionSettings) -> ConnectionSettings = { it }) {
        c.dispose()
        settings = change(settings)
        t = FakeTransport()
        c = IrcClient(settings, t, pm, fg, dispatcher, clock, IrcEncryptionConfig.Plaintext)
    }

    @After
    fun tearDown() {
        c.dispose()
    }

    private fun connectAndOpen() {
        c.connect()
        assertTrue(t.connected)
        t.simulateConnected()
    }

    private fun advance(ms: Long) {
        dispatcher.scheduler.advanceTimeBy(ms)
        dispatcher.scheduler.runCurrent()
    }

    private fun serverBufferHas(fragment: String) = c.serverBuffer.lines.any { it.text.contains(fragment) }

    @Test
    fun monitorListAndStatusOnlyReportRequestedReplies() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":s 005 n MONITOR=5 :Supported")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        t.feed(":s 730 n :alice!u@h")
        assertFalse(b.lines.any { "Online: alice" in it.text })
        c.sendInput("/monitor L", b)
        t.feed(":s 732 n :alice,bob")
        t.feed(":s 733 n :End of MONITOR list")
        assertTrue(b.lines.any { "MONITOR: alice,bob" in it.text })
        c.sendInput("/monitor S", b)
        t.feed(":s 730 n :alice!u@h")
        assertTrue(b.lines.any { "Online: alice" in it.text })
        advance(11_000)
        t.feed(":s 731 n :bob")
        assertFalse(b.lines.any { "Offline: bob" in it.text })
    }

    @Test
    fun saslRegistration() {
        rebuild { it.copy(saslAccount = "a", saslPassword = "p") }
        connectAndOpen()
        assertEquals(listOf("CAP LS 302", "NICK n", "USER n 0 * n"), t.sentLines)
        assertEquals(IrcState.REGISTERING, c.state)
        t.clearSent()

        t.feed(":s CAP * LS :sasl server-time foo")
        assertEquals(listOf("CAP REQ :sasl server-time"), t.sentLines)
        t.clearSent()

        t.feed(":s CAP n ACK :sasl server-time")
        assertEquals(listOf("AUTHENTICATE PLAIN"), t.sentLines)
        t.clearSent()

        t.feed("AUTHENTICATE +")
        val expected = Base64.getEncoder().encodeToString(byteArrayOf('a'.code.toByte(), 0, 'a'.code.toByte(), 0, 'p'.code.toByte()))
        assertEquals(listOf("AUTHENTICATE $expected"), t.sentLines)
        t.clearSent()

        t.feed(":s 903 n :ok")
        assertEquals(listOf("CAP END"), t.sentLines)
        t.clearSent()

        t.feed(":s 001 n :hi")
        assertEquals(IrcState.CONNECTED, c.state)
        assertEquals("n", c.nick)
        assertEquals(listOf("JOIN #ircfiber"), t.sentLines)
        assertNotNull(c.buffer("#IRCFIBER"))
    }

    @Test
    fun saslPayloadSplitsIn400CharChunksWithTrailingPlusOnExactMultiple() {
        // 300 bytes of payload → exactly 400 base64 characters.
        val account = "x".repeat(99)
        val password = "y".repeat(300 - 2 * 99 - 2)
        rebuild { it.copy(saslAccount = account, saslPassword = password) }
        connectAndOpen()
        t.feed(":s CAP * LS :sasl")
        t.feed(":s CAP n ACK :sasl")
        t.clearSent()
        t.feed("AUTHENTICATE +")
        assertEquals(2, t.sentLines.size)
        assertEquals(400, t.sentLines[0].removePrefix("AUTHENTICATE ").length)
        assertEquals("AUTHENTICATE +", t.sentLines[1])
    }

    @Test
    fun saslFailureStillEndsCapNegotiation() {
        rebuild { it.copy(saslAccount = "a", saslPassword = "p") }
        connectAndOpen()
        t.clearSent()
        t.feed(":s 904 n :SASL authentication failed")
        assertEquals(listOf("CAP END"), t.sentLines)
        assertTrue(serverBufferHas("SASL failed: SASL authentication failed"))
    }

    @Test
    fun noSaslGoesStraightToCapEnd() {
        connectAndOpen()
        t.clearSent()
        t.feed(":s CAP * LS :sasl server-time echo-message")
        assertEquals(listOf("CAP REQ :server-time echo-message"), t.sentLines)
        t.clearSent()
        t.feed(":s CAP n ACK :server-time echo-message")
        assertEquals(listOf("CAP END"), t.sentLines)
    }

    @Test
    fun capReqKeepsWantedOrderAndNakEndsNegotiation() {
        connectAndOpen()
        t.clearSent()
        t.feed(":s CAP * LS :standard-replies batch draft/chathistory labeled-response message-tags server-time")
        assertEquals(listOf("CAP REQ :server-time message-tags batch standard-replies"), t.sentLines)
        t.clearSent()
        t.feed(":s CAP n NAK :server-time message-tags batch standard-replies")
        assertEquals(listOf("CAP END"), t.sentLines)
    }

    @Test
    fun multilineCapLs() {
        connectAndOpen()
        t.clearSent()
        t.feed(":s CAP * LS * :sasl=PLAIN server-time")
        assertEquals(emptyList<String>(), t.sentLines)
        t.feed(":s CAP * LS :multi-prefix")
        assertEquals(listOf("CAP REQ :server-time multi-prefix"), t.sentLines)
    }

    @Test
    fun nickInUseDuringRegistrationRetriesThreeTimesThenGivesUp() {
        connectAndOpen()
        t.clearSent()
        t.feed(":s 433 * n :Nickname is already in use.")
        assertEquals(listOf("NICK n_"), t.sentLines)
        t.feed(":s 433 * n_ :Nickname is already in use.")
        t.feed(":s 432 * n__ :Erroneous nickname")
        assertEquals(listOf("NICK n_", "NICK n__", "NICK n___"), t.sentLines)
        t.feed(":s 433 * n___ :Nickname is already in use.")
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(serverBufferHas("Reconnecting in"))
    }

    @Test
    fun pingPong() {
        connectAndOpen()
        t.clearSent()
        t.feed("PING :x")
        assertEquals(listOf("PONG x"), t.sentLines)
    }

    @Test
    fun idleLinkIsPingedAt60sAndDroppedAt150s() {
        var now = java.time.Instant.parse("2026-09-27T10:00:00Z")
        rebuild(clock = { now })
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.clearSent()
        now = now.plusSeconds(60)
        advance(10_000)
        assertEquals(listOf("PING fiberirc"), t.sentLines)
        now = now.plusSeconds(90)
        advance(10_000)
        assertTrue(serverBufferHas("Connection timed out"))
        assertEquals(IrcState.DISCONNECTED, c.state)
    }

    @Test
    fun personCardEvidenceDoesNotSurviveSameNickReplacement() {
        rebuild { it.copy(networkId = "net", viaBouncer = true) }
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed(":s 353 n = #c :n!u@h")
        t.feed(":s 366 n #c :End of /NAMES list.")
        t.feed(":s PONG s :fiberirc-sync")
        c.upstreamConnected = true
        c.connectionEpoch = 123L
        val b = c.buffer("#c")!!
        b.whoComplete = true

        t.feed(":Ada!u@peer.example JOIN #c")
        val original = b.member("Ada")!!
        val scope = PersonCardPeerScope(c, b, original)
        assertTrue(scope.isCurrent())

        t.feed(":Ada!u@peer.example PART #c :bye")
        assertFalse(scope.isCurrent())

        t.feed(":Ada!u@peer.example JOIN #c")
        val replacement = b.member("Ada")!!
        assertEquals(original, replacement)
        assertFalse(scope.isCurrent())
        assertTrue(PersonCardPeerScope(c, b, replacement).isCurrent())
    }

    @Test
    fun bouncerAttachSendsPassAndNeverJoins() {
        rebuild { it.copy(serverPassword = "n@android-abc/irc-fiber:deadbeef", viaBouncer = true) }
        connectAndOpen()
        assertEquals(listOf("CAP LS 302", "PASS n@android-abc/irc-fiber:deadbeef", "NICK n", "USER n 0 * n"), t.sentLines)
        t.clearSent()
        t.feed(":s 001 n :hi")
        assertEquals(listOf("PING fiberirc-sync"), t.sentLines) // engine session owns membership: no JOIN
        t.feed(":n!u@h NICK Zodiac")
        assertEquals("Zodiac", c.nick)
        t.feed("@time=2026-09-27T10:00:00.000Z :Zodiac!u@h JOIN #support")
        val b = c.buffer("#support")!!
        assertTrue(b.joined)
        // Reattach after a drop must not JOIN either.
        t.disconnect(); t.clearSent()
        c.connect(); t.simulateConnected(); t.feed(":s 001 Zodiac :hi")
        assertFalse(t.sentLines.any { it.startsWith("JOIN") })
    }

    private fun useBouncer() = rebuild {
        it.copy(nick = "Zodiac", serverPassword = "n@android-abc/supernets:deadbeef", viaBouncer = true)
    }

    /** Mirrors bnc `dumpChannels`: JOIN → 332 → 353 → 366 on every attach. */
    private fun feedAttachBurst(topic: String = "SUPERBOWL") {
        t.feed(":Zodiac!u@h JOIN #superbowl")
        t.feed(":s 332 Zodiac #superbowl :$topic")
        t.feed(":s 353 Zodiac = #superbowl :Zodiac @lulzy")
        t.feed(":s 366 Zodiac #superbowl :End of /NAMES list.")
    }

    @Test
    fun bouncerReattachResumesSilently() {
        useBouncer()
        connectAndOpen()
        t.feed(":s 001 Zodiac :hi")
        feedAttachBurst()
        val b = c.buffer("#superbowl")!!
        fun count(prefix: String) = b.lines.count { it.text.startsWith(prefix) }
        assertEquals(0, count("You joined"))
        assertEquals(1, count("Topic: SUPERBOWL"))
        assertTrue(b.joined)
        assertEquals(2, b.members.size)
        assertEquals("lulzy", b.members.first().nick)

        t.disconnect()
        c.connect(); t.simulateConnected(); t.feed(":s 001 Zodiac :hi")
        feedAttachBurst()
        assertEquals(0, count("You joined"))
        assertEquals(1, count("Topic:"))

        t.disconnect()
        c.connect(); t.simulateConnected(); t.feed(":s 001 Zodiac :hi")
        feedAttachBurst(topic = "NEW")
        assertEquals(1, count("Topic: NEW"))
        assertEquals(0, count("You joined"))
    }

    @Test
    fun bouncerAnnouncesUserJoinAndRejoinAfterPart() {
        useBouncer()
        connectAndOpen()
        t.feed(":s 001 Zodiac :hi")
        c.joinChannel("#new")
        t.feed(":Zodiac!u@h JOIN #new")
        val b = c.buffer("#new")!!
        assertEquals(1, b.lines.count { it.text == "You joined #new" })
        t.feed(":Zodiac!u@h PART #new :bye")
        t.feed(":Zodiac!u@h JOIN #new")
        assertEquals(2, b.lines.count { it.text == "You joined #new" })
    }

    @Test
    fun joinRefusalBlocksAutomaticReturnUntilManualRejoin() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        c.joinChannel("#c")
        val channel = c.buffer("#c")!!
        t.feed(":s 473 n #c :Cannot join channel (+i)")
        assertEquals("473", c.lastJoinRefusal(channel))
        assertFalse(c.canAutoJoin("#C"))
        c.joinChannel("#c")
        assertNull(c.lastJoinRefusal(channel))
        assertFalse(c.canAutoJoin("#c"))
        t.feed(":n!u@h JOIN #c")
        c.partBuffer(channel)
        assertFalse(c.canAutoJoin("#c"))
    }

    @Test
    fun serviceReviewNeverCrossesChannelsOrReplaysAndUsesObservedActor() = runBlocking {
        rebuild { it.copy(networkId = "net", viaBouncer = true) }
        connectAndOpen()
        t.feed(":s 001 n :hi")
        c.upstreamConnected = true
        c.connectionEpoch = 123L
        val services = NetworkServices("anope", "services.example", mapOf("chanserv" to ServicePin("ChanServ", "cs", "services.example")))
        c.services = services
        val received = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val row = fields("id" to "net", "connected" to true, "connectedAtMs" to 123,
                        "connectionEpoch" to "opaque", "servicesAccountState" to "account", "servicesAccount" to "actor",
                        "services" to Json.encodeToJsonElement(NetworkServices.serializer(), services))
                    webSocket.send(fields("type" to "sync", "networks" to JsonArray(listOf(row))).toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val request = Json.parseToJsonElement(text).jsonObject
                    received.add(request)
                    webSocket.send(fields("type" to "services_result", "network" to "net", "connectionEpoch" to "opaque",
                        "requestId" to request.str("requestId"), "action" to request.str("action"), "status" to "confirmed",
                        "revision" to "v1", "data" to fields("kind" to "channel", "channel" to "#one"),
                        "capabilities" to fields("channelUp" to fields("state" to "service_checked"))).toString())
                }
            }))
            val api = SiteApi(OkHttpClient(), server.url("/").toString())
            ServiceSession(api, c).use { session ->
                val params = fields("channel" to "#one")
                val view = session.read(Inquiry.channelInfo, params)
                assertTrue(runCatching { session.submit(view, Change.channelUp, fields("channel" to "#two")) }.exceptionOrNull() is ServiceFailure)
                session.submit(view, Change.channelUp, params)
                assertTrue(runCatching { session.submit(view, Change.channelUp, params) }.exceptionOrNull() is ServiceFailure)
                val sent = received.single { it.str("action") == "channelUp" }
                assertEquals("actor", sent.str("expectedActorAccount"))
                assertEquals("opaque", sent.str("expectedConnectionEpoch"))
                assertEquals("v1", sent.str("expectedRevision"))
                val next = session.read(Inquiry.channelInfo, params)
                c.connectionEpoch++
                assertTrue(runCatching { session.submit(next, Change.channelUp, params) }.exceptionOrNull() is ServiceFailure)
                assertEquals(1, received.count { it.str("action") == "channelUp" })
            }
        }
    }

    @Test
    fun rejectedBouncerPasswordStopsReconnectAndNotifies() {
        var rejections = 0
        rebuild { it.copy(serverPassword = "gone@android-abc/irc-fiber:deadbeef", viaBouncer = true) }
        c.addObserver(object : IrcClientListener {
            override fun onCredentialsRejected(client: IrcClient) {
                rejections++
            }
        })
        connectAndOpen()
        t.feed(":bnc.ircfiber.com 464 n :Invalid username or bouncer password")
        t.feed("ERROR :Closing link: Invalid password")
        t.disconnect()
        assertEquals(1, rejections)
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(serverBufferHas("Reconnecting"))
        fg.set(false); fg.set(true)
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(t.connected)
    }

    @Test
    fun markReadFromServerRecomputesUnreadAndOnlyAdvances() {
        rebuild { it.copy(serverPassword = "n@android-abc/irc-fiber:deadbeef", viaBouncer = true) }
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed("@time=2026-09-27T10:00:00.000Z :a!u@h PRIVMSG #c :one")
        t.feed("@time=2026-09-27T10:00:01.000Z :a!u@h PRIVMSG #c :two")
        t.feed("@time=2026-09-27T10:00:02.000Z :a!u@h PRIVMSG #c :three")
        val b = c.buffer("#c")!!
        t.feed(":bnc MARKREAD #c timestamp=2026-09-27T10:00:01.000Z")
        assertEquals(1, b.unreadCount)
        assertEquals(IrcMessage.parseTime("2026-09-27T10:00:01.000Z"), b.readMarker)
        t.feed(":bnc MARKREAD #c timestamp=2026-09-27T09:00:00.000Z")
        assertEquals(1, b.unreadCount)
        t.feed(":bnc MARKREAD #nope timestamp=2026-09-27T10:00:01.000Z")
        assertNull(c.buffer("#nope"))
    }

    private fun bouncerWithReadMarker() {
        rebuild { it.copy(serverPassword = "n@android-abc/irc-fiber:deadbeef", viaBouncer = true) }
        connectAndOpen()
        t.feed(":s CAP * LS :server-time draft/read-marker")
        assertEquals("CAP REQ :server-time draft/read-marker", t.sentLines.last())
        t.feed(":s CAP n ACK :server-time draft/read-marker")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed("@time=2026-09-27T10:00:02.500Z :a!u@h PRIVMSG #c :three")
    }

    @Test
    fun onlyForegroundTailAcknowledgesLiveRows() {
        bouncerWithReadMarker()
        val b = c.buffer("#c")!!
        c.isAppActive = { true }
        b.onScreen = true
        b.searching = true
        val start = b.unreadCount
        t.feed("@time=2026-09-27T10:00:03.000Z :a!u@h PRIVMSG #c :reading history")
        assertEquals(start + 1, b.unreadCount)
        b.searching = false
        b.foregroundTail = true
        t.feed("@time=2026-09-27T10:00:04.000Z :a!u@h PRIVMSG #c :foreground")
        assertEquals(0, b.unreadCount)
        c.isAppActive = { false }
        t.feed("@time=2026-09-27T10:00:05.000Z :a!u@h PRIVMSG #c :paused")
        assertEquals(1, b.unreadCount)
        b.onScreen = false
        c.isAppActive = { true }
        t.feed("@time=2026-09-27T10:00:06.000Z :a!u@h PRIVMSG #c :elsewhere")
        assertEquals(2, b.unreadCount)
    }
    @Test
    fun markReadSendsMarkreadAfterTwoSecondDebounce() {
        bouncerWithReadMarker()
        val b = c.buffer("#c")!!
        b.unreadCount = 1
        t.clearSent()
        c.markRead(b)
        assertEquals(0, b.unreadCount)
        assertEquals(emptyList<String>(), t.sentLines) // coalesced, not sent synchronously
        advance(1_999)
        assertEquals(emptyList<String>(), t.sentLines)
        advance(1)
        assertEquals(listOf("MARKREAD #c timestamp=2026-09-27T10:00:02.500Z"), t.sentLines)
    }

    @Test
    fun explicitRenameStillRequiresOperatorButNotMenuAdvertisement() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        t.clearSent()
        c.sendInput("/rename #c #other", b)
        assertTrue(t.sentLines.isEmpty())
        t.feed(":s 353 n = #c :@n!u@h")
        t.feed(":s 366 n #c :End of /NAMES list.")
        t.clearSent()
        assertFalse(c.renameChannel("#c", "#other", ""))
        c.sendInput("/rename #c #c", b)
        c.sendInput("/rename #c #other new name", b)
        assertEquals(listOf("RENAME #c #other :new name"), t.sentLines)
    }

    @Test
    fun batchedTailDoesNotAcknowledgeBeforeRendering() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        b.onScreen = true
        b.foregroundTail = true
        b.deferReadUntilRendered = true
        t.feed(":ada!u@h PRIVMSG #c :new")
        assertEquals(1, b.unreadCount)
        c.markRead(b)
        assertEquals(0, b.unreadCount)
        b.onScreen = false
        assertFalse(b.deferReadUntilRendered)
    }

    @Test
    fun unknownIrcVerbsUseTheGuardedRawPath() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        c.upstreamConnected = true
        val query = c.queryBuffer("Ada")
        t.clearSent()
        c.sendInput("/WHO Ada", query)
        c.sendInput("/not-a-verb Ada", query)
        c.sendInput("/SQUERY NickServ :IDENTIFY password", query)
        assertEquals(listOf("WHO Ada"), t.sentLines)
        assertTrue(query.lines.any { it.kind == IrcLineKind.ERROR && it.text.contains("Unknown command") })
    }

    @Test
    fun privateServiceCommandsNeedAnApprovedDestinationAndNeverBecomeHistory() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        c.upstreamConnected = true
        val query = c.queryBuffer("MemoServ")
        t.clearSent()
        val content = "SEND Ada draft"
        assertNotNull(c.sendPrivateService(query.name, content))
        assertTrue(t.sentLines.isEmpty())
        c.services = NetworkServices("atheme", "services.example", mapOf(
            "memoserv" to ServicePin("MemoServ", "ms", "visible.example")))
        assertNotNull(c.sendPrivateService(query.name, "SENDGROUP !group draft"))
        assertNotNull(c.sendPrivateService(query.name, "SENDOPS #c draft"))
        assertNotNull(c.sendPrivateService(query.name, "SEND !group draft"))
        assertNotNull(c.sendPrivateService("MemoServ@other.example", content))
        assertNotNull(c.sendPrivateService(query.name, "$content\nWHOIS Ada"))
        assertNotNull(c.sendPrivateService(query.name, content + "x".repeat(510)))
        assertTrue(t.sentLines.isEmpty())
        c.sendInput(content, query)
        assertEquals(listOf("PRIVMSG MemoServ@services.example :$content"), t.sentLines)
        assertTrue(query.lines.none { it.text.contains(content) })
        t.feed(":n!u@h PRIVMSG MemoServ :$content")
        t.feed(":MemoServ!ms@visible.example NOTICE n :Memo delivered")
        assertEquals(listOf("Memo delivered"), query.lines.map { it.text })
    }

    @Test
    fun offlineReadsAndEligiblePlaintextWaitForTheAttachBarrier() {
        bouncerWithReadMarker()
        c.upstreamConnected = true
        val b = c.buffer("#c")!!
        t.disconnect()
        c.markRead(b)
        assertFalse(c.queueOffline(b, "/ns identify secret"))
        assertTrue(c.queueOffline(b, "hello again"))
        advance(2_000)
        c.connect(); t.simulateConnected()
        t.feed(":s CAP n ACK :server-time draft/read-marker")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.clearSent()
        t.feed(":s PONG s :fiberirc-sync")
        assertEquals(listOf("MARKREAD #c timestamp=2026-09-27T10:00:02.500Z", "PRIVMSG #c :hello again"), t.sentLines)
        assertEquals(1, b.lines.count { it.text == "hello again" })
        assertTrue(b.lines.none { it.send != null })
    }

    @Test
    fun labeledRejectionAllowsOneRetryAndAnUncertainWriteDoesNot() {
        connectAndOpen()
        t.feed(":s CAP n ACK :message-tags echo-message labeled-response")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        c.sendInput("hello", b)
        val label = t.sentLines.last().substringBefore(' ')
        t.feed("$label :s 404 n #c :Cannot send to channel")
        val failed = b.lines.last()
        assertTrue(failed.send is IrcSendState.Failed)
        assertTrue(c.retryOwnSend(failed, b))
        assertFalse(c.retryOwnSend(failed, b))
        advance(30_000)
        val uncertain = b.lines.last { it.text == "hello" }
        assertTrue(uncertain.send is IrcSendState.Uncertain)
        assertFalse(c.retryOwnSend(uncertain, b))
        c.discardOwnSend(uncertain, b)
        assertTrue(b.lines.none { it.text == "hello" })
    }

    @Test
    fun rejoinNeverSendsTheKeyAsAPartReason() {
        connectAndOpen(); t.feed(":s 001 n :hi"); t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        t.clearSent()
        c.sendInput("/hop private-key", b)
        assertEquals(listOf("PART #c Rejoining", "JOIN #c private-key"), t.sentLines)
    }
    @Test
    fun markReadSkipsServerBuffer() {
        bouncerWithReadMarker()
        c.buffer("#c")!!.unreadCount = 1
        t.clearSent()
        for (buf in c.buffers) c.markRead(buf)
        c.flushMarkRead()
        assertEquals(listOf("MARKREAD #c timestamp=2026-09-27T10:00:02.500Z"), t.sentLines)
    }

    @Test
    fun markReadStaysLocalWithoutCap() {
        rebuild { it.copy(serverPassword = "n@android-abc/irc-fiber:deadbeef", viaBouncer = true) }
        connectAndOpen()
        t.feed(":s CAP * LS :server-time")
        t.feed(":s CAP n ACK :server-time")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed("@time=2026-09-27T10:00:02.000Z :a!u@h PRIVMSG #c :x")
        val b = c.buffer("#c")!!
        b.unreadCount = 1
        t.clearSent()
        c.markRead(b)
        c.flushMarkRead()
        assertEquals(0, b.unreadCount)
        assertEquals(emptyList<String>(), t.sentLines)
    }

    @Test
    fun clientTagFeatureGating() {
        connectAndOpen()
        t.feed(":s CAP * LS :message-tags draft/message-redaction")
        t.feed(":s CAP n ACK :message-tags draft/message-redaction")
        // Unknown upstream: reply/typing allowed, edit not.
        assertEquals(ClientTagFeatures(reply = true, typing = true, edit = false, redact = true, react = true), c.clientTagFeatures)
        c.upstreamCaps = setOf("message-tags", "draft/edit-message")
        assertEquals(ClientTagFeatures(reply = true, typing = true, edit = true, redact = true, react = true), c.clientTagFeatures)
        c.upstreamCaps = emptySet()
        assertEquals(ClientTagFeatures(reply = false, typing = false, edit = false, redact = true), c.clientTagFeatures)
        c.upstreamCaps = null
        t.feed(":s 005 n CLIENTTAGDENY=typing :are supported")
        assertEquals(ClientTagFeatures(reply = true, typing = false, edit = false, redact = true, react = true), c.clientTagFeatures)
        t.feed(":s 005 n CLIENTTAGDENY=*,-reply :are supported")
        assertEquals(ClientTagFeatures(reply = true, typing = false, edit = false, redact = true), c.clientTagFeatures)
    }

    @Test
    fun clientTagsNeedMessageTagsAcked() {
        connectAndOpen()
        t.feed(":s CAP * LS :server-time")
        t.feed(":s CAP n ACK :server-time")
        c.upstreamCaps = setOf("message-tags", "draft/edit-message")
        assertEquals(ClientTagFeatures(reply = false, typing = false, edit = false, redact = false), c.clientTagFeatures)
    }

    @Test
    fun userQuitSendsQuitAndNoReconnect() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.clearSent()
        c.sendInput("/quit bye", c.serverBuffer)
        assertEquals(listOf("QUIT bye"), t.sentLines)
        assertEquals(IrcState.CONNECTED, c.state)
        t.feed("ERROR :Closing link: (Quit: bye)")
        t.disconnect()
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(serverBufferHas("Reconnecting"))
    }

    private fun connectRegisteredAndForeground() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.clearSent()
        c.resumeProbeTimeout = Duration.ofMillis(100)
        fg.set(true)
    }

    @Test
    fun foregroundProbeKeepsLiveLink() {
        connectRegisteredAndForeground()
        assertEquals(listOf("PING fiberirc-resume"), t.sentLines)
        t.feed(":s PONG s :fiberirc-resume")
        advance(300)
        assertEquals(IrcState.CONNECTED, c.state)
        assertTrue(t.connected)
        assertFalse(serverBufferHas("No reply from the server"))
    }

    @Test
    fun foregroundProbeTimeoutReconnectsImmediately() {
        connectRegisteredAndForeground()
        advance(100)
        assertTrue(serverBufferHas("No reply from the server after returning to the app — reconnecting"))
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
        assertFalse(serverBufferHas("Reconnecting in"))
    }

    @Test
    fun dropRightAfterForegroundReconnectsWithoutBackoff() {
        connectRegisteredAndForeground()
        t.disconnect()
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
        assertFalse(serverBufferHas("Reconnecting in"))
    }

    @Test
    fun backgroundCancelsPendingProbe() {
        connectRegisteredAndForeground()
        fg.set(false)
        advance(300)
        assertEquals(IrcState.CONNECTED, c.state)
        assertFalse(serverBufferHas("No reply from the server"))
    }

    @Test
    fun dropWithoutNetworkWaitsForPath() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        pm.isSatisfied = false
        t.disconnect()
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(t.connected)
        assertTrue(serverBufferHas("Waiting for network…"))
        assertFalse(serverBufferHas("Reconnecting in"))
    }

    @Test
    fun pathRestoredReconnectsImmediately() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        pm.isSatisfied = false
        t.disconnect()
        pm.set(true)
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
        assertTrue(serverBufferHas("Network available — reconnecting…"))
    }

    @Test
    fun pathLossCancelsPendingBackoffAndBackoffReconnects() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.disconnect()
        assertTrue(serverBufferHas("Reconnecting in"))
        pm.set(false)
        assertTrue(serverBufferHas("Waiting for network…"))
        advance(10_000)
        assertFalse(t.connected) // the cancelled backoff never fires
        pm.set(true)
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
    }

    @Test
    fun backoffReconnectsAfterJitteredDelay() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.disconnect()
        assertFalse(t.connected)
        advance(1_599) // 2 s × 0.8 minimum jitter
        assertFalse(t.connected)
        advance(1_000) // 2 s × 1.2 maximum jitter
        assertTrue(t.connected)
        assertEquals(IrcState.CONNECTING, c.state)
    }

    private fun exhaustReconnects() {
        c.connect()
        repeat(10) {
            t.disconnect()
            advance(36_001) // Beyond the largest jittered backoff, without wall-clock sleeps.
            assertEquals(IrcState.CONNECTING, c.state)
        }
        t.disconnect()
        advance(60_000)
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(t.connected)
    }

    @Test
    fun foregroundRestartsExhaustedAutomaticReconnects() {
        exhaustReconnects()
        fg.set(false)
        fg.set(true)
        assertEquals(IrcState.CONNECTING, c.state)
        t.disconnect()
        advance(2_401)
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
    }

    @Test
    fun restoredNetworkRestartsExhaustedAutomaticReconnects() {
        exhaustReconnects()
        pm.set(false)
        pm.set(true)
        assertEquals(IrcState.CONNECTING, c.state)
        assertTrue(t.connected)
    }

    @Test
    fun explicitDisconnectAfterExhaustionStillPreventsAutomaticReconnect() {
        exhaustReconnects()
        c.disconnect()
        fg.set(false)
        fg.set(true)
        pm.set(false)
        pm.set(true)
        advance(60_000)
        assertEquals(IrcState.DISCONNECTED, c.state)
        assertFalse(t.connected)
    }

    /** Bouncer client with `batch` acked, registered, in `#c`, attach replay synced. */
    private fun connectBouncerWithBatch() {
        rebuild { it.copy(viaBouncer = true) }
        connectAndOpen()
        t.feed(":s CAP * LS :server-time message-tags echo-message batch")
        t.feed(":s CAP n ACK :server-time message-tags echo-message batch")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed(":s PONG s :fiberirc-sync")
    }

    private class HistorySpy : IrcClientListener {
        var appends = 0
        var synced = 0
        val history = ArrayList<Pair<String, Int>>()
        override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
            appends++
        }

        override fun onAttachReplayFinished(client: IrcClient) {
            synced++
        }

        override fun onHistoryLoaded(client: IrcClient, buffer: IrcBuffer, added: Int) {
            history.add(buffer.name to added)
        }
    }

    @Test
    fun restoredAgentBotHintsRespectTheActualBufferAndOriginalMessage() {
        connectBouncerWithBatch()
        t.feed(":bot!u@h PRIVMSG #c :live")
        val buffer = c.buffer("#c")!!
        buffer.onScreen = true
        val page = buildJsonArray {
            for (id in listOf("original", "edited", "foreign", "conflict")) addJsonObject {
                put("t", 1000); put("n", "bot"); put("c", "PRIVMSG"); put("x", "run")
                put("m", id); put("a", "AgentBot"); put("ar", "184/done")
                if (id == "edited") put("edited", true)
                if (id == "foreign") put("target", "#other")
                if (id == "conflict") putJsonObject("tags") { put("account", "someone") }
            }
        }
        c.mergeRetained(buffer, requireNotNull(wireRows(page.toString(), "#c")))
        assertEquals(AgentHint("#c", "AgentBot", "184/done"), buffer.lineByMsgid("original")?.receipt)
        for (id in listOf("edited", "foreign", "conflict")) {
            val line = requireNotNull(buffer.lineByMsgid(id))
            assertEquals("run", line.text)
            assertNull(line.receipt)
        }
    }

    @Test
    fun agentBotReceiptsSurviveHistoryAndBecomePlainOnEdit() {
        connectBouncerWithBatch()
        t.feed("@time=2026-09-27T10:00:00.000Z;msgid=live;account=AgentBot;+ircfiber.com/run=184/done :bot!u@h PRIVMSG #c :done")
        val buffer = c.buffer("#c")!!
        assertEquals(AgentHint("#c", "AgentBot", "184/done"), buffer.lineByMsgid("live")?.receipt)
        assertTrue(c.requestOlderHistory(buffer))
        t.feed(":s BATCH +history chathistory #c")
        t.feed("@batch=history;time=2026-09-26T09:00:00.000Z;msgid=old;account=AgentBot;+ircfiber.com/run=184/started :bot!u@h PRIVMSG #c :started")
        t.feed(":s BATCH -history")
        assertEquals(AgentHint("#c", "AgentBot", "184/started"), buffer.lineByMsgid("old")?.receipt)
        t.feed("@msgid=edit;+draft/edit=old;account=AgentBot;+ircfiber.com/run=184/started :bot!u@h PRIVMSG #c :edited")
        assertEquals("edited", buffer.lineByMsgid("old")?.text)
        assertNull(buffer.lineByMsgid("old")?.receipt)
    }

    @Test
    fun scrollbackBeforeOldestInsertsOlderRowsSilently() {
        connectBouncerWithBatch()
        t.feed("@time=2026-09-27T10:00:00.000Z;msgid=m3 :a!u@h PRIVMSG #c :newest")
        t.clearSent()
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        assertTrue(c.requestOlderHistory(b))
        assertEquals(listOf("CHATHISTORY BEFORE #c timestamp=2026-09-27T10:00:00.000Z 100"), t.sentLines)
        assertFalse(c.requestOlderHistory(b)) // one page in flight at a time
        t.clearSent()
        t.feed(":s BATCH +h1 chathistory #c")
        t.feed("@batch=h1;time=2026-09-26T09:00:00.000Z;msgid=m1 :b!u@h PRIVMSG #c :older")
        t.feed("@batch=h1;time=2026-09-26T09:00:01.000Z;msgid=m2 :b!u@h PRIVMSG #c :\u0001ACTION waves\u0001")
        t.feed("@batch=h1;time=2026-09-26T09:00:02.000Z :b!u@h PRIVMSG #c :\u0001VERSION\u0001")
        t.feed(":s BATCH -h1")
        val chat = b.lines.filter { it.kind == IrcLineKind.MESSAGE || it.kind == IrcLineKind.ACTION }
        assertEquals(listOf("older", "waves", "newest"), chat.map { it.text })
        assertEquals(listOf(IrcLineKind.MESSAGE, IrcLineKind.ACTION, IrcLineKind.MESSAGE), chat.map { it.kind })
        assertEquals(0, spy.appends)
        assertEquals(listOf("#c" to 2), spy.history)
        assertEquals(emptyList<String>(), t.sentLines) // replayed CTCP is never answered
        assertFalse(b.historyLoading)
        assertFalse(b.historyExhausted)
        assertFalse(serverBufferHas("BATCH"))
    }

    @Test
    fun emptyPageMarksExhausted() {
        connectBouncerWithBatch()
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        t.clearSent()
        assertTrue(c.requestOlderHistory(b))
        assertEquals(listOf("CHATHISTORY LATEST #c * 100"), t.sentLines)
        b.unreadCount = 2
        b.highlightCount = 1
        t.feed(":s BATCH +h2 chathistory #c")
        t.feed(":s BATCH -h2")
        assertEquals(0, b.unreadCount)
        assertEquals(0, b.highlightCount)
        assertEquals(listOf("#c" to 0), spy.history)
        assertTrue(b.historyExhausted)
        t.clearSent()
        assertFalse(c.requestOlderHistory(b))
        assertEquals(emptyList<String>(), t.sentLines)
    }

    @Test
    fun attachSyncSeparatesReplayFromPages() {
        rebuild { it.copy(viaBouncer = true) }
        connectAndOpen()
        t.feed(":s CAP * LS :server-time message-tags batch")
        t.feed(":s CAP n ACK :server-time message-tags batch")
        t.clearSent()
        t.feed(":s 001 n :hi")
        assertEquals(listOf("PING fiberirc-sync"), t.sentLines)
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        assertFalse(c.requestOlderHistory(b))
        t.feed(":s BATCH +r1 chathistory #c")
        t.feed("@batch=r1;time=2026-09-26T09:00:00.000Z;msgid=m1 :b!u@h PRIVMSG #c :older")
        t.feed("@batch=r1;time=2026-09-27T10:00:00.000Z;msgid=m3 :a!u@h PRIVMSG #c :newest")
        t.feed(":s BATCH -r1")
        assertEquals(2, spy.appends)
        assertEquals(0, spy.synced)
        t.clearSent()
        t.feed(":s PONG s :fiberirc-sync")
        assertEquals(1, spy.synced)
        assertTrue(c.requestOlderHistory(b))
        assertEquals(listOf("CHATHISTORY BEFORE #c timestamp=2026-09-26T09:00:00.000Z 100"), t.sentLines)
        t.feed(":s BATCH +h4 chathistory #c")
        t.feed("@batch=h4;time=2026-09-25T08:00:00.000Z;msgid=m0 :b!u@h PRIVMSG #c :oldest")
        t.feed("@batch=h4;time=2026-09-26T09:00:00.000Z;msgid=m1 :b!u@h PRIVMSG #c :older")
        t.feed(":s BATCH -h4")
        assertEquals(2, spy.appends)
        assertEquals(listOf("#c" to 1), spy.history)
        assertEquals(listOf("oldest", "older", "newest"), b.lines.filter { it.kind == IrcLineKind.MESSAGE }.map { it.text })
        assertFalse(b.historyExhausted)
    }

    @Test
    fun liveDuplicateByMsgidIsDropped() {
        connectBouncerWithBatch()
        t.feed("@time=2026-09-27T10:00:00.000Z;msgid=m3 :a!u@h PRIVMSG #c :newest")
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        t.feed("@time=2026-09-27T10:00:00.000Z;msgid=m3 :a!u@h PRIVMSG #c :newest")
        assertEquals(0, spy.appends)
        assertEquals(1, b.lines.count { it.text == "newest" })
    }

    @Test
    fun attachSyncFallsBackOnTimeout() {
        rebuild { it.copy(viaBouncer = true) }
        c.attachSyncTimeout = Duration.ofMillis(50)
        connectAndOpen()
        t.feed(":s CAP * LS :batch")
        t.feed(":s CAP n ACK :batch")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        assertFalse(c.requestOlderHistory(b))
        advance(50)
        assertEquals(1, spy.synced)
        assertTrue(c.requestOlderHistory(b))
    }

    @Test
    fun chathistoryFail() {
        connectBouncerWithBatch()
        val b = c.buffer("#c")!!
        assertTrue(c.requestOlderHistory(b))
        t.feed("FAIL CHATHISTORY MESSAGE_ERROR BEFORE #c :History lookup failed")
        assertFalse(b.historyLoading)
        assertFalse(b.historyExhausted)
        t.clearSent()
        assertTrue(c.requestOlderHistory(b))
        assertEquals(1, t.sentLines.size)
        b.unreadCount = 3
        b.highlightCount = 1
        t.feed("FAIL CHATHISTORY INVALID_TARGET BEFORE #c :Unknown target")
        assertFalse(b.historyLoading)
        assertFalse(b.historyExhausted)
        assertFalse(c.canRequestOlderHistory(b))
        c.markRead(b)
        assertEquals(3, b.unreadCount)
        assertEquals(1, b.highlightCount)
    }

    @Test
    fun disconnectClearsInFlightRequest() {
        connectBouncerWithBatch()
        val b = c.buffer("#c")!!
        val spy = HistorySpy()
        c.addObserver(spy)
        assertTrue(c.requestOlderHistory(b))
        t.disconnect()
        assertFalse(b.historyLoading)
        assertEquals(listOf("#c" to 0), spy.history)
    }

    @Test
    fun noPagingWithoutBouncer() {
        connectAndOpen()
        t.feed(":s CAP * LS :server-time batch")
        t.feed(":s CAP n ACK :server-time batch")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        assertEquals(IrcState.CONNECTED, c.state)
        assertFalse(c.requestOlderHistory(c.buffer("#c")!!))
    }

    @Test
    fun banMaskAndKickAndBanCommands() {
        assertEquals("bob!*@*", IrcClient.banMask("bob", ""))
        assertEquals("*!*@host.example", IrcClient.banMask("bob", "host.example"))
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed(":bob!b@host.example JOIN #c")
        val b = c.buffer("#c")!!
        t.clearSent()
        c.sendInput("/ban bob", b)
        assertTrue(t.sentLines.isEmpty())
        t.feed(":s 353 n = #c :@n!u@h bob!b@host.example")
        t.feed(":s 366 n #c :End of /NAMES list.")
        t.clearSent()
        c.sendInput("/ban bob", b)
        c.sendInput("/ban stranger", b)
        c.sendInput("/kick bob go away", b)
        c.sendInput("/kick bob", b)
        c.sendInput("/kick", b)
        c.sendInput("/ban", b)
        assertEquals(
            listOf("MODE #c +b *!*@host.example", "KICK #c bob :go away", "KICK #c bob"),
            t.sentLines,
        )
        assertTrue(b.lines.any { it.kind == IrcLineKind.ERROR && it.text == "Usage: /kick nick [reason]" })
        assertTrue(b.lines.any { it.kind == IrcLineKind.ERROR && it.text == "Usage: /ban nick" })
        c.sendInput("/kick bob", c.serverBuffer)
        assertTrue(c.serverBuffer.lines.any { it.kind == IrcLineKind.ERROR && it.text == "Not a channel" })
    }

    @Test
    fun kickWhileDisconnectedAppendsNotConnected() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        val b = c.buffer("#c")!!
        c.disconnect()
        t.disconnect()
        c.kick("bob", b, "x")
        assertTrue(b.lines.any { it.kind == IrcLineKind.ERROR && it.text == "Not connected" })
    }

    @Test
    fun longMessageSplitsOnSpaceBoundaryUnder400Bytes() {
        connectAndOpen()
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.clearSent()
        val word = "abcdefghi " // 10 bytes
        c.sendInput(word.repeat(50).trim(), c.buffer("#c")!!)
        assertEquals(2, t.sentLines.size)
        val first = t.sentLines[0].removePrefix("PRIVMSG #c :")
        assertTrue(first.toByteArray().size <= 400)
        assertFalse(first.endsWith(" "))
        assertEquals(word.repeat(50).trim(), first + " " + t.sentLines[1].removePrefix("PRIVMSG #c :"))
    }

    @Test
    fun channelModeUpdatesMemberPrefixesInRankOrder() {
        connectAndOpen()
        t.feed(":s 005 n PREFIX=(qaohv)~&@%+ CHANMODES=beI,k,l,imnpst :are supported")
        t.feed(":s 001 n :hi")
        t.feed(":n!u@h JOIN #c")
        t.feed(":s 353 n = #c :n alice")
        t.feed(":s 366 n #c :End")
        t.clearSent()
        t.feed(":op!u@h MODE #c +vo alice alice")
        val b = c.buffer("#c")!!
        assertEquals("@+", b.member("alice")!!.prefixes)
        assertEquals(emptyList<String>(), t.sentLines) // placed without a NAMES refresh
        t.feed(":op!u@h MODE #c +kl secret 10")
        assertEquals("kl", b.channelModes)
        assertEquals("secret", b.channelModeArgs['k'])
        t.feed(":op!u@h MODE #c +X")
        assertEquals(listOf("NAMES #c"), t.sentLines)
    }
}
