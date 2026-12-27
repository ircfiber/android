package com.kevinpostal.fiberirc.data.voice

import android.content.SharedPreferences
import android.media.AudioFormat
import io.livekit.android.audio.AudioBufferCallback
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Only local choices. Neither permission grants nor an armed microphone survive a session. */
internal data class VoiceMedia(
    val muteOnJoin: Boolean = true,
    val cameraOnJoin: Boolean = false,
    val front: Boolean = true,
    val input: Float = 1f,
    val pushToTalk: Boolean = false,
    val key: String = "Space",
    val delayMs: Int = 0,
    val shareVolume: Float = 1f,
    val shareMuted: Boolean = false,
    val hidden: Boolean = false,
    val mutedAccounts: Set<String> = emptySet(),
) {
    fun save(p: SharedPreferences, id: String) = p.edit()
        .putBoolean("$id.muteOnJoin", muteOnJoin).putBoolean("$id.cameraOnJoin", cameraOnJoin)
        .putBoolean("$id.front", front).putFloat("$id.input", input)
        .putBoolean("$id.focusedPTT", pushToTalk).putString("$id.key", key).putInt("$id.delay", delayMs)
        .putFloat("$id.shareVolume", shareVolume).putBoolean("$id.shareMuted", shareMuted)
        .putBoolean("$id.hidden", hidden).putStringSet("$id.mutedAccounts", mutedAccounts).apply()

    companion object {
        fun load(p: SharedPreferences, id: String) = VoiceMedia(
            p.getBoolean("$id.muteOnJoin", true), p.getBoolean("$id.cameraOnJoin", false),
            p.getBoolean("$id.front", true), p.getFloat("$id.input", 1f).finiteVolume(1f),
            p.getBoolean("$id.focusedPTT", false), p.getString("$id.key", null) ?: "Space",
            p.getInt("$id.delay", 0).coerceIn(0, 1000), p.getFloat("$id.shareVolume", 1f).finiteVolume(2f),
            p.getBoolean("$id.shareMuted", false), p.getBoolean("$id.hidden", false),
            p.getStringSet("$id.mutedAccounts", emptySet()).orEmpty(),
        )
    }
}

/** LiveKit dispatches this before sending captured PCM to WebRTC. Default to silence, including unknown formats. */
internal class VoiceInputGate : AudioBufferCallback {
    @Volatile var gain = 0f
    @Volatile var format = "Not capturing"
        private set
    private var rate = 0
    private var channels = 0
    override fun onBuffer(buffer: ByteBuffer, audioFormat: Int, channelCount: Int, sampleRate: Int,
                          bytesRead: Int, captureTimeNs: Long): Long {
        if (channels != channelCount || rate != sampleRate) {
            channels = channelCount; rate = sampleRate
            format = "$channels ch · $rate Hz"
        }
        val level = gain
        if (level >= 1f) return captureTimeNs
        val size = minOf(buffer.limit(), bytesRead)
        if (level <= 0f || audioFormat != AudioFormat.ENCODING_PCM_16BIT) {
            for (i in 0 until size) buffer.put(i, 0)
        } else {
            val order = buffer.order()
            buffer.order(ByteOrder.nativeOrder())
            for (i in 0 until size - 1 step 2) buffer.putShort(i, (buffer.getShort(i) * level).toInt().toShort())
            buffer.order(order)
        }
        return captureTimeNs
    }
}

internal data class VoiceRecovery(val roomId: String, val previous: String?, val until: Long,
                                 val deafened: Boolean, val retryAfter: Long = 0L)

internal fun VoiceState.maySpeakNow(): Boolean {
    val s = session ?: return false
    val current = snapshot ?: return false
    val policy = current.rooms.firstOrNull { it.id == s.roomId } ?: return false
    return current.enabled && current.available && phase == "connected" && !pending && s.ownedByThisClient &&
        s.status == VoiceSessionStatus.CONNECTED && s.canSpeak && !s.serverMuted && !policy.closed && policy.canSpeak
}

internal fun VoiceState.mayPublish(screen: Boolean): Boolean {
    if (!maySpeakNow()) return false
    val policy = snapshot?.rooms?.firstOrNull { it.id == session?.roomId } ?: return false
    return if (screen) policy.screenShareAllowed && policy.browser?.running != true else policy.cameraAllowed
}
