package com.kevinpostal.fiberirc.data.voice

import io.livekit.android.room.participant.AudioTrackPublishOptions
import io.livekit.android.room.track.LocalAudioTrackOptions

internal fun VoiceAudioPolicy.captureOptions() = LocalAudioTrackOptions(
    echoCancellation = echoCancellation, noiseSuppression = noiseSuppression,
    autoGainControl = autoGainControl, highPassFilter = false, typingNoiseDetection = false,
)

internal fun VoiceAudioPolicy.publishOptions() = AudioTrackPublishOptions(
    audioBitrate = maxBitrate, dtx = dtx, red = red,
)
