package com.kevinpostal.fiberirc.data.irc

import com.kevinpostal.fiberirc.data.api.SiteApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the session tells the encryption service about where we are: the site's connection and our address on it, asked
 * for again after every change until the site knows, and how far each channel's member list can be relied on. Time is
 * virtual; the site's answers come from another thread, so [until] lets them in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IrcSessionIdentityTest {
    private val time = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(time))
    private val t = WireTransport()
    private val asks = AtomicInteger()

    /** `GET /api/networks`, or null for no connection to the site. */
    @Volatile
    private var answer: String? = null

    private val site = SiteApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            asks.incrementAndGet()
            val body = answer ?: throw java.io.IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
        "https://site.invalid/",
    )

    private val session = IrcSessionManager(
        listOf(ConnectionSettings(host = "bnc", nick = "n", realName = "n", viaBouncer = true, networkId = "net1", networkName = "Net")),
        site,
        { "device" },
        { s, _ ->
            IrcClient(s, t, StillPath, Foreground, UnconfinedTestDispatcher(time), encryption = IrcEncryptionConfig.Encrypted(FakeRuntime()))
        },
        {},
        scope,
    )

    private val network: JsonObject get() = session.e2eeNetworks().single().jsonObject
    private val address get() = network["ownPrefix"]!!.jsonPrimitive.content
    private val connection get() = network["connectedAtMs"]!!.jsonPrimitive.long
    private fun channel(name: String) = network["channels"]!!.jsonObject[name]!!.jsonObject
    private fun complete(name: String) =
        listOf("isJoined", "namesComplete", "whoComplete").map { channel(name)[it]!!.jsonPrimitive.boolean }
    private fun epoch(name: String) = channel(name)["rosterEpoch"]!!.jsonPrimitive.int

    private fun knows(connectedAt: Long, ownPrefix: String?) {
        val prefix = ownPrefix?.let { "\"$it\"" }
        answer = """[{"id":"net1","name":"Net","host":"irc.net","connected":true,"connectedAtMs":$connectedAt,"ownPrefix":$prefix}]"""
    }

    private fun until(what: String, condition: () -> Boolean) {
        repeat(1_000) {
            time.runCurrent()
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("timed out waiting for $what: $network")
    }

    /** Lets [ms] pass and the question due then be answered. */
    private fun pass(ms: Long, asked: Int) {
        time.advanceTimeBy(ms + 1)
        until("question $asked") { asks.get() == asked && session.revision.value > 0 }
        Thread.sleep(20)
        time.runCurrent()
    }

    private fun attach() {
        session.start()
        t.simulateConnected()
        t.feed(":s 001 n :Welcome")
        t.feed(":n!u@h JOIN #c")
        t.feed(":s 353 n = #c :n!u@h @alice!a@alice.host")
        t.feed(":s 366 n #c :End of /NAMES list.")
    }

    @After
    fun tearDown() {
        session.stop()
        scope.cancel()
    }

    @Test
    fun theSitesConnectionAndOurAddressArePassedOn() {
        attach()
        assertEquals("" to 0L, address to connection)
        knows(1_700, "n!u@h")
        pass(500, asked = 1)
        assertTrue(network["connected"]!!.jsonPrimitive.boolean)
        assertEquals("n!u@h" to 1_700L, address to connection)
        assertEquals(listOf(true, true, false), complete("#c"))
        // Known now: not asked for again.
        time.advanceTimeBy(60_000)
        time.runCurrent()
        assertEquals(1, asks.get())
    }

    @Test
    fun aSiteThatDoesNotAnswerIsAskedAgain() {
        attach()
        pass(500, asked = 1)
        assertEquals("", address)
        knows(1_700, "n!u@h")
        pass(2_000, asked = 2)
        assertEquals("n!u@h", address)
    }

    /** The site learns of a new nick a moment after us, and until then still answers with the old address. */
    @Test
    fun aNewNickIsAskedForUntilTheSiteKnowsIt() {
        attach()
        knows(1_700, "n!u@h")
        pass(500, asked = 1)
        t.feed(":n!u@h NICK n2")
        assertEquals("" to 1_700L, address to connection)
        pass(500, asked = 2)
        assertEquals("", address)
        knows(1_700, "n2!u@h")
        pass(2_000, asked = 3)
        assertEquals("n2!u@h", address)
    }

    /** Behind the bouncer the network was left and joined again: another connection, and the lists start over. */
    @Test
    fun aNewConnectionBehindTheBouncerIsNoticed() {
        attach()
        session.sendWho("net1", "#c")
        t.feed(":s 315 n #c :End of /WHO list.")
        knows(1_700, "n!u@h")
        pass(500, asked = 1)
        assertEquals(listOf(true, true, true), complete("#c"))
        t.sentLines.clear()

        t.feed(":n!u@h JOIN #c")
        assertEquals("", address)
        assertEquals(listOf(true, false, false), complete("#c"))
        t.feed(":s 353 n = #c :n!u@h alice!a@alice.host")
        t.feed(":s 366 n #c :End of /NAMES list.")
        assertEquals(listOf("WHO #c"), t.sentLines)
        t.feed(":s 315 n #c :End of /WHO list.")
        knows(1_800, "n!u@h")
        pass(500, asked = 2)
        assertEquals("n!u@h" to 1_800L, address to connection)
        assertEquals(listOf(true, true, true), complete("#c"))
    }

    @Test
    fun theRosterEpochMovesWithPeopleNotWithRanks() {
        attach()
        val before = epoch("#c")
        assertEquals(before, epoch("#c"))
        t.feed(":alice!a@alice.host MODE #c -o alice")
        t.feed(":alice!a@alice.host AWAY :lunch")
        assertEquals(before, epoch("#c"))
        t.feed(":bob!b@bob.host JOIN #c")
        assertEquals(before + 1, epoch("#c"))
        t.feed(":bob!b@bob.host CHGHOST b cloak")
        assertEquals(before + 2, epoch("#c"))
        t.feed(":bob!b@cloak QUIT :bye")
        assertEquals(before + 3, epoch("#c"))
    }

    /** An encrypted message waits for our address only while it is being asked for. */
    @Test
    fun waitingForOurAddressEndsWithTheAnswer() {
        attach()
        val waiting = scope.async { session.awaitOwnAddress("net1") }
        time.advanceTimeBy(400)
        time.runCurrent()
        assertFalse(waiting.isCompleted)
        knows(1_700, "n!u@h")
        pass(200, asked = 1)
        assertTrue(waiting.isCompleted)
        val now = scope.async { session.awaitOwnAddress("net1") }
        time.runCurrent()
        assertTrue(now.isCompleted)
    }
}
