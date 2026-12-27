package com.kevinpostal.fiberirc.data.voice

import kotlinx.coroutines.*

internal interface VoiceLevelCapture {
    suspend fun readLevel(): Float
    fun close()
}

/** Main-thread confined lifetime; close() releases hardware synchronously even during a suspended read. */
internal class VoiceMicTestSession(
    private val scope: CoroutineScope, private val level: (Float?) -> Unit, private val failed: (Exception) -> Unit,
) {
    private var capture: VoiceLevelCapture? = null
    private var job: Job? = null
    val active: Boolean get() = capture != null

    fun start(input: VoiceLevelCapture) {
        stop()
        capture = input
        level(0f)
        job = scope.launch {
            try {
                withTimeout(30_000) {
                    while (isActive && capture === input) {
                        val value = input.readLevel()
                        if (capture !== input) break
                        level(value)
                        delay(100)
                    }
                }
            } catch (_: TimeoutCancellationException) {
                // Never leave the local monitor running unattended.
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed(e) }
            finally { if (capture === input) stop() }
        }
    }
    fun updateEligibility(eligible: Boolean) { if (!eligible) stop() }
    fun stop() {
        job?.cancel(); job = null
        val input = capture; capture = null
        input?.close()
        level(null)
    }
}
