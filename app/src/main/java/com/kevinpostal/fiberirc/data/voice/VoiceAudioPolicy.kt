package com.kevinpostal.fiberirc.data.voice

import kotlin.math.sqrt

internal enum class VoiceAudioProfile(val value: String) { SPEECH("speech"), NATURAL("natural"), MUSIC("music") }

internal data class VoiceAudioPolicy(
    val echoCancellation: Boolean, val noiseSuppression: Boolean, val autoGainControl: Boolean,
    val maxBitrate: Int, val dtx: Boolean, val red: Boolean,
) {
    companion object {
        private val speech = VoiceAudioPolicy(true, true, true, 64_000, true, true)
        private val natural = VoiceAudioPolicy(true, false, false, 64_000, true, true)
        private val music = VoiceAudioPolicy(false, false, false, 128_000, false, true)
        fun policy(profile: VoiceAudioProfile): VoiceAudioPolicy = when (profile) {
            VoiceAudioProfile.SPEECH -> speech
            VoiceAudioProfile.NATURAL -> natural
            VoiceAudioProfile.MUSIC -> music
        }
    }
}

internal fun parseVoiceAudioProfile(raw: String?): VoiceAudioProfile =
    VoiceAudioProfile.entries.firstOrNull { it.value == raw } ?: VoiceAudioProfile.SPEECH

internal fun effectiveVoiceVolume(master: Float, participant: Float): Float =
    if (!master.isFinite() || !participant.isFinite()) 0f
    else (master.coerceAtLeast(0f) * participant.coerceAtLeast(0f)).coerceIn(0f, 2f)

internal fun voiceMayReceive(deafened: Boolean, authorized: Boolean) = !deafened && authorized

internal fun Float.finiteVolume(max: Float): Float = if (isFinite()) coerceIn(0f, max) else 0f

internal fun rmsLevel(samples: ShortArray, count: Int): Float {
    val size = count.coerceIn(0, samples.size)
    if (size == 0) return 0f
    var sum = 0.0
    for (i in 0 until size) {
        val sample = samples[i].toDouble() / 32768.0
        sum += sample * sample
    }
    return sqrt(sum / size).toFloat().coerceIn(0f, 1f)
}

internal fun shouldPlayMembershipCue(enabled: Boolean, deafened: Boolean, volume: Float, playing: Boolean, phase: String) =
    enabled && !deafened && volume > 0f && !playing && phase == "connected"

internal fun micTestEligible(
    connected: Boolean, muted: Boolean, deafened: Boolean, permission: Boolean, visible: Boolean, busy: Boolean = false,
) = connected && muted && !deafened && permission && visible && !busy
