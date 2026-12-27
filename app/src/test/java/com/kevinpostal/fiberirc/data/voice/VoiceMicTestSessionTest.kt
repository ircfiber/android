package com.kevinpostal.fiberirc.data.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceMicTestSessionTest {
    private class Capture : VoiceLevelCapture {
        var releases = 0
        var reads = 0
        override suspend fun readLevel(): Float { reads++; return .5f }
        override fun close() { releases++ }
    }
    @Test fun emitsLocalLevelsAndReleasesAtThirtySeconds() = runTest {
        val levels = mutableListOf<Float?>()
        val input = Capture()
        val test = VoiceMicTestSession(this, { levels += it }, { throw it })
        test.start(input); runCurrent()
        assertTrue(test.active); assertEquals(.5f, levels.last()!!, 0f)
        advanceTimeBy(30_000); runCurrent()
        assertFalse(test.active); assertNull(levels.last()); assertEquals(1, input.releases)
        assertEquals(300, input.reads)
    }
    @Test fun everyIneligibleTransitionStopsAndReleasesCapture() = runTest {
        val transitions = listOf(
            listOf(false, true, false, true, true), // leave/reconnect
            listOf(true, false, false, true, true), // unmute
            listOf(true, true, true, true, true), // deafen
            listOf(true, true, false, false, true), // permission lost
            listOf(true, true, false, true, false), // background
        )
        for (state in transitions) {
            val input = Capture()
            val test = VoiceMicTestSession(this, {}, { throw it })
            test.start(input); runCurrent()
            test.updateEligibility(micTestEligible(state[0], state[1], state[2], state[3], state[4]))
            assertFalse(test.active); assertEquals(1, input.releases)
            runCurrent(); assertEquals(1, input.releases)
        }
    }
    @Test fun microphoneAuthorizationInFlightExcludesTestEvenWhileStillMuted() = runTest {
        val transitions = Mutex()
        val grant = CompletableDeferred<Unit>()
        val operation = launch { transitions.withLock { grant.await() } }
        runCurrent()
        assertTrue(transitions.isLocked)
        assertFalse(micTestEligible(true, true, false, true, true, busy = transitions.isLocked))
        grant.complete(Unit); operation.join()
        assertTrue(micTestEligible(true, true, false, true, true, busy = transitions.isLocked))
        assertFalse("Pending room changes also exclude capture", micTestEligible(true, true, false, true, true, busy = true))
    }
    @Test fun stopDuringSuspendedReadReleasesCaptureAndDropsLateLevel() = runTest {
        val read = CompletableDeferred<Float>()
        var releases = 0
        val levels = mutableListOf<Float?>()
        val input = object : VoiceLevelCapture {
            override suspend fun readLevel() = read.await()
            override fun close() { releases++ }
        }
        val test = VoiceMicTestSession(this, { levels += it }, { throw it })
        test.start(input); runCurrent(); test.stop()
        assertFalse(test.active); assertEquals(1, releases); assertNull(levels.last())
        read.complete(1f); runCurrent()
        assertNull(levels.last()); assertEquals(1, releases)
    }
    @Test fun captureFailureReleasesAndReportsWithoutPublishing() = runTest {
        var releases = 0
        var failures = 0
        val input = object : VoiceLevelCapture {
            override suspend fun readLevel(): Float = error("device lost")
            override fun close() { releases++ }
        }
        val test = VoiceMicTestSession(this, {}, { failures++ })
        test.start(input); runCurrent()
        assertFalse(test.active); assertEquals(1, failures); assertEquals(1, releases)
    }
}
