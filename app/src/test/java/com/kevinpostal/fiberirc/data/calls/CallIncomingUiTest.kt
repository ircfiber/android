package com.kevinpostal.fiberirc.data.calls

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class PushFakeBackend(var recent: List<CallView> = emptyList()) : CallBackend {
    val declined = ArrayList<String>()

    override suspend fun callAvailability(
        contacts: List<com.kevinpostal.fiberirc.data.people.ContactRef>,
    ) = CallAvailability()

    override suspend fun startCall(networkId: String, nick: String): CallView =
        throw NotImplementedError()

    override suspend fun answerCall(id: String): CallView = throw NotImplementedError()

    override suspend fun declineCall(id: String): CallView {
        declined.add(id)
        return recent.firstOrNull { it.id == id }
            ?.copy(state = CallState.ENDED, endReason = "declined")
            ?: CallView(id, CallDirection.INCOMING, "n1", "oak", CallState.ENDED, endReason = "declined")
    }

    override suspend fun cancelCall(id: String): CallView = throw NotImplementedError()

    override suspend fun endCall(id: String): CallView = throw NotImplementedError()

    override suspend fun calls(limit: Int) = recent

    override suspend fun markCallsSeen(networkId: String, nick: String) = Unit
}

private class PushFakeRingback : Ringback {
    val events = ArrayList<String>()
    override fun startOutgoing() {
        events.add("outgoing")
    }
    override fun startIncoming() {
        events.add("incoming")
    }
    override fun stop() {
        events.add("stop")
    }
}

private fun ringingData(
    callId: String = "c1",
    expiresAt: Long = 40_000L,
    userId: String = "acct1",
    createdAt: Long = 10_000L,
): Map<String, String> = mapOf(
    "category" to "call_ringing",
    "callId" to callId,
    "networkId" to "n1",
    "nick" to "oak",
    "createdAt" to createdAt.toString(),
    "expiresAt" to expiresAt.toString(),
    "userId" to userId,
    "apiOrigin" to "",
)

/** Notification decisions, missed-call emission and quick replies (Phase 8 items 4–5; FCM routing per se lives in `CallPushTest`). */
@OptIn(ExperimentalCoroutinesApi::class)
class CallIncomingUiTest {
    private fun center(
        backend: PushFakeBackend = PushFakeBackend(),
        clock: () -> Long = { 10_000L },
    ): Pair<CallCenter, PushFakeRingback> {
        val scope = TestScope(UnconfinedTestDispatcher())
        val ringback = PushFakeRingback()
        val center = CallCenter(backend, scope, clock, ringback)
        center.bind("acct1")
        return center to ringback
    }

    @Test
    fun notificationIdIsCallIdHash() {
        assertEquals("abc".hashCode(), CallNotificationPolicy.notificationId("abc"))
    }

    @Test
    fun timeoutUsesExpiresAt() {
        val call = CallView("c", CallDirection.INCOMING, "n", "oak", CallState.RINGING, expiresAt = 40_000L)
        assertEquals(30_000L, CallNotificationPolicy.ringingTimeoutMs(call, 10_000L))
        assertEquals(-1L, CallNotificationPolicy.ringingTimeoutMs(call, 40_001L))
    }

    @Test
    fun timeoutFallsBackToCreatedAtPlusThirtySeconds() {
        val call = CallView("c", CallDirection.INCOMING, "n", "oak", CallState.RINGING, createdAt = 10_000L)
        assertEquals(30_000L, CallNotificationPolicy.ringingTimeoutMs(call, 10_000L))
        assertEquals(0L, CallNotificationPolicy.ringingTimeoutMs(call, 40_000L))
    }

    @Test
    fun unknownDeadlineHasNoTimeoutButPosts() {
        val call = CallView("c", CallDirection.INCOMING, "n", "oak", CallState.RINGING)
        assertNull(CallNotificationPolicy.ringingTimeoutMs(call, 10_000L))
        assertTrue(CallNotificationPolicy.shouldPostRinging(call, 10_000L))
    }

    @Test
    fun expiredNeverPosts() {
        val call = CallView("c", CallDirection.INCOMING, "n", "oak", CallState.RINGING, expiresAt = 9_999L)
        assertFalse(CallNotificationPolicy.shouldPostRinging(call, 10_000L))
        val staleSocket = CallView("c", CallDirection.INCOMING, "n", "oak", CallState.RINGING, createdAt = 1L)
        assertFalse(CallNotificationPolicy.shouldPostRinging(staleSocket, 100_000L))
    }

