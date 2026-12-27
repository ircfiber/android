package com.kevinpostal.fiberirc.data.calls

import com.kevinpostal.fiberirc.data.people.ContactRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun frame(
    id: String,
    direction: String = "incoming",
    state: String = "ringing",
    endReason: String = "",
    roomId: String? = null,
    createdAt: Long = 1_000L,
): JsonObject = buildJsonObject {
    put("id", id)
    put("direction", direction)
    put("networkId", "n1")
    put("nick", "oak")
    put("state", state)
    put("endReason", endReason)
    if (roomId != null) put("roomId", roomId)
    put("createdAt", createdAt)
}

private class FakeBackend(
    var startAnswer: CallView? = null,
    var startError: CallError? = null,
    var reachable: Boolean = true,
    var beforeStartReply: () -> Unit = {},
    var answerError: CallError? = null,
    var recentCalls: List<CallView> = emptyList(),
) : CallBackend {
    val started = ArrayList<Pair<String, String>>()
    val answered = ArrayList<String>()
    val declined = ArrayList<String>()
    val cancelled = ArrayList<String>()
    val ended = ArrayList<String>()
    val seen = ArrayList<ContactRef>()

    override suspend fun callAvailability(contacts: List<ContactRef>) =
        CallAvailability(available = if (reachable) contacts else emptyList())

    override suspend fun startCall(networkId: String, nick: String): CallView {
        started.add(networkId to nick)
        beforeStartReply()
        startError?.let { throw CallException(it, "nope") }
        return startAnswer!!
    }

    override suspend fun answerCall(id: String): CallView {
        answered.add(id)
        answerError?.let { throw CallException(it, "nope") }
        return (recentCalls.firstOrNull { it.id == id } ?: startAnswer!!.copy(id = id))
            .copy(state = CallState.ACTIVE, roomId = "room-$id")
    }

    override suspend fun declineCall(id: String): CallView {
        declined.add(id)
        return recentCalls.firstOrNull { it.id == id }!!.copy(state = CallState.ENDED, endReason = "declined")
    }

    override suspend fun cancelCall(id: String): CallView {
        cancelled.add(id)
        return recentCalls.firstOrNull { it.id == id }!!.copy(state = CallState.ENDED, endReason = "cancelled")
    }

    override suspend fun endCall(id: String): CallView {
        ended.add(id)
        return recentCalls.firstOrNull { it.id == id }!!.copy(state = CallState.ENDED, endReason = "completed")
    }

    override suspend fun calls(limit: Int) = recentCalls

    override suspend fun markCallsSeen(networkId: String, nick: String) {
        seen.add(ContactRef(networkId, nick))
    }
}

private class FakeVoice : CallVoice {
    var joined = ArrayList<String>()
    var left = ArrayList<String>()
    var sessionId: String? = null
    var onRefresh: () -> Unit = {}
    var failNextJoin = false
    private val _room = MutableStateFlow<String?>(null)
    val rooms: StateFlow<String?> = _room.asStateFlow()

    override fun currentSessionId() = sessionId
    override suspend fun join(roomId: String, replacing: String?) {
        if (failNextJoin) {
            failNextJoin = false
            throw IllegalStateException("join failed")
        }
        sessionId = "joined-$roomId"
        joined.add(roomId)
        _room.value = roomId
    }

    override suspend fun leave(roomId: String) {
        left.add(roomId)
        if (_room.value == roomId) _room.value = null
    }

    override suspend fun refresh() = onRefresh()
    override fun currentRoomId() = _room.value
}

private class FakeRingback : Ringback {
    val events = ArrayList<String>()
    override fun startOutgoing() {
        events.add("outgoing")
    }
    override fun stop() {
        events.add("stop")
    }
}

