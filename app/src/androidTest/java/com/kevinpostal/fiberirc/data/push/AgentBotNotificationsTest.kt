package com.kevinpostal.fiberirc.data.push

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class AgentBotNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val owner = UUID.randomUUID().toString()
    private val network = UUID.randomUUID().toString()
    private val origin = "https://site.example.invalid"
    private val notifications = AgentBotNotifications(context, origin)
    private val group = "agentbot:$owner"
    private var time = 1727434521298L
    private var bound = false

    @Before fun setup() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish") || Build.FINGERPRINT.contains("emulator"))
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        PushNotifications.registerChannels(context)
        notifications.bind(owner)
        bound = true
    }

    @After fun clear() { if (bound) notifications.bind(null) }

    private fun push(state: String, id: String = "75", locked: Boolean = false) = PushPayload.parse(mapOf(
        "networkId" to network, "eventId" to UUID.randomUUID().toString(), "buffer" to "#dev", "userId" to owner,
        "sender" to "AgentBot", "apiOrigin" to origin, "category" to if (state == "waiting") "agentbot_publish" else "agentbot_run",
        "t" to (++time).toString(), "preview" to "full", "agentLocked" to locked.toString(), "runId" to id,
        "revision" to "2", "agentState" to state, "questionId" to UUID.randomUUID().toString(), "title" to "AgentBot",
        "body" to "Run $id in #dev · Open the reviewed pull request?",
    ))!!

    private fun active() = manager.activeNotifications.filter { it.notification.group == group }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (!condition() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
        assertTrue(condition())
    }

    @Test fun progressBecomesGuardedDecisionThenClosesWithoutResurrection() {
        notifications.post(push("running"))
        await { active().any { it.notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) } }
        val waiting = push("waiting")
        notifications.post(waiting)
        await { active().any { it.notification.actions?.size == 2 } }
        val shown = active().single { it.tag == "$group:75" }.notification
        assertEquals(Notification.VISIBILITY_SECRET, shown.visibility)
        assertEquals(listOf("Open it", "Not now"), shown.actions.map { it.title.toString() })
        for (action in shown.actions) {
            assertTrue(action.actionIntent.isActivity)
            assertTrue(action.actionIntent.isImmutable)
            assertTrue(action.isAuthenticationRequired)
            assertNull(action.remoteInputs)
        }
        assertFalse(shown.actions[0].actionIntent == shown.actions[1].actionIntent)
        notifications.post(push("waiting", locked = true))
        await { active().any { it.tag == "$group:75" && it.notification.actions.isNullOrEmpty() } }
        assertFalse(notifications.current(waiting))
        val locked = active().single { it.tag == "$group:75" }.notification
        assertFalse(locked.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("#dev"))
        assertEquals(Notification.VISIBILITY_SECRET, locked.visibility)
        assertEquals("IRC Fiber", locked.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertFalse(locked.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("pull request"))
        assertTrue(locked.actions.isNullOrEmpty())
        notifications.post(push("superseded"))
        notifications.post(waiting)
        await { active().isEmpty() }
    }

    @Test fun terminalOnlyClearsItsRunAndAccountSwitchClearsTheRest() {
        notifications.post(push("queued"))
        notifications.post(push("running", "76"))
        await { active().count { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 } == 2 }
        notifications.post(push("done"))
        await { active().none { it.tag == "$group:75" } }
        assertTrue(active().any { it.tag == "$group:76" })
        notifications.bind(UUID.randomUUID().toString())
        val old = push("waiting")
        notifications.post(old)
        assertFalse(notifications.current(old))
        await { active().isEmpty() }
    }
}