    @Test
    fun fullScreenNeedsNoGrantBelowApi34() {
        assertTrue(CallNotificationPolicy.canUseFullScreenIntent(33) { error("must not be called") })
        assertTrue(CallNotificationPolicy.canUseFullScreenIntent(34) { true })
        assertFalse(CallNotificationPolicy.canUseFullScreenIntent(34) { false })
    }

    @Test
    fun appInFrontNeverLaunchesTheFullScreenActivity() {
        assertFalse(CallNotificationPolicy.useFullScreenIntent(33, appInForeground = true) { true })
        assertFalse(CallNotificationPolicy.useFullScreenIntent(34, appInForeground = true) { true })
        assertTrue(CallNotificationPolicy.useFullScreenIntent(33, appInForeground = false) { error("not asked below 34") })
        assertFalse(CallNotificationPolicy.useFullScreenIntent(34, appInForeground = false) { false })
    }

    @Test
    fun ringingPushCarriesExpiryForTheNotificationTimeout() = runTest {
        val backend = PushFakeBackend()
        val (center, tones) = center(backend)
        // The push-triggered reconcile re-reads ringing state; the fake server still rings.
        backend.recent = listOf(
            CallView("c1", CallDirection.INCOMING, "n1", "oak", CallState.RINGING, createdAt = 10_000L, expiresAt = 40_000L),
        )
        center.handlePush(ringingData())
        runCurrent()
        assertEquals(40_000L, center.incoming.value?.expiresAt)
        assertTrue(tones.events.contains("incoming"))
    }


    @Test
    fun unboundCenterIgnoresPushes() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher())
        val center = CallCenter(PushFakeBackend(), scope, { 10_000L }, PushFakeRingback())
        center.handlePush(ringingData())
        runCurrent()
        assertNull(center.incoming.value)
    }


    @Test
    fun missedPushEmitsMissedCall() = runTest {
        val (center, _) = center()
        var missed: CallView? = null
        val job = backgroundScope.launch { center.missedCalls.collect { missed = it } }
        runCurrent()
        center.handlePush(ringingData())
        runCurrent()
        center.handlePush(
            mapOf(
                "category" to "call_missed",
                "callId" to "c1",
                "networkId" to "n1",
                "buffer" to "oak",
                "title" to "oak",
                "body" to "Missed call",
                "userId" to "acct1",
                "apiOrigin" to "",
            ),
        )
        runCurrent()
        assertNull(center.incoming.value)
        assertEquals("c1", missed?.id)
        assertEquals("missed", missed?.endReason)
        job.cancel()
    }

    @Test
    fun socketEndedMissedFrameEmitsMissedCall() = runTest {
        val (center, _) = center()
        var missed: CallView? = null
        val job = backgroundScope.launch { center.missedCalls.collect { missed = it } }
        runCurrent()
        val ringing = CallView("c2", CallDirection.INCOMING, "n1", "oak", CallState.RINGING)
        center.onCallEvent("ringing", ringing)
        center.onCallEvent("ended", ringing.copy(state = CallState.ENDED, endReason = "missed"))
        runCurrent()
        assertNull(center.incoming.value)
        assertEquals("c2", missed?.id)
        job.cancel()
    }

    @Test
    fun expiredSocketRingingIsDropped() = runTest {
        val (center, tones) = center()
        val stale = CallView(
            "c3", CallDirection.INCOMING, "n1", "oak", CallState.RINGING,
            createdAt = 1_000L, expiresAt = 9_999L,
        )
        center.onCallEvent("ringing", stale)
        runCurrent()
        assertNull(center.incoming.value)
        assertFalse(tones.events.contains("incoming"))
        // A stale redelivery is dropped entirely, like an expired FCM push.
        assertTrue(center.recent.value.isEmpty())
    }

    @Test
    fun quickReplyDeclinesAndSends() = runTest {
        val backend = PushFakeBackend()
        val (center, _) = center(backend)
        val sent = ArrayList<Triple<String, String, String>>()
        CallQuickReplies.declineAndReply(
            center,
            send = { net, target, body -> sent.add(Triple(net, target, body)) },
            callId = "c9",
            networkId = "n1",
            nick = "oak",
            text = "Can’t talk now, message me",
        )
        assertEquals(listOf("c9"), backend.declined)
        assertEquals(listOf(Triple("n1", "oak", "Can’t talk now, message me")), sent)
    }
}
