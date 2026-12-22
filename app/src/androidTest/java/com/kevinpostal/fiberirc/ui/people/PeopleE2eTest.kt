package com.kevinpostal.fiberirc.ui.people

import android.app.Application
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.support.FakeSiteServer
import com.kevinpostal.fiberirc.support.FakeTransport
import com.kevinpostal.fiberirc.support.TestSession
import com.kevinpostal.fiberirc.support.callJson
import com.kevinpostal.fiberirc.support.friendJson
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import com.kevinpostal.fiberirc.ui.shell.HubTab
import com.kevinpostal.fiberirc.ui.shell.SessionHost
import com.kevinpostal.fiberirc.ui.shell.ShellController
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The People tab over a [TestSession]: friends grouped with filters, a scripted IRC 730 → online
 * status, add-friend → toast (and the friends-limit message), and the person Chat | About screens
 * with an outgoing call that misses.
 */
@RunWith(AndroidJUnit4::class)
class PeopleE2eTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: FakeSiteServer
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private val settings = ConnectionSettings(
        nick = "tester",
        realName = "tester",
        networkId = "net1",
        networkName = "Test Net",
        autoJoinChannels = "",
    )

    @Before
    fun setUp() {
        server = FakeSiteServer(instrumentation.targetContext)
        app.getSharedPreferences(ShellController.PREFS_FILE, Context.MODE_PRIVATE).edit()
            .remove(ShellController.KEY_LAST_BUFFER).commit()
    }

    @After
    fun tearDown() {
        AppRouter.pending.value?.let(AppRouter::consume)
        server.shutdown()
    }

    private fun session(
        friends: String = "[]",
        availability: String = """{"available":[],"offline":[],"needsFriend":[]}""",
    ): TestSession {
        server.on("GET", "/api/me", body = """{"id":"u1","username":"tester","ignores":[]}""")
        server.defaultsPeople(friends = friends, availability = availability)
        val session = TestSession(app, server, listOf(settings), Me(id = "u1", username = "tester"))
        instrumentation.runOnMainSync { session.deps.people.trackClients(session.manager.clients) }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            session.deps.people.bind("u1")
            session.deps.callCenter.bind("u1")
        }
        return session
    }

    /** Registration with MONITOR: CAP REQ/ACK, then 005, then 001. */
    private fun TestSession.registerMonitor() {
        transport.feed(":server CAP * LS :extended-monitor server-time")
        waitFor("CAP REQ") { transport.sentLines.any { it.startsWith("CAP REQ") && "extended-monitor" in it } }
        transport.feed(":server CAP tester ACK :extended-monitor")
        transport.feed(":server 005 tester MONITOR=100 CHANTYPES=# :are supported")
        transport.feed(":server 001 tester :Welcome")
        waitFor("MONITOR watch") { transport.sentLines.any { it.startsWith("MONITOR") } }
    }

    /** Registration without any MONITOR support (a bare 005). */
    private fun TestSession.registerBare() {
        transport.feed(":server 005 tester CHANTYPES=# :are supported")
        transport.feed(":server 001 tester :Welcome")
    }

    private fun waitFor(what: String, timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMillis, condition)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; screen: ${screen()}", e)
        }
    }

    private fun screen(): String {
        val out = ArrayList<String>()
        fun walk(n: SemanticsNode) {
            val parts = listOfNotNull(
                n.config.getOrNull(SemanticsProperties.TestTag)?.let { "@$it" },
                n.config.getOrNull(SemanticsProperties.Text)?.joinToString("/")?.let { "'$it'" },
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("/")?.let { "\"$it\"" },
            )
            if (parts.isNotEmpty()) out += parts.joinToString(" ")
            n.children.forEach(::walk)
        }
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { walk(it) }
        return out.joinToString(" | ")
    }

    private fun openTab(tab: HubTab) {
        compose.onNodeWithTag(tab.testTag).performClick()
    }

    private fun openPerson(nick: String) {
        compose.onNodeWithTag("person.net1.$nick").performClick()
        waitFor("person screen") { compose.onAllNodesWithTag("personScreen").fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * Friends group with filters: alice (friend) and bob (a DM) group by recency, the filter chips
     * carry counts, and each filter narrows to the right rows.
     */
    @Test
    fun friendsGroupWithFilters() {
        val session = session(friends = "[${friendJson(nick = "alice")}]")
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerBare()
        session.transport.feed(":bob!u@h PRIVMSG tester :hey there")

        openTab(HubTab.PEOPLE)
        waitFor("alice row") { compose.onAllNodesWithTag("person.net1.alice").fetchSemanticsNodes().isNotEmpty() }
        waitFor("bob row") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isNotEmpty() }

        // Recency groups: the DM is today's, the friend has no messages yet.
        waitFor("today group") { compose.onAllNodesWithText("TODAY (1)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("NO MESSAGES YET (1)").assertExists()
        compose.onNodeWithText("Everyone (2)").assertExists()
        compose.onNodeWithText("Friends (1)").assertExists()
        compose.onNodeWithText("Unread (1)").assertExists()
        compose.onNodeWithText("Needs reply (1)").assertExists()

        compose.onNodeWithTag("peopleFilter.friends").performClick()
        waitFor("friends filter") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("person.net1.alice").assertExists()

        compose.onNodeWithTag("peopleFilter.unread").performClick()
        waitFor("unread filter") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isNotEmpty() }
        assert(compose.onAllNodesWithTag("person.net1.alice").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithTag("peopleFilter.waiting").performClick()
        waitFor("waiting filter") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("peopleFilter.all").performClick()
        waitFor("all filter") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("person.net1.alice").assertExists()
    }

    /** A scripted 730 marks the friend online: the watch line goes out and the person shows Online. */
    @Test
    fun scripted730ShowsOnline() {
        val session = session(friends = "[${friendJson(nick = "alice")}]")
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerMonitor()
        // The friends load lands after registration; the watch line follows it.
        waitFor("MONITOR + alice") { session.transport.sentLines.any { it == "MONITOR + alice" } }

        session.transport.feed(":server 730 tester :alice!u@h")
        openTab(HubTab.PEOPLE)
        openPerson("alice")
        waitFor("Online status") {
            compose.onAllNodesWithText("Online", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Without MONITOR the client sends no watch lines and the presence stays unknown. */
    @Test
    fun noMonitorMeansNoWatchLines() {
        val session = session(friends = "[${friendJson(nick = "alice")}]")
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerBare()
        openTab(HubTab.PEOPLE)
        openPerson("alice")
        waitFor("person header") {
            compose.onAllNodesWithText("Not a friend", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Unknown", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("on Test Net", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assert(session.transport.sentLines.none { it.startsWith("MONITOR") })
    }

    /** Add friend: a blank nick warns inline, a good nick toasts, and the row joins the list. */
    @Test
    fun addFriendToastsAndListsTheRow() {
        val session = session()
        server.on(
            "POST", "/api/friends",
            body = """{"friend":${friendJson(id = "f9", nick = "bob")},"monitored":true}""",
        )
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerBare()

        openTab(HubTab.PEOPLE)
        compose.onNodeWithContentDescription("Add friend").performClick()
        waitFor("add sheet") { compose.onAllNodesWithTag("addFriendNick").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("addFriendSubmit").performClick()
        waitFor("nick warning") { compose.onAllNodesWithText("Enter a nickname").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("addFriendNick").performTextInput("bob")
        compose.onNodeWithTag("addFriendSubmit").performClick()
        waitFor("added toast") { compose.onAllNodesWithText("bob added to friends.").fetchSemanticsNodes().isNotEmpty() }
        waitFor("bob row") { compose.onAllNodesWithTag("person.net1.bob").fetchSemanticsNodes().isNotEmpty() }
        assert(server.requests().any { it.method == "POST" && it.path == "/api/friends" })
    }

    /** A full friends list refuses with the friends-limit message and keeps the sheet open. */
    @Test
    fun addFriendAtLimitShowsLimitMessage() {
        val session = session()
        server.on("POST", "/api/friends", code = 409, body = """{"error":"friends_limit"}""")
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerBare()

        openTab(HubTab.PEOPLE)
        compose.onNodeWithContentDescription("Add friend").performClick()
        waitFor("add sheet") { compose.onAllNodesWithTag("addFriendNick").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("addFriendNick").performTextInput("carol")
        compose.onNodeWithTag("addFriendSubmit").performClick()
        waitFor("limit message") {
            compose.onAllNodesWithText("Your friends list is full").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("addFriendSubmit").assertExists()
    }

    /**
     * The person screen: Chat shows the DM thread, About shows Networks and the note, and an
     * available Call dials → "Calling…" until the missed ended frame toasts that she didn't answer.
     */
    @Test
    fun personChatAboutAndMissedOutgoingCall() {
        val now = System.currentTimeMillis()
        val session = session(
            friends = "[${friendJson(nick = "alice")}]",
            availability = """{"available":[{"networkId":"net1","nick":"alice"}],"offline":[],"needsFriend":[]}""",
        )
        server.on(
            "POST", "/api/calls",
            body = """{"call":${callJson(id = "call9", direction = "outgoing", nick = "alice", createdAt = now)}}""",
        )
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerBare()
        session.transport.feed(":alice!u@h PRIVMSG tester :hello tester")

        openTab(HubTab.PEOPLE)
        openPerson("alice")

        // Chat (default): the DM thread is embedded.
        waitFor("chat line", 15_000) {
            compose.onAllNodesWithText("hello tester", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        // About: networks, calls hidden until one exists, and the private note.
        compose.onNodeWithText("About").performClick()
        waitFor("networks section") {
            compose.onAllNodesWithText("Networks", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Your note", substring = true, ignoreCase = true).assertExists()
        compose.onNodeWithText("Chat").performClick()

        // Available → Call dials; the button flips to Calling… once POST /api/calls answers. The reach
        // comes from the availability probe the person screen starts, so wait for it to land first.
        waitFor("availability probe") { server.count("POST", "/api/calls/availability") > 0 }
        compose.waitForIdle()
        compose.onNodeWithTag("personCallButton").performClick()
        waitFor("call posted") { server.count("POST", "/api/calls") > 0 }
        waitFor("calling") {
            compose.onAllNodesWithText("Calling", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // The missed ended frame toasts that she didn't answer.
        val ended = kotlinx.serialization.json.Json.parseToJsonElement(
            callJson(id = "call9", direction = "outgoing", nick = "alice", state = "ended", endReason = "missed", endedAt = now),
        ) as kotlinx.serialization.json.JsonObject
        instrumentation.runOnMainSync { session.deps.callCenter.onCallFrame("ended", ended) }
        waitFor("didn't-answer toast") {
            compose.onAllNodesWithText("answer", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private val TestSession.transport: FakeTransport get() = transports.values.single()

}
