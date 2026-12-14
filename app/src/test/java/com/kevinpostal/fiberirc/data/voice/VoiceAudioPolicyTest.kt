package com.kevinpostal.fiberirc.data.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceAudioPolicyTest {
    @Test fun profileTableMatchesMobilePolicy() {
        assertEquals(VoiceAudioPolicy(true, true, true, 64_000, true, true), VoiceAudioPolicy.policy(VoiceAudioProfile.SPEECH))
        assertEquals(VoiceAudioPolicy(true, false, false, 64_000, true, true), VoiceAudioPolicy.policy(VoiceAudioProfile.NATURAL))
        assertEquals(VoiceAudioPolicy(false, false, false, 128_000, false, true), VoiceAudioPolicy.policy(VoiceAudioProfile.MUSIC))
    }
    @Test fun naturalPolicyReachesActualLiveKitCaptureAndPublishOptions() {
        val policy = VoiceAudioPolicy.policy(parseVoiceAudioProfile("natural"))
        val capture = policy.captureOptions()
        val publish = policy.publishOptions()
        assertTrue(capture.echoCancellation)
        assertFalse(capture.noiseSuppression)
        assertFalse(capture.autoGainControl)
        assertFalse(capture.highPassFilter)
        assertEquals(64_000, publish.audioBitrate)
        assertTrue(publish.dtx)
        assertTrue(publish.red)
    }
    @Test fun deafenedOrUnauthorizedParticipantsNeverReceiveRegardlessOfGain() {
        assertEquals(1f, effectiveVoiceVolume(.5f, 2f), 0f)
        assertTrue(voiceMayReceive(deafened = false, authorized = true))
        assertFalse(voiceMayReceive(deafened = true, authorized = true))
        assertFalse(voiceMayReceive(deafened = false, authorized = false))
    }
    @Test fun unknownStoredProfilesUseSpeech() {
        listOf(null, "bogus", "", "NATURAL").forEach { assertEquals(VoiceAudioProfile.SPEECH, parseVoiceAudioProfile(it)) }
        assertEquals(VoiceAudioProfile.NATURAL, parseVoiceAudioProfile("natural"))
        assertEquals(VoiceAudioProfile.MUSIC, parseVoiceAudioProfile("music"))
    }
    @Test fun participantGainMultipliesMasterAndClamps() {
        assertEquals(1f, effectiveVoiceVolume(.5f, 2f), 0f)
        assertEquals(2f, effectiveVoiceVolume(1f, 2f), 0f)
        assertEquals(2f, effectiveVoiceVolume(3f, 8f), 0f)
        assertEquals(0f, effectiveVoiceVolume(-1f, 2f), 0f)
        assertEquals(0f, effectiveVoiceVolume(1f, -1f), 0f)
        assertEquals(0f, effectiveVoiceVolume(Float.NaN, 1f), 0f)
    }
    @Test fun rmsUsesOnlyTheValidSamples() {
        assertEquals(0f, rmsLevel(ShortArray(16), 16), 0f)
        assertEquals(1f, rmsLevel(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE), 2), .0001f)
        assertEquals(0f, rmsLevel(shortArrayOf(0, Short.MAX_VALUE), 1), 0f)
        assertEquals(0f, rmsLevel(shortArrayOf(1), 0), 0f)
    }
    @Test fun membershipCuesAreDroppedRatherThanQueued() {
        var cues = 0
        fun event(enabled: Boolean = true, deafened: Boolean = false, volume: Float = 1f, playing: Boolean = false, phase: String = "connected") {
            if (shouldPlayMembershipCue(enabled, deafened, volume, playing, phase)) cues++
        }
        event(); assertEquals(1, cues)
        event(deafened = true); event(enabled = false); event(volume = 0f); event(playing = true)
        event(phase = "connecting"); event(phase = "disconnected"); event(phase = "reconnecting")
        assertEquals(1, cues)
    }
    @Test fun microphoneTestRequiresEverySafetyCondition() {
        assertTrue(micTestEligible(true, true, false, true, true))
        assertFalse(micTestEligible(false, true, false, true, true))
        assertFalse(micTestEligible(true, false, false, true, true))
        assertFalse(micTestEligible(true, true, true, true, true))
        assertFalse(micTestEligible(true, true, false, false, true))
        assertFalse(micTestEligible(true, true, false, true, false))
    }
}
