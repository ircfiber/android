package com.kevinpostal.fiberirc.ui.shell

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import com.kevinpostal.fiberirc.data.api.AgentHub
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.support.FakeSiteServer
import com.kevinpostal.fiberirc.support.FakeTransport
import com.kevinpostal.fiberirc.support.TestSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hub shell over a [TestSession] (real `IrcClient`s on fake transports, real `SiteApi` on a local
 * [FakeSiteServer]): the tab bar in rail order, the server strip, one-tap rows, per-tab badges,
 * and no lost or duplicated messages across a socket kill.
 */
@RunWith(AndroidJUnit4::class)
class HubShellTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: FakeSiteServer
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val settings = ConnectionSettings(
        nick = "tester",
        realName = "tester",
        networkId = "net1",
        networkName = "Test Net",
        autoJoinChannels = "#general,#random",
    )
    private val settings2 = ConnectionSettings(
        nick = "tester",
        realName = "tester",
        networkId = "net2",
        networkName = "Second Net",
        autoJoinChannels = "#lobby",
    )

    @Before
    fun setUp() {
        server = FakeSiteServer(InstrumentationRegistry.getInstrumentation().targetContext)
        // The shell reopens the last session's buffer; another test's choice must not decide which buffer shows.
        val prefs = app.getSharedPreferences(ShellController.PREFS_FILE, Context.MODE_PRIVATE)
        prefs.edit().remove(ShellController.KEY_LAST_BUFFER).commit()
        HubRouter(prefs).selectNetwork("")
    }

    @After
    fun tearDown() {
        AppRouter.pending.value?.let(AppRouter::consume)
        server.shutdown()
    }

    private fun session(vararg all: ConnectionSettings): TestSession {
        server.on(
            "GET", "/api/me",
            body = """{"id":"u1","username":"tester","ignores":[],
                "pinnedChannels":[],"archivedChannels":[],"collapsed":{},"networkOrder":[],
                "bufferPrefs":{},"highlightWords":[]}""",
        )
        val me = Me(id = "u1", username = "tester")
        val session = TestSession(app, server, all.toList(), me)
        // The People directory assembles rows from the session's clients; production wires this in
        // startSession, the test wires it directly (no account bind: no friends load, no history observe).
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session.deps.people.trackClients(session.manager.clients)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        return session
    }

    /** Registration (001) → the client auto-joins [channels]; the server echoes each JOIN back in order. */
    private fun TestSession.registerOn(transport: FakeTransport, vararg channels: String) {
        transport.feed(":server 001 tester :Welcome")
        waitFor("auto-join of ${channels.toList()}") {
            channels.all { ch -> transport.sentLines.any { it.startsWith("JOIN") && ch in it } }
        }
        for (ch in channels) transport.feed(":tester!u@h JOIN $ch")
    }

    /** Waits for [condition]; on timeout the failure's first line names [what] and lists every node on screen. */
    private fun waitFor(what: String, timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMillis, condition)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; screen: ${screen()}", e)
        }
    }

    /** Every node's tag, text and description across all windows, on one line. */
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

    /** The title bar's name (its Text sits inside the clickable title column, so it lives in the unmerged tree). */
    private fun waitForTitle(name: String) {
        waitFor("title '$name'") {
            compose.onAllNodesWithTag("bufferTitle", useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == name } == true
            }
        }
    }

    /** The list rows named [name] (scoped to the channel lists, not the server strip's tiles). */
    private fun hubRows(name: String) =
        compose.onAllNodes(hasContentDescription(name) and hasAnyAncestor(hasTestTag("bufferList")))

    /** Hub: one tap on the row opens its thread. */
    private fun openThread(name: String) {
        waitFor("row '$name'") { hubRows(name).fetchSemanticsNodes().isNotEmpty() }
        hubRows(name).onFirst().performClick()
        waitForTitle(name)
    }

    private fun openTab(tab: HubTab) {
        compose.onNodeWithTag(tab.testTag).performClick()
    }

    /** An unbound voice client has no snapshot. Exercise the actual loaded, empty room list. */
    private fun openEmptyVoice(session: TestSession) {
        server.on(
            "GET", "/api/voice",
            body = """{"version":1,"enabled":true,"available":true,"canManage":false,"revision":"1",
                "limits":{"maxRoomCapacity":12,"maxParticipants":24},"defaultRoomId":"","rooms":[],"session":null}""",
        )
        compose.runOnUiThread { session.deps.voice.bind("u1") }
        try {
            openTab(HubTab.VOICE)
            waitFor("loaded empty room directory") { compose.onAllNodesWithText("No voice rooms").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            compose.runOnUiThread { session.deps.voice.unbind() }
        }
    }

    @Test
    fun agentTabTracksOwnerPreferenceAndActionableSessions() {
        val session = session(settings)
        val offline = OfflineAgentWorkspace()
        offline.hub = JsonObject(offline.hub + ("enabled" to JsonPrimitive(false)))
        offline.home.hub = AgentHub(offline.hub)
        compose.setContent {
            CompositionLocalProvider(LocalAgentHome provides offline.home) {
                SessionHost(session.deps, session.manager, session.sessionActions)
            }
        }
        compose.onNodeWithTag("hubTabAgentBot").assertDoesNotExist()
        compose.onRoot().captureAgent("unpinned")
        compose.onNodeWithTag("agentAdd").performClick()
        compose.onNodeWithTag("hubTabAgentBot").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1 session needs you"))
        compose.onNodeWithTag("agentSession184").assertExists()
        compose.onNodeWithText("Remove from Hub").performClick()
        compose.onNodeWithText("Remove AgentBot").performClick()
        compose.onNodeWithTag("hubTabAgentBot").assertDoesNotExist()
        compose.onNodeWithTag("agentAdd").assertExists()
    }

    /** The app launches to the hub tabs: Home first, then People, Activity and Voice, each with its empty state. */
    @Test
    fun hubTabsShowInRailOrderWithEmptyStates() {
        val session = session(settings)
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerOn(session.transport, "#general", "#random")

        waitFor("home list") { hubRows("#general").fetchSemanticsNodes().isNotEmpty() }
        for (tab in visibleHubTabs(false)) compose.onNodeWithTag(tab.testTag).assertExists()
        compose.onNodeWithTag(HubTab.AGENTBOT.testTag).assertDoesNotExist()

        openTab(HubTab.PEOPLE)
        compose.onNodeWithText("Nobody here yet").assertExists()
        openTab(HubTab.ACTIVITY)
        compose.onNodeWithText("No mentions yet").assertExists()
        openEmptyVoice(session)

        // Back Home: the strip and the channels are still there.
        openTab(HubTab.HOME)
        compose.onNodeWithTag("serverStrip").assertExists()
        waitFor("home list") { hubRows("#random").fetchSemanticsNodes().isNotEmpty() }
    }
    /**
     * The pitch's tap tour: the strip switches servers, one tap opens a row's thread, the stack survives
     * tab switches, People and Activity badge and open, and the Voice tab lists (empty here — no voice account).
     */
    @Test
    fun hubTapTourAcrossServersPeopleActivityAndVoice() {
        val session = session(settings, settings2)
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerOn(session.transports.getValue(settings), "#general", "#random")
        session.registerOn(session.transports.getValue(settings2), "#lobby")
        waitFor("home list") { hubRows("#general").fetchSemanticsNodes().isNotEmpty() }

        // Home lists both networks. A tile opens that network's last chat or log; Back keeps its filter.
        fun focusServer(name: String) {
            compose.onNode(hasContentDescription(name) and hasAnyAncestor(hasTestTag("serverStrip"))).performClick()
            waitFor("selected network thread") { compose.onAllNodesWithTag("hubBack").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("hubBack").performClick()
        }
        waitFor("all networks") { hubRows("#lobby").fetchSemanticsNodes().isNotEmpty() && hubRows("#general").fetchSemanticsNodes().isNotEmpty() }
        focusServer("Second Net")
        waitFor("second server's list") {
            hubRows("#lobby").fetchSemanticsNodes().isNotEmpty() && hubRows("#general").fetchSemanticsNodes().isEmpty()
        }
        focusServer("Test Net")
        waitFor("first server's list") { hubRows("#general").fetchSemanticsNodes().isNotEmpty() && hubRows("#lobby").fetchSemanticsNodes().isEmpty() }

        // One tap opens the thread; it survives a tab switch and Back returns to the list.
        hubRows("#general").onFirst().performClick()
        waitForTitle("#general")
        openTab(HubTab.PEOPLE)
        compose.onNodeWithText("Nobody here yet").assertExists()
        openTab(HubTab.HOME)
        waitForTitle("#general")
        compose.onNodeWithTag("hubBack").performClick()
        waitFor("home list") { compose.onAllNodesWithTag("serverStrip").fetchSemanticsNodes().isNotEmpty() }

        // A DM badges the People tab and opens its person screen from it.
        session.transports.getValue(settings).feed(":alice!u@h PRIVMSG tester :hey there")
        waitFor("People badge") {
            compose.onAllNodes(hasText("1") and hasAnyAncestor(hasTestTag(HubTab.PEOPLE.testTag)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        openTab(HubTab.PEOPLE)
        waitFor("alice row") { compose.onAllNodesWithTag("person.net1.alice").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("person.net1.alice").performClick()
        waitFor("person screen") { compose.onAllNodesWithTag("personScreen").fetchSemanticsNodes().isNotEmpty() }

        // A mention badges the strip tile and the Activity tab (the read DM no longer does).
        session.transports.getValue(settings).feed(":bob!u@h PRIVMSG #general :tester: take a look")
        waitFor("Activity badge") {
            compose.onAllNodes(hasText("1") and hasAnyAncestor(hasTestTag(HubTab.ACTIVITY.testTag)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        openTab(HubTab.ACTIVITY)
        val mention = SemanticsMatcher("activity row") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)
                ?.startsWith("activity.net1.#general") == true
        } and hasAnyAncestor(hasTestTag("activityList"))
        waitFor("activity rows") { compose.onAllNodes(mention).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(mention).onFirst().performClick()
        waitForTitle("#general")

        openEmptyVoice(session)
    }

    /**
     * A socket kill loses nothing and duplicates nothing: the thread stays open, the line from before the drop
     * is still there exactly once, and the first line after the reconnect lands once.
     */
    @Test
    fun hubSocketKillKeepsOneCopyOfEveryMessage() {
        val session = session(settings)
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.registerOn(session.transport, "#general")
        openThread("#general")

        session.transport.feed(":alice!u@h PRIVMSG #general :before the drop")
        waitFor("first line") {
            compose.onAllNodesWithContentDescription("alice: before the drop").fetchSemanticsNodes().isNotEmpty()
        }

        session.transport.disconnect()
        session.transport.simulateConnected()
        session.transport.feed(":server 001 tester :Welcome")
        session.transport.feed(":tester!u@h JOIN #general")
        session.transport.feed(":alice!u@h PRIVMSG #general :after the drop")

        waitFor("second line") {
            compose.onAllNodesWithContentDescription("alice: after the drop").fetchSemanticsNodes().isNotEmpty()
        }
        waitForTitle("#general")
        assertEquals(1, compose.onAllNodesWithContentDescription("alice: before the drop").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription("alice: after the drop").fetchSemanticsNodes().size)
    }
}