/** Scripted call-frame sequences: state, API calls made, and voice join/leave. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCenterTest {
    private fun center(
        backend: FakeBackend,
        voice: FakeVoice = FakeVoice(),
        ringback: FakeRingback = FakeRingback(),
        clock: () -> Long = { 10_000L },
    ): Triple<CallCenter, FakeVoice, FakeRingback> {
        val scope = TestScope(UnconfinedTestDispatcher())
        val center = CallCenter(backend, scope, clock, ringback)
        center.bind("acct1")
        center.voice = voice
        return Triple(center, voice, ringback)
    }

    @Test
    fun lostAvailabilityPreventsDialAndRingback() = runTest {
        val backend = FakeBackend(reachable = false)
        val (center, _, tones) = center(backend)
        center.start("n1", "oak")
        assertTrue(backend.started.isEmpty())
        assertEquals(CallError.UNAVAILABLE, center.lastError.value)
        assertTrue("outgoing" !in tones.events)
    }

    @Test
    fun anEndOvertakingTheDialReplyCannotRestartRinging() = runTest {
        val ringing = parseCallView(frame("dial", direction = "outgoing"))!!
        val backend = FakeBackend(startAnswer = ringing)
        val (center, _, tones) = center(backend)
        backend.beforeStartReply = { center.onCallEvent("ended", ringing.copy(state = CallState.ENDED)) }
        center.start("n1", "oak")
        assertNull(center.outgoing.value)
        assertNull(center.localIntent.value)
        assertTrue("outgoing" !in tones.events)
    }

    @Test
    fun outgoingAnsweredEndedJoinsAndLeavesVoice() = runTest {
        val ringing = parseCallView(frame("c1", direction = "outgoing"))!!
        val backend = FakeBackend(startAnswer = ringing)
        val (center, voice, tones) = center(backend)
        center.start("n1", "oak")
        assertEquals(ringing, center.outgoing.value)
        assertEquals("outgoing", tones.events.last())
        center.onCallEvent("answered", ringing.copy(state = CallState.ACTIVE, roomId = "room1"))
        assertEquals(CallState.ACTIVE, center.active.value?.state)
        assertEquals(listOf("room1"), voice.joined)
        center.onVoiceSessionChanged("room1")
        center.onCallEvent("ended", ringing.copy(state = CallState.ENDED, endReason = "completed", roomId = "room1"))
        assertNull(center.active.value)
        assertEquals(listOf("room1"), voice.left)
    }

    @Test
    fun retryNeverReplacesANewSessionDiscoveredDuringRefresh() = runTest {
        val incoming = parseCallView(frame("handoff"))!!
        val backend = FakeBackend(recentCalls = listOf(incoming))
        val (center, voice, _) = center(backend)
        voice.sessionId = "original"
        voice.failNextJoin = true
        voice.onRefresh = { if (!voice.failNextJoin) voice.sessionId = "other-device" }
        center.answer(incoming.id)
        assertEquals("other-device", voice.sessionId)
        assertTrue(voice.joined.isEmpty())
        assertEquals(listOf(incoming.id), backend.ended)
        assertEquals(CallError.IN_PROGRESS, center.lastError.value)
    }

    @Test
    fun staleRoomCanRetryWithoutChangingTheApprovedSession() = runTest {
        val incoming = parseCallView(frame("refresh"))!!
        val backend = FakeBackend(recentCalls = listOf(incoming))
        val (center, voice, _) = center(backend)
        voice.sessionId = "original"
        voice.failNextJoin = true
        center.answer(incoming.id)
        assertEquals(listOf("room-refresh"), voice.joined)
        assertTrue(backend.ended.isEmpty())
    }

    @Test
    fun reconnectPicksUpMissedAnswerAndEndForOwnIntentOnly() = runTest {
        val ringing = parseCallView(frame("mine", direction = "outgoing"))!!
        val backend = FakeBackend(startAnswer = ringing)
        val (center, voice, _) = center(backend)
        center.start("n1", "oak")
        val active = ringing.copy(state = CallState.ACTIVE, roomId = "private")
        backend.recentCalls = listOf(active)
        center.reconcile()
        center.reconcile()
        assertEquals(listOf("private"), voice.joined)
        backend.recentCalls = listOf(active.copy(state = CallState.ENDED, endReason = "completed"))
        center.reconcile()
        assertEquals(listOf("private"), voice.left)
        assertNull(center.localIntent.value)
        backend.recentCalls = listOf(ringing)
        center.reconcile()
        assertNull(center.outgoing.value)
    }

    @Test
    fun incomingAnsweredElsewhereClearsWithoutJoining() = runTest {
        val backend = FakeBackend()
        val (center, voice, _) = center(backend)
        val ringing = parseCallView(frame("c9"))!!
        center.onCallEvent("ringing", ringing)
        assertEquals(ringing, center.incoming.value)
        // The answer came from another device (no local intent): no voice join.
        center.onCallEvent("answered", ringing.copy(state = CallState.ACTIVE, roomId = "room9"))
        assertNull(center.incoming.value)
        assertEquals(CallState.ACTIVE, center.active.value?.state)
        assertTrue(voice.joined.isEmpty())
        center.onCallEvent("ended", ringing.copy(state = CallState.ENDED, endReason = "completed", roomId = "room9"))
        assertNull(center.active.value)
    }

    @Test
    fun missedIncomingToastAndSeen() = runTest {
        val backend = FakeBackend()
        val (center, _, _) = center(backend)
        val ringing = parseCallView(frame("c2"))!!
        center.onCallEvent("ringing", ringing)
        center.onCallEvent("ended", ringing.copy(state = CallState.ENDED, endReason = "missed"))
        assertNull(center.incoming.value)
        assertEquals(1, center.recent.value.size)
        center.markSeen(listOf(ContactRef("n1", "oak")))
        assertTrue(center.recent.value.single().seen)
        assertEquals(listOf(ContactRef("n1", "oak")), backend.seen)
    }

    @Test
    fun busyErrorSetsLastErrorAndToasts() = runTest {
        val backend = FakeBackend(startError = CallError.BUSY)
        val (center, _, _) = center(backend)
        var toasted: String? = null
        val job = backgroundScope.launch { center.toasts.collect { toasted = it } }
        runCurrent()
        center.start("n1", "oak")
        runCurrent()
        assertEquals(CallError.BUSY, center.lastError.value)
        assertNull(center.outgoing.value)
        assertEquals("oak is on another call", toasted)
        job.cancel()
    }

    @Test
    fun dropWatcherEndsCallWhenVoiceLeavesRoom() = runTest {
        val backend = FakeBackend()
        val (center, voice, _) = center(backend)
        val active = parseCallView(frame("c3", state = "active", roomId = "room3"))!!
        backend.recentCalls = listOf(active)
        center.onCallEvent("answered", active)
        center.onVoiceSessionChanged("room3")
        center.onVoiceSessionChanged(null)
        assertEquals(listOf("c3"), backend.ended)
        assertEquals("room3", voice.left.singleOrNull() ?: "room3")
    }

    @Test
    fun unknownStateFramesAreDropped() = runTest {
        val backend = FakeBackend()
        val (center, _, _) = center(backend)
        center.onCallFrame("ringing", frame("cx", state = "levitating"))
        center.onCallFrame("ringing", frame("cx", direction = "sideways"))
        assertNull(center.incoming.value)
        assertTrue(center.recent.value.isEmpty())
    }

    @Test
    fun reconcileRebuildsFromServerList() = runTest {
        val active = parseCallView(frame("ca", direction = "outgoing", state = "active", roomId = "r"))!!
        val ringing = parseCallView(frame("cr", state = "ringing"))!!
        val backend = FakeBackend(recentCalls = listOf(active, ringing))
        val (center, _, _) = center(backend)
        center.reconcile()
        assertEquals("cr", center.incoming.value?.id)
        assertNull(center.outgoing.value)
        assertEquals("ca", center.active.value?.id)
        assertEquals(2, center.recent.value.size)
    }

    @Test
    fun answerRoutesThroughAnsweredEvent() = runTest {
        val ringing = parseCallView(frame("c5"))!!
        val backend = FakeBackend(recentCalls = listOf(ringing))
        val (center, voice, _) = center(backend)
        center.onCallEvent("ringing", ringing)
        center.answer("c5")
        assertEquals(listOf("c5"), backend.answered)
        assertEquals("c5", center.localIntent.value)
        assertEquals(CallState.ACTIVE, center.active.value?.state)
        // Local intent auto-joins voice.
        assertEquals(listOf("room-c5"), voice.joined)
    }

    @Test
    fun theSocketEchoOfOurAnswerDoesNotJoinVoiceTwice() = runTest {
        val ringing = parseCallView(frame("c6"))!!
        val backend = FakeBackend(recentCalls = listOf(ringing))
        val (center, voice, _) = center(backend)
        center.onCallEvent("ringing", ringing)
        center.answer("c6")
        center.onCallEvent("answered", center.active.value!!)
        assertEquals(listOf("room-c6"), voice.joined)
    }
}

/** FCM data routing into the call state machine (Phase 8 presents the UI on top). */
@OptIn(ExperimentalCoroutinesApi::class)
class CallPushTest {
    private fun center(clock: () -> Long = { 10_000L }): Pair<CallCenter, FakeBackend> {
        val backend = FakeBackend()
        val scope = TestScope(UnconfinedTestDispatcher())
        val center = CallCenter(backend, scope, clock, FakeRingback())
        center.bind("acct1")
        return center to backend
    }

