package com.kevinpostal.fiberirc.data.voice

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.*

/** Local level-only capture. Never passes samples to LiveKit, a file, or an output device. */
internal class VoiceMicTest(scope: CoroutineScope, level: (Float?) -> Unit, failed: (Exception) -> Unit) {
    private val session = VoiceMicTestSession(scope, level, failed)

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        stop()
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Microphone test is unavailable on this device" }
        val input = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16_000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6_400))
        val capture = MicrophoneCapture(input)
        try {
            check(input.state == AudioRecord.STATE_INITIALIZED) { "Microphone test could not open the microphone" }
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone test could not start" }
            session.start(capture)
        } catch (e: Exception) { capture.close(); throw e }
    }
    fun updateEligibility(eligible: Boolean) { session.updateEligibility(eligible) }
    fun stop() { session.stop() }

    private class MicrophoneCapture(private val input: AudioRecord) : VoiceLevelCapture {
        private val samples = ShortArray(1_600)
        private var closed = false
        override suspend fun readLevel(): Float = withContext(Dispatchers.Default) {
            synchronized(this@MicrophoneCapture) {
                if (closed) return@withContext 0f
                val count = input.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)
                check(count >= 0) { "Microphone test was interrupted" }
                rmsLevel(samples, count)
            }
        }
        override fun close() {
            synchronized(this) {
                if (closed) return
                closed = true
                runCatching { input.stop() }
                input.release()
            }
        }
    }
}
