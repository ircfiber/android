package com.kevinpostal.fiberirc.data.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/** Uses the existing communication route, without taking focus or changing audio mode. */
internal class VoiceMembershipSounds(private val scope: CoroutineScope) {
    private var track: AudioTrack? = null
    private var completion: Job? = null
    val playing: Boolean get() = track != null

    fun play(join: Boolean, volume: Float) {
        if (playing) return
        val pcm = if (join) joinPcm else leavePcm
        val output = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        track = output
        try {
            check(output.write(pcm, 0, pcm.size) == pcm.size)
            output.setVolume(volume.finiteVolume(1f))
            output.play()
            completion = scope.launch { delay(240); stop() }
        } catch (e: Exception) { stop(); throw e }
    }
    fun setVolume(volume: Float) { track?.setVolume(volume.finiteVolume(1f)) }
    fun stop() {
        completion?.cancel(); completion = null
        val output = track; track = null
        if (output != null) {
            runCatching { output.stop() }
            output.release()
        }
    }
    private companion object {
        const val SAMPLE_RATE = 48_000
        val joinPcm = render(523.25, 783.99)
        val leavePcm = render(783.99, 523.25)
        fun render(first: Double, second: Double): ShortArray {
            val noteSamples = SAMPLE_RATE * 120 / 1000
            val attackSamples = SAMPLE_RATE * 8 / 1000
            return ShortArray(noteSamples * 2) { index ->
                val sample = index % noteSamples
                val envelope = if (sample < attackSamples) sample.toDouble() / attackSamples
                    else (noteSamples - sample).toDouble() / (noteSamples - attackSamples)
                val frequency = if (index < noteSamples) first else second
                (sin(2 * PI * frequency * sample / SAMPLE_RATE) * envelope * .12 * Short.MAX_VALUE).toInt().toShort()
            }
        }
    }
}