    private fun ringing(
        callId: String = "c1",
        userId: String = "acct1",
        expiresAt: String = "99999",
    ) = mapOf(
        "category" to "call_ringing",
        "callId" to callId,
        "networkId" to "n1",
        "nick" to "oak",
        "createdAt" to "9000",
        "expiresAt" to expiresAt,
        "userId" to userId,
        "apiOrigin" to "https://ircfiber.com",
    )

    @Test
    fun ringingPushShowsIncomingAndReconciles() = runTest {
        val (center, backend) = center()
        backend.recentCalls = listOf(parseCallView(frame("c1"))!!)
        center.handlePush(ringing())
        assertEquals("c1", center.incoming.value?.id)
        assertEquals("c1", center.recent.value.first().id)
    }

    @Test
    fun userIdMismatchIsIgnored() = runTest {
        val (center, _) = center()
        center.handlePush(ringing(userId = "someone-else"))
        assertNull(center.incoming.value)
        assertTrue(center.recent.value.isEmpty())
    }

    @Test
    fun expiredRingingNeverShows() = runTest {
        val (center, _) = center()
        center.handlePush(ringing(expiresAt = "5000"))
        assertNull(center.incoming.value)
        assertTrue(center.recent.value.isEmpty())
    }

    @Test
    fun endedAndMissedPushesClear() = runTest {
        val (center, _) = center()
        center.handlePush(ringing())
        center.handlePush(
            mapOf(
                "category" to "call_ended", "callId" to "c1",
                "endReason" to "declined", "userId" to "acct1",
            ),
        )
        assertNull(center.incoming.value)
        assertEquals("declined", center.recent.value.single().endReason)
        center.handlePush(ringing(callId = "c2"))
        center.handlePush(
            mapOf(
                "category" to "call_missed", "callId" to "c2",
                "networkId" to "n1", "buffer" to "elm", "userId" to "acct1",
            ),
        )
        assertEquals("missed", center.recent.value.first { it.id == "c2" }.endReason)
    }

