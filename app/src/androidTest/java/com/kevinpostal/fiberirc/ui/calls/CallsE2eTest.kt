package com.kevinpostal.fiberirc.ui.calls

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsNode
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.calls.CallNotificationPolicy
import com.kevinpostal.fiberirc.data.calls.CallNotifications
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.support.FakeSiteServer
import com.kevinpostal.fiberirc.support.FakeTransport
import com.kevinpostal.fiberirc.support.FakeWsEndpoint
import com.kevinpostal.fiberirc.support.TestSession
import com.kevinpostal.fiberirc.support.callJson
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import com.kevinpostal.fiberirc.ui.shell.HubTab
import com.kevinpostal.fiberirc.ui.shell.SessionHost
import com.kevinpostal.fiberirc.ui.shell.ShellController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Calls over a [TestSession] with a real account socket: a pushed `ringing` frame shows the
 * in-app card and posts the notification, Accept answers over the API, an `ended` frame clears
 * the card, and an expired ringing never shows.
 */
@RunWith(AndroidJUnit4::class)
class CallsE2eTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: FakeSiteServer
    private lateinit var ws: FakeWsEndpoint
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val manager: NotificationManager by lazy {
        app.getSystemService(NotificationManager::class.java)
    }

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
        CallNotifications.registerChannels(app)
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue("posting must be permitted", NotificationManagerCompat.from(app).areNotificationsEnabled())
    }

    @After
    fun tearDown() {
        runCatching {
            instrumentation.runOnMainSync {
                lastSession?.deps?.voice?.unbind()
                lastSession?.deps?.callCenter?.bind(null)
            }
        }
        manager.cancelAll()
        AppRouter.pending.value?.let(AppRouter::consume)
        server.shutdown()
        lastSession = null
    }

    private var lastSession: TestSession? = null

    private fun session(): TestSession {
        server.on("GET", "/api/me", body = """{"id":"u1","username":"tester","ignores":[]}""")
        server.defaultsPeople()
        server.on("GET", "/api/voice", body = voiceSnapshot())
        ws = server.onWebSocket()
        val session = TestSession(app, server, listOf(settings), Me(id = "u1", username = "tester"))
        lastSession = session
        instrumentation.runOnMainSync { session.deps.people.trackClients(session.manager.clients) }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            session.deps.voice.bind("u1")
            session.deps.callCenter.bind("u1")
        }
        assertTrue("socket connects", ws.awaitOpen())
        // Both reconciles (bind + socket open) answer before any frame lands.
        waitFor("calls reconcile", 10_000) { server.count("GET", "/api/calls") >= 2 }
        return session
    }

    private fun voiceSnapshot() = """{
      "version":1,"enabled":true,"available":true,"canManage":false,"revision":"1",
      "limits":{"maxRoomCapacity":12,"maxParticipants":24},"defaultRoomId":"lobby",
      "rooms":[{"id":"lobby","slug":"lobby","name":"Lobby","description":"Community room",
        "visibility":"public","joinPolicy":"members","speakPolicy":"members","capacity":12,"revision":"1",
        "kind":"room","cameraAllowed":true,"screenShareAllowed":true,"textChannel":"","joinTextChannel":true,
        "chatBubbles":true,"announceVoiceActivity":false,
        "closed":false,"isDefault":true,"canJoin":true,"canSpeak":true,"canModerate":false,"canManage":false,
        "participantCount":0,"participants":[]}],"session":null}
    """.trimIndent()

    private fun TestSession.register() {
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

    private fun activeNotification(id: Int) = manager.activeNotifications.firstOrNull { it.id == id }

    /** A ringing frame past its deadline never shows: no card, no notification. */
    @Test
    fun expiredRingingNeverShows() {
        val session = session()
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.register()

        val now = System.currentTimeMillis()
        assertTrue(
            "frame delivers",
            ws.pushCallEvent(
                "ringing",
                callJson(id = "callOld", createdAt = now - 60_000, expiresAt = now - 30_000),
            ),
        )
        Thread.sleep(1_500)
        assert(compose.onAllNodesWithTag("incomingCallCard").fetchSemanticsNodes().isEmpty())
        assert(activeNotification(CallNotificationPolicy.notificationId("callOld")) == null)
        assert(session.deps.callCenter.incoming.value == null)
    }
    @Test
    fun ringingShowsCardAndNotificationAcceptAnswers() {
        val now = System.currentTimeMillis()
        val session = session()
        server.on(
            "POST", "/api/calls/call1/answer",
            body = """{"call":${callJson(id = "call1", state = "active", answeredAt = now, roomId = "room1")}}""",
        )
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.register()
        compose.onNodeWithTag(HubTab.HOME.testTag).assertExists()

        assertTrue("frame delivers", ws.pushCallEvent("ringing", callJson(id = "call1", createdAt = now)))
        waitFor("incoming card") { compose.onAllNodesWithTag("incomingCallCard").fetchSemanticsNodes().isNotEmpty() }

        val id = CallNotificationPolicy.notificationId("call1")
        waitFor("ringing notification") { activeNotification(id) != null }
        assertEquals("call1", session.deps.callCenter.incoming.value?.id)

        compose.onNodeWithTag("incomingCallAccept").performClick()
        waitFor("answer posted") { server.count("POST", "/api/calls/call1/answer") > 0 }
        waitFor("call active") { session.deps.callCenter.active.value?.id == "call1" }
        waitFor("card gone") { compose.onAllNodesWithTag("incomingCallCard").fetchSemanticsNodes().isEmpty() }
        waitFor("ringing cancelled") { activeNotification(id) == null }
    }

    /** WS ringing then a missed `ended` frame: the card clears and the missed notification posts. */
    @Test
    fun ringingThenMissedEndedClearsCardAndMisses() {
        val now = System.currentTimeMillis()
        val session = session()
        compose.setContent { SessionHost(session.deps, session.manager, session.sessionActions) }
        session.register()

        assertTrue("frame delivers", ws.pushCallEvent("ringing", callJson(id = "call2", createdAt = now)))
        waitFor("incoming card") { compose.onAllNodesWithTag("incomingCallCard").fetchSemanticsNodes().isNotEmpty() }

        assertTrue(
            "ended delivers",
            ws.pushCallEvent(
                "ended",
                callJson(id = "call2", state = "ended", endReason = "missed", endedAt = now + 5_000),
            ),
        )
        waitFor("card gone") { compose.onAllNodesWithTag("incomingCallCard").fetchSemanticsNodes().isEmpty() }

        val id = CallNotificationPolicy.notificationId("call2")
        waitFor("missed notification") { activeNotification(id) != null }
        assertEquals(
            "Missed call from alice",
            activeNotification(id)?.notification?.extras?.getString("android.title"),
        )
    }

    private val TestSession.transport: FakeTransport get() = transports.values.single()
}
