package com.kevinpostal.fiberirc

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.CookieJarStore
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.fiberIrcHttpClient
import com.kevinpostal.fiberirc.data.api.originOf
import com.kevinpostal.fiberirc.data.e2ee.E2EE_FILES_DIR
import com.kevinpostal.fiberirc.data.e2ee.E2eeService
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.e2ee.e2eeAccountScope
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.data.irc.E2eeWire
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcE2eState
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.irc.IrcMessage
import com.kevinpostal.fiberirc.data.irc.IrcSendState
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.support.FakeForegroundMonitor
import com.kevinpostal.fiberirc.support.FakePathMonitor
import com.kevinpostal.fiberirc.support.FakeSiteServer
import com.kevinpostal.fiberirc.support.FakeTransport
import com.kevinpostal.fiberirc.support.ScriptedKeyServer
import java.io.File
import java.security.KeyStore
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Encrypted channel messages from the composer's entry point to the wire and to another phone's screen: the real
 * session, [E2eeService], packaged runtime in the real WebView, Keystore and store, over a scripted bouncer and site.
 * An app runs one encryption service at a time, so the phones take turns. The neighbouring suites fake one end of
 * this chain; a break between the app's facts and the runtime's rules for a channel's readers shows up here only.
 */
@RunWith(AndroidJUnit4::class)
class E2eeEndToEndSendTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = ScriptedKeyServer()
    private val phones = ArrayList<Phone>()

    /** One account's phone, [address] on the network and in `#c` with [others]; [start]ed and [stop]ped at will. */
    private inner class Phone(val account: String, var address: String, val others: List<String>, encrypts: Boolean) {
        private val site = FakeSiteServer(context)
        private val baseUrl = site.baseUrl // resolves a host name: not on the main thread
        private var transport = FakeTransport()
        private var session: IrcSessionManager? = null

        /** Whether the user is looking at the app. */
        val app = FakeForegroundMonitor()
        private val generation = 1_700_000_000_000L
        val sent: List<String> get() = transport.sentLines.toList()
        val nick get() = address.substringBefore('!')
        val client: IrcClient get() = session!!.clients.value.single()
        val chat: List<IrcLine>
            get() = client.buffer("#c")?.lines.orEmpty().filter { it.kind == IrcLineKind.MESSAGE }

        /** The texts of the messages that went out, as the network got them. */
        val messages: List<String>
            get() = sent.mapNotNull { IrcMessage.parse(it, Instant.now()) }.filter { it.command == "PRIVMSG" }.map { it.params.last() }

        init {
            phones.add(this)
            site.on("GET", "/api/me", body = """{"id":"e2e-$account","username":"$account","bufferPrefs":{"net1:#c":{"e2ee":$encrypts}}}""")
            site.onWebSocket()
            site.other = { keys.answer(account, it) }
            moveTo(address)
        }

        /** The site knows us at [to] from now on. */
        fun moveTo(to: String) {
            address = to
            keys.connections[account] = ScriptedKeyServer.Connection(to, generation)
            site.on(
                "GET", "/api/networks",
                body = """[{"id":"net1","name":"Net","host":"irc.net","connected":true,"connectedAtMs":$generation,"ownPrefix":"$to"}]""",
            )
        }

        suspend fun start() = withContext(Dispatchers.Main) {
            transport = FakeTransport()
            val jar = CookieJarStore(context.getSharedPreferences("e2e_cookies_${System.nanoTime()}", Context.MODE_PRIVATE))
            val http = fiberIrcHttpClient(jar) { "device" }
            val api = SiteApi(http, baseUrl)
            val prefs = BufferPrefsStore(context.getSharedPreferences("e2e_prefs_${System.nanoTime()}", Context.MODE_PRIVATE)) { _, _, _ -> }
            val settings = ConnectionSettings(host = "bnc", nick = nick, realName = nick, viaBouncer = true, networkId = "net1", networkName = "Net")
            session = IrcSessionManager(
                listOf(settings), api, { "device" },
                { s, encryption -> IrcClient(s, transport, FakePathMonitor(), FakeForegroundMonitor(), encryption = encryption) },
                showLogin = {},
                e2eeFactory = { E2eeService(context, api, http, { "device" }, it, prefs, app) },
            ).also { it.start() }
            transport.simulateConnected()
            feed(":s 001 $nick :Welcome", ":s 005 $nick WHOX CASEMAPPING=rfc1459 PREFIX=(ov)@+ :are supported by this server")
            feed(":$address JOIN #c", ":s 353 $nick = #c :$nick ${others.joinToString(" ")}", ":s 366 $nick #c :End of /NAMES list.")
        }

        suspend fun stop() {
            withContext(Dispatchers.Main) { session?.stop() }
            session = null
            delay(1_000) // the runtime's last flush
        }

        fun feed(vararg lines: String) = lines.forEach(transport::feed)

        suspend fun say(text: String) = withContext(Dispatchers.Main) { client.sendInput(text, client.buffer("#c")!!) }

        /** The network's answer once the service asked who is in `#c`. */
        suspend fun answerWho(vararg people: String) {
            eventually("the question who is here", this) { sent.any { it.startsWith("WHO ") } }
            for (p in people) {
                val (who, user, host) = p.split('!', '@')
                feed(":s 354 $nick 152 #c $user $host $who H 0 :$who")
            }
            feed(":s 315 $nick #c :End of /WHO list.")
        }

        fun wipe() {
            site.shutdown()
            val scope = e2eeAccountScope(originOf(baseUrl.toHttpUrl()), "e2e-$account")
            File(File(context.filesDir, E2EE_FILES_DIR), scope).deleteRecursively()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("fiberirc.e2ee.$scope")
        }

        val state: E2eeServiceState? get() = session?.e2ee?.state?.value
    }

    private suspend fun eventually(what: String, on: Phone, condition: () -> Boolean) {
        repeat(1_200) {
            if (withContext(Dispatchers.Main) { condition() }) return
            delay(50)
        }
        withContext(Dispatchers.Main) {
            throw AssertionError("timed out waiting for $what; wire: ${on.sent}; rows: ${on.chat.map { it.text to it.send }}; service: ${on.state}")
        }
    }

    /** A phone that signed in once, so others can encrypt to it, and is off now. */
    private suspend fun phoneWithKeys(account: String, address: String, others: List<String>): Phone {
        val phone = Phone(account, address, others, encrypts = false)
        phone.start()
        eventually("$account's keys", phone) { keys.knows(account) }
        phone.stop()
        return phone
    }

    @After
    fun tearDown() = runBlocking {
        for (phone in phones) phone.stop()
        for (phone in phones) phone.wipe()
    }

    /** Written the moment the app is open: the message waits until it is known who is there, and only they can read it. */
    @Test
    fun anEncryptedChannelMessageIsReadOnTheOtherPhoneAndNowhereElse() = runBlocking {
        val bob = phoneWithKeys("bob", "bob!b@bob.host", others = listOf("n"))
        val alice = Phone("alice", "n!u@h", others = listOf("bob"), encrypts = true)
        alice.start()
        eventually("the channel", alice) { alice.client.buffer("#c")?.namesComplete == true }
        alice.say("only for bob")
        alice.say("and one more")
        alice.answerWho("n!u@h", "bob!b@bob.host")
        eventually("the ciphertext", alice) { alice.chat.size == 2 && alice.chat.all { it.send == null } }
        val wire = alice.messages
        assertTrue("$wire", wire.isNotEmpty() && wire.all(E2eeWire::isEncrypted))
        assertEquals("asked once", listOf("WHO #c %tcuhnfar,152"), alice.sent.filter { it.startsWith("WHO") })
        assertEquals(listOf("only for bob", "and one more"), alice.chat.map { it.text })
        assertTrue(alice.chat.all { it.e2e?.state == IrcE2eState.VERIFIED })
        assertEquals(listOf("bob!b@bob.host"), (keys.lookups.first()["prefixes"] as JsonArray).map { it.jsonPrimitive.content })
        alice.stop()

        bob.start()
        for (text in wire) bob.feed(":n!u@h PRIVMSG #c :$text")
        eventually("bob to read them", bob) { bob.chat.map { it.text } == listOf("only for bob", "and one more") }
    }

    /** Refused with the reason while nobody can read it, and sent again once someone came who can. */
    @Test
    fun aMessageNobodyCanReadWaitsForSomeoneWhoCan() = runBlocking {
        phoneWithKeys("bob", "bob!b@bob.host", others = emptyList())
        val alice = Phone("alice", "n!u@h", others = listOf("carol"), encrypts = true)
        alice.start()
        eventually("the channel", alice) { alice.client.buffer("#c")?.namesComplete == true }
        alice.say("anyone?")
        alice.answerWho("n!u@h", "carol!c@carol.host")
        eventually("the refusal", alice) { alice.chat.single().send is IrcSendState.Failed }
        assertEquals(IrcSendState.Failed("No other participants are ready for encryption"), alice.chat.single().send)
        assertEquals(emptyList<String>(), alice.messages)

        alice.feed(":bob!b@bob.host JOIN #c")
        eventually("bob in the list", alice) { alice.client.buffer("#c")?.member("bob") != null }
        withContext(Dispatchers.Main) { assertTrue(alice.client.retryEncryptedSend(alice.chat.single(), alice.client.buffer("#c")!!)) }
        eventually("the ciphertext", alice) { alice.chat.single().send == null }
        assertTrue("${alice.messages}", alice.messages.isNotEmpty() && alice.messages.all(E2eeWire::isEncrypted))
    }

    /** The runtime looks a channel's readers up again every 20 s. Away from the app that would go on for as long as
     *  Android keeps the connection alive; a message still finds its readers, there and after coming back. */
    @Test
    fun awayFromTheAppNobodyIsLookedUpUntilThereIsAMessage() = runBlocking {
        phoneWithKeys("bob", "bob!b@bob.host", others = listOf("n"))
        val alice = Phone("alice", "n!u@h", others = listOf("bob"), encrypts = true)
        alice.start()
        alice.answerWho("n!u@h", "bob!b@bob.host")
        eventually("the first lookup", alice) { keys.lookups.isNotEmpty() }

        withContext(Dispatchers.Main) { alice.app.set(false) }
        delay(3_000) // what was under way
        val before = keys.lookups.size
        delay(25_000)
        assertEquals("looked up while away", before, keys.lookups.size)
        alice.say("on my way out")
        eventually("the ciphertext", alice) { alice.chat.single().send == null }
        assertTrue("${alice.messages}", alice.messages.isNotEmpty() && alice.messages.all(E2eeWire::isEncrypted))

        withContext(Dispatchers.Main) { alice.app.set(true) }
        alice.say("back again")
        eventually("the second one", alice) { alice.chat.size == 2 && alice.chat.all { it.send == null } }
    }

    /** The channel's readers are looked up under our own address, which a new nick changes: the message waits for the
     *  site to know it. */
    @Test
    fun aNewNickIsConfirmedBeforeTheNextEncryptedMessage() = runBlocking {
        phoneWithKeys("bob", "bob!b@bob.host", others = listOf("n"))
        val alice = Phone("alice", "n!u@h", others = listOf("bob"), encrypts = true)
        alice.start()
        alice.answerWho("n!u@h", "bob!b@bob.host")
        eventually("the first lookup", alice) { keys.lookups.isNotEmpty() }
        val before = keys.lookups.size

        alice.feed(":n!u@h NICK n2")
        eventually("the new nick", alice) { alice.client.nick == "n2" }
        alice.moveTo("n2!u@h")
        alice.say("still me")
        eventually("the ciphertext", alice) { alice.chat.single().send == null }
        assertTrue("${alice.messages}", alice.messages.isNotEmpty() && alice.messages.all(E2eeWire::isEncrypted))
        assertTrue("looked up again", keys.lookups.size > before)
    }
}
