package com.kevinpostal.fiberirc.data.voice

import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Pure voice-video helpers (Phase 7): grid sizing, spotlight/mini-player track choice, the
 * copy-invite URL, directory join eligibility, and the camera-on ordering gate. Ports
 * `lib/voiceRoomExtras.ts` (`bestVoiceGrid` simplified to the plan's `ceil(sqrt(n))` columns),
 * `lib/voice/stage.ts` (`voiceStageFocus`), `lib/voice/roomEligibility.ts`, and
 * `lib/voice/linkedChannel.svelte.ts` (`voiceUrl`).
 */

/** Stage grid columns for `count` tiles: `ceil(sqrt(n))`, at least 1. */
fun voiceGridColumns(count: Int): Int =
    if (count <= 0) 1 else ceil(sqrt(count.toDouble())).toInt().coerceAtLeast(1)

/** Stage grid rows for `count` tiles under [voiceGridColumns]. */
fun voiceGridRows(count: Int): Int {
    if (count <= 0) return 1
    return ceil(count.toDouble() / voiceGridColumns(count)).toInt().coerceAtLeast(1)
}

/** A window lower than this many dp is "low", a phone on its side: the call screen then puts its buttons beside the stage. */
const val VOICE_LOW_WINDOW_DP = 480

/** The low layout's side column: the height of a button, of the room's name over its people count, and of the smallest strip of other tiles. */
const val VOICE_SIDE_BUTTON_DP = 48
const val VOICE_SIDE_GAP_DP = 4
const val VOICE_SIDE_HEADING_DP = 36
const val VOICE_SIDE_STRIP_DP = 56

/** What the side column holds beside its buttons: they always come first, and [scroll] when even they do not fit. */
data class VoiceSideFit(val heading: Boolean, val strip: Boolean, val scroll: Boolean)

/**
 * The side column of a window [heightDp] high with [buttons] buttons: the room's name and people count if they
 * fit under the buttons' needs, then a strip of the tiles that are not on the stage ([others]) if there is still
 * room for one. Without room for a strip, those people stay reachable in the list under More.
 */
fun voiceSideFit(heightDp: Float, buttons: Int, others: Boolean): VoiceSideFit {
    val needed = buttons * VOICE_SIDE_BUTTON_DP + (buttons - 1) * VOICE_SIDE_GAP_DP
    val withHeading = needed + VOICE_SIDE_GAP_DP + VOICE_SIDE_HEADING_DP
    return VoiceSideFit(
        heading = heightDp >= withHeading,
        strip = others && heightDp >= withHeading + VOICE_SIDE_GAP_DP + VOICE_SIDE_STRIP_DP,
        scroll = heightDp < needed,
    )
}

enum class VoiceVideoSource { CAMERA, SCREEN }

/** One attachable video: a participant session plus which of its sources (ports `VoiceStageFocus`). */
data class VideoTileKey(val sessionId: String, val source: VoiceVideoSource)

/** One known remote/local video publication for focus decisions. */
data class VoiceVideoTrackInfo(
    val sessionId: String,
    val source: VoiceVideoSource,
    val local: Boolean,
    /** Subscribed and unmuted with a live track. */
    val live: Boolean,
    /**
     * Which track object the publication holds now; 0 while it has none. It changes when the track arrives and
     * when the same person publishes or is subscribed again, so a tile can tell that what it shows was replaced.
     */
    val track: Int = 0,
)

/**
 * Which video deserves the main area (spotlight, mini player). Order: a still-present pin, then a
 * screen share (remote before local), then the most recent speaker with a camera, then any remote
 * camera, then any camera. Ports `voiceStageFocus`.
 */
fun voiceStageFocus(
    tracks: List<VoiceVideoTrackInfo>,
    speakingSessionIds: List<String>,
    pinned: VideoTileKey? = null,
): VideoTileKey? {
    val live = tracks.filter { it.live }
    if (pinned != null && live.any { it.sessionId == pinned.sessionId && it.source == pinned.source }) {
        return pinned
    }
    val screens = live.filter { it.source == VoiceVideoSource.SCREEN }
    (screens.firstOrNull { !it.local } ?: screens.firstOrNull())?.let {
        return VideoTileKey(it.sessionId, it.source)
    }
    val cameras = live.filter { it.source == VoiceVideoSource.CAMERA }
    for (index in speakingSessionIds.indices.reversed()) {
        cameras.firstOrNull { it.sessionId == speakingSessionIds[index] && !it.local }?.let {
            return VideoTileKey(it.sessionId, it.source)
        }
    }
    return (cameras.firstOrNull { !it.local } ?: cameras.firstOrNull())?.let {
        VideoTileKey(it.sessionId, it.source)
    }
}

/** The mini-player track: the spotlight focus mapped back to its live track info. */
fun miniPlayerTrack(
    tracks: List<VoiceVideoTrackInfo>,
    speakingSessionIds: List<String>,
): VoiceVideoTrackInfo? {
    val focus = voiceStageFocus(tracks, speakingSessionIds) ?: return null
    return tracks.firstOrNull {
        it.live && it.sessionId == focus.sessionId && it.source == focus.source
    }
}

/** The exact invite URL the web builds in `VoiceStage.svelte` (`location.origin + "/?/voice"`). */
fun voiceRoomInviteUrl(baseUrl: String): String = "${baseUrl.trimEnd('/')}/?/voice"

/**
 * Directory join eligibility (advisory; admission still decides). Ports
 * `voiceRoomJoinBlockedReason`: `disabled | unavailable | missingRoom | closed | locked | full |
 * pending`, else null.
 */
fun voiceRoomJoinBlockedReason(
    snapshot: VoiceSnapshot?,
    roomId: String,
    session: VoiceSession?,
    busy: Boolean = false,
): String? {
    if (snapshot?.enabled != true) return "disabled"
    if (!snapshot.available) return "unavailable"
    val room = snapshot.rooms.firstOrNull { it.id == roomId } ?: return "missingRoom"
    if (room.closed) return "closed"
    if (!room.canJoin) return "locked"
    val people = room.humanCount()
    if (people != null && people >= room.seatCapacity() && session?.roomId != roomId) return "full"
    if (busy) return "pending"
    return null
}

/** Which step of the camera-on order failed. */
class CameraOrderError(val step: String, message: String) : Exception(message)

/**
 * The camera-on order (mirrors the mic's server-first rule): permission, then PATCH
 * `control {camera:true}`, then wait for the LiveKit participant permission to include CAMERA,
 * then publish. Dependencies are injected so the order is unit-testable; [VoiceRoomOwner] binds
 * the real permission bridge, `VoiceApi.control`, and LiveKit.
 */
interface CameraOrderGates {
    suspend fun ensurePermission(): Boolean
    suspend fun patchCameraOn(): VoiceSession
    suspend fun awaitPublishPermission(): Boolean
    suspend fun publish(): Boolean
    suspend fun patchCameraOff()
    suspend fun unpublish()
}

suspend fun cameraTurnOn(gates: CameraOrderGates) {
    if (!gates.ensurePermission()) throw CameraOrderError("permission", "Camera permission denied")
    gates.patchCameraOn()
    try {
        if (!gates.awaitPublishPermission()) {
            throw CameraOrderError("publishPermission", "Camera was not permitted by the voice server")
        }
        if (!gates.publish()) throw CameraOrderError("publish", "Camera could not be started")
    } catch (e: Exception) {
        runCatching { gates.unpublish() }
        runCatching { gates.patchCameraOff() }
        throw e
    }
}

suspend fun cameraTurnOff(gates: CameraOrderGates) {
    runCatching { gates.unpublish() }
    gates.patchCameraOff()
}
