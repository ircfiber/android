package com.kevinpostal.fiberirc.ui.activity

import android.app.Application
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
 * The Activity feed over a [TestSession]: a replayed channel highlight becomes a row, the
 * "Mentions of you" filter keeps it, and tapping the row opens the channel thread at the line.
 */
@RunWith(AndroidJUnit4::class)
class ActivityE2eTest {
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
        autoJoinChannels = "#general",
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

    private fun session(): TestSession {
        server.on("GET", "/api/me", body = """{"id":"u1","username":"tester","ignores":[]}""")
        val session = TestSession(app, server, listOf(settings), Me(id = "u1", username = "tester"))
        // Rows assemble from the session's clients (production wires this in startSession); no
        // account bind, so the feed resolves from live unread highlights, as before history exists.
        instrumentation.runOnMainSync { session.deps.people.trackClients(session.manager.clients) }
        instrumentation.waitForIdleSync()
        return session
    }

    /** Registration (001) → the client auto-joins [channels]; the server echoes each JOIN back in order. */
    private fun TestSession.register(vararg channels: String) {
        transport.feed(":server 001 tester :Welcome")
        waitFor("auto-join of ${channels.toList()}") {
            channels.all { ch -> transport.sentLines.any { it.startsWith("JOIN") && ch in it } }
        }
        for (ch in channels) transport.feed(":tester!u@h JOIN $ch")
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

    private fun activityRows() = compose.onAllNodes(
        SemanticsMatcher("tag starts with activity.net1.#general") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("activity.net1.#general") == true
        } and hasAnyAncestor(hasTestTag("activityList")),
    )

    /** A replayed highlight → an unread row; "Mentions of you" keeps it; tap opens the channel. */
    @Test
    fun replayedHighlightFiltersAndOpens() {
        val session = session()
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.register("#general")
        // The Home list proves the JOIN settled (buffer exists, UI composed) before the mention lands.
        waitFor("home list") {
            compose.onAllNodesWithContentDescription("#general").fetchSemanticsNodes().isNotEmpty()
        }
        session.transport.feed(":bob!u@h PRIVMSG #general :tester: take a look")

        compose.onNodeWithTag(HubTab.ACTIVITY.testTag).performClick()
        waitFor("mention row") { activityRows().fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("bob in #general").assertExists()
        compose.onNodeWithText("Mentions stay here for 30 days on this device.").assertExists()

        // The Mentions-of-you view keeps a nick mention; the active-filter bar appears.
        compose.onNodeWithContentDescription("Filter").performClick()
        waitFor("filter sheet") { compose.onAllNodesWithText("Mentions of you").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Mentions of you").performClick()
        waitFor("filtered row") { activityRows().fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Showing").assertExists()
        compose.onNodeWithText("Clear").assertExists()

        // Tapping the row switches Home and reveals the mentioned line in #general.
        activityRows().onFirst().performClick()
        waitFor("channel title") {
            compose.onAllNodesWithTag("bufferTitle", useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "#general" } == true
            }
        }
        waitFor("revealed line") {
            compose.onAllNodesWithContentDescription("take a look", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private val TestSession.transport: FakeTransport get() = transports.values.single()
}