    @Test
    fun unknownCategoriesAreIgnored() = runTest {
        val (center, _) = center()
        center.handlePush(mapOf("category" to "buffer_msg", "userId" to "acct1"))
        assertTrue(center.recent.value.isEmpty())
    }
}

/** `callLabel` and `callErrorText` against the web `hub.calls.*` strings. */
class CallLabelsTest {
    private fun call(endReason: String, direction: CallDirection = CallDirection.INCOMING) =
        CallView("c1", direction, "n1", "Oak", CallState.ENDED, endReason, null, 1_000_000, 1_000_000, 1_075_000, false)

    @Test
    fun labelsMatchWebTable() {
        assertEquals(CallLabel("Ringing…", false, false), callLabel(call("").copy(state = CallState.RINGING), "Oak"))
        assertEquals(CallLabel("On a call", false, false), callLabel(call("").copy(state = CallState.ACTIVE), "Oak"))
        assertEquals(CallLabel("Call · 1m 15s", false, false), callLabel(call("completed"), "Oak", now = 2_000_000))
        assertEquals("Call · 45s", callLabel(call("completed", CallDirection.OUTGOING).copy(endedAt = 1_045_000), "Oak", now = 2_000_000).text)
        assertEquals(CallLabel("Missed call from Oak", true, true), callLabel(call("missed"), "Oak"))
        assertEquals(CallLabel("Oak didn’t answer", false, true), callLabel(call("missed", CallDirection.OUTGOING), "Oak"))
        assertEquals(CallLabel("You declined a call from Oak", false, true), callLabel(call("declined"), "Oak"))
        assertEquals(CallLabel("Oak declined", false, true), callLabel(call("declined", CallDirection.OUTGOING), "Oak"))
        assertEquals(CallLabel("Missed call from Oak", true, true), callLabel(call("cancelled"), "Oak"))
        assertEquals(CallLabel("Cancelled call", false, true), callLabel(call("cancelled", CallDirection.OUTGOING), "Oak"))
        assertEquals(CallLabel("Missed call from Oak", true, true), callLabel(call("busy"), "Oak"))
        assertEquals(CallLabel("Oak was on another call", false, true), callLabel(call("busy", CallDirection.OUTGOING), "Oak"))
        assertEquals(CallLabel("Call failed", false, false), callLabel(call("failed"), "Oak"))
        assertEquals(CallLabel("Call failed", false, false), callLabel(call("failed", CallDirection.OUTGOING), "Oak"))
    }

    @Test
    fun errorStrings() {
        assertEquals("Oak can’t take calls right now", callErrorText(CallError.UNAVAILABLE, "Oak"))
        assertEquals("Oak is on another call", callErrorText(CallError.BUSY, "Oak"))
        assertEquals("Leave your current call first", callErrorText(CallError.IN_PROGRESS, "Oak"))
        assertEquals("Too many calls, try again in a minute", callErrorText(CallError.RATE_LIMITED, "Oak"))
        assertEquals("Call failed", callErrorText(CallError.FAILED, "Oak"))
        assertEquals("Call failed", callErrorText(CallError.NOT_RINGING, "Oak"))
    }
}
