package com.kevinpostal.fiberirc.voice

import com.kevinpostal.fiberirc.data.voice.CameraOrderError
import com.kevinpostal.fiberirc.data.voice.CameraOrderGates
import com.kevinpostal.fiberirc.data.voice.VideoTileKey
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomKind
import com.kevinpostal.fiberirc.data.voice.VoiceSession
import com.kevinpostal.fiberirc.data.voice.VoiceSessionStatus
import com.kevinpostal.fiberirc.data.voice.VoiceSideFit
import com.kevinpostal.fiberirc.data.voice.VoiceSnapshot
import com.kevinpostal.fiberirc.data.voice.VoiceVideoSource
import com.kevinpostal.fiberirc.data.voice.VoiceVideoTrackInfo
import com.kevinpostal.fiberirc.data.voice.cameraTurnOff
import com.kevinpostal.fiberirc.data.voice.cameraTurnOn
import com.kevinpostal.fiberirc.data.voice.miniPlayerTrack
import com.kevinpostal.fiberirc.data.voice.voiceGridColumns
import com.kevinpostal.fiberirc.data.voice.voiceGridRows
import com.kevinpostal.fiberirc.data.voice.voiceRoomInviteUrl
import com.kevinpostal.fiberirc.data.voice.voiceRoomJoinBlockedReason
import com.kevinpostal.fiberirc.data.voice.voiceSideFit
import com.kevinpostal.fiberirc.data.voice.voiceStageFocus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VoiceVideoTest {
    private fun room(
        id: String = "lobby",
        closed: Boolean = false,
        canJoin: Boolean = true,
        count: Int? = 0,
        capacity: Int = 12,
    ) = VoiceRoom(
        id = id, slug = id, name = "Lobby", description = "d",
        visibility = com.kevinpostal.fiberirc.data.voice.VoiceVisibility.PUBLIC,
        joinPolicy = com.kevinpostal.fiberirc.data.voice.VoiceJoinPolicy.MEMBERS,
        speakPolicy = com.kevinpostal.fiberirc.data.voice.VoiceSpeakPolicy.MEMBERS,
        capacity = capacity, revision = "1", closed = closed, isDefault = true,
        canJoin = canJoin, canSpeak = true, canModerate = false, canManage = false,
        participantCount = count, participants = emptyList(),
    )

    private fun snapshot(rooms: List<VoiceRoom>, enabled: Boolean = true, available: Boolean = true) =
        VoiceSnapshot(
            version = 1, enabled = enabled, available = available, canManage = false,
            revision = "1",
            limits = com.kevinpostal.fiberirc.data.voice.VoiceLimits(12, 24),
            defaultRoomId = "lobby", rooms = rooms, session = null,
        )

    private fun session(roomId: String = "lobby") = VoiceSession(
        id = "s", roomId = roomId, status = VoiceSessionStatus.CONNECTED,
        muted = true, deafened = false, serverMuted = false, canSpeak = true,
        controlRevision = 1, ownedByThisClient = true,
    )

    @Test fun gridColumnsFollowCeilSqrt() {
        assertEquals(1, voiceGridColumns(0))
        assertEquals(1, voiceGridColumns(1))
        assertEquals(2, voiceGridColumns(2))
        assertEquals(2, voiceGridColumns(4))
        assertEquals(3, voiceGridColumns(5))
        assertEquals(3, voiceGridColumns(9))
        assertEquals(4, voiceGridColumns(10))
        assertEquals(2, voiceGridRows(4))
        assertEquals(2, voiceGridRows(3))
        assertEquals(3, voiceGridRows(10))
    }
    @Test fun focusPrefersPinThenScreenThenSpeakerThenRemote() {
        val cam = VoiceVideoTrackInfo("a", VoiceVideoSource.CAMERA, local = false, live = true)
        val local = VoiceVideoTrackInfo("me", VoiceVideoSource.CAMERA, local = true, live = true)
        val screen = VoiceVideoTrackInfo("b", VoiceVideoSource.SCREEN, local = false, live = true)
        val tracks = listOf(cam, local, screen)
        // Pin wins when still present.
        assertEquals(VideoTileKey("a", VoiceVideoSource.CAMERA),
            voiceStageFocus(tracks, listOf("b"), VideoTileKey("a", VoiceVideoSource.CAMERA)))
        // A live screen share takes the main area automatically.
        assertEquals(VideoTileKey("b", VoiceVideoSource.SCREEN), voiceStageFocus(tracks, listOf("a")))
        // Then the most recent speaker with a camera.
        assertEquals(VideoTileKey("a", VoiceVideoSource.CAMERA),
            voiceStageFocus(listOf(cam, local), listOf("me", "a")))
        // Then any remote camera over the local one.
        assertEquals(VideoTileKey("a", VoiceVideoSource.CAMERA),
            voiceStageFocus(listOf(cam, local), emptyList()))
        // A stale pin falls through to the screen.
        assertEquals(VideoTileKey("b", VoiceVideoSource.SCREEN),
            voiceStageFocus(tracks, emptyList(), VideoTileKey("gone", VoiceVideoSource.CAMERA)))
        // Muted tracks never focus.
        assertNull(voiceStageFocus(
            listOf(cam.copy(live = false), local.copy(live = false)), listOf("a")))
    }

    @Test fun miniPlayerShowsSpeakingVideoElseFirstLive() {
        val a = VoiceVideoTrackInfo("a", VoiceVideoSource.CAMERA, local = false, live = true)
        val b = VoiceVideoTrackInfo("b", VoiceVideoSource.CAMERA, local = false, live = true)
        assertEquals("b", miniPlayerTrack(listOf(a, b), listOf("a", "b"))?.sessionId)
        assertEquals("a", miniPlayerTrack(listOf(a, b), emptyList())?.sessionId)
        assertNull(miniPlayerTrack(listOf(a.copy(live = false)), listOf("a")))
        assertNull(miniPlayerTrack(emptyList(), emptyList()))
    }

    @Test fun inviteUrlMatchesWebFormat() {
        assertEquals("https://ircfiber.com/?/voice", voiceRoomInviteUrl("https://ircfiber.com"))
        assertEquals("https://ircfiber.com/?/voice", voiceRoomInviteUrl("https://ircfiber.com/"))
    }

    @Test fun blockedReasonsMirrorWebEligibility() {
        val rooms = listOf(room(), room("closed", closed = true), room("locked", canJoin = false),
            room("full", count = 12, capacity = 12))
        val snap = snapshot(rooms)
        assertEquals("disabled", voiceRoomJoinBlockedReason(snapshot(rooms, enabled = false), "lobby", null))
        assertEquals("unavailable", voiceRoomJoinBlockedReason(snapshot(rooms, available = false), "lobby", null))
        assertEquals("missingRoom", voiceRoomJoinBlockedReason(snap, "nope", null))
        assertEquals("closed", voiceRoomJoinBlockedReason(snap, "closed", null))
        assertEquals("locked", voiceRoomJoinBlockedReason(snap, "locked", null))
        assertEquals("full", voiceRoomJoinBlockedReason(snap, "full", null))
        // Replacing the exact session in the same room keeps its seat.
        assertNull(voiceRoomJoinBlockedReason(snap, "full", session("full")))
        assertEquals("pending", voiceRoomJoinBlockedReason(snap, "lobby", null, busy = true))
        assertNull(voiceRoomJoinBlockedReason(snap, "lobby", null))
        // Call rooms are never listed.
        assertTrue(com.kevinpostal.fiberirc.data.voice.listedVoiceRooms(
            listOf(room().copy(kind = VoiceRoomKind.CALL))).isEmpty())
    }

    @Test fun theServerBrowsersBotTakesNoSeat() {
        fun person(n: Int, bot: Boolean = false) = com.kevinpostal.fiberirc.data.voice.VoiceParticipant(
            accountId = "account-$n", sessionId = "session-$n", username = "person-$n", avatarUrl = null,
            role = com.kevinpostal.fiberirc.data.voice.VoiceRole.MEMBER, muted = false, deafened = false, serverMuted = false, bot = bot,
        )
        // A call's projected capacity counts its bot, so two people and the browser fill it.
        val call = room("call", count = 3, capacity = 3)
            .copy(kind = VoiceRoomKind.CALL, participants = listOf(person(1), person(2), person(3, bot = true)))
        val big = room("big", count = 12, capacity = 12)
            .copy(participants = (1..11).map { person(it) } + person(12, bot = true))
        val snap = snapshot(listOf(call, big))
        assertEquals("full", voiceRoomJoinBlockedReason(snap, "call", null))
        assertNull(voiceRoomJoinBlockedReason(snap, "big", null))
    }

    private class FakeGates(
        var permission: Boolean = true,
        var publishPermission: Boolean = true,
        var published: Boolean = true,
    ) : CameraOrderGates {
        val order = ArrayList<String>()
        override suspend fun ensurePermission(): Boolean {
            order += "permission"; return permission
        }
        override suspend fun patchCameraOn(): VoiceSession {
            order += "patchOn"; return VoiceSession(
                id = "s", roomId = "lobby", status = VoiceSessionStatus.CONNECTED,
                muted = true, deafened = false, serverMuted = false, canSpeak = true,
                controlRevision = 2, ownedByThisClient = true, camera = true,
            )
        }
        override suspend fun awaitPublishPermission(): Boolean {
            order += "await"; return publishPermission
        }
        override suspend fun publish(): Boolean {
            order += "publish"; return published
        }
        override suspend fun patchCameraOff() {
            order += "patchOff"
        }
        override suspend fun unpublish() {
            order += "unpublish"
        }
    }

    @Test fun cameraOnRunsPermissionPatchAwaitPublish() = runTest {
        val gates = FakeGates()
        cameraTurnOn(gates)
        assertEquals(listOf("permission", "patchOn", "await", "publish"), gates.order)
    }

    @Test fun cameraOnDeniesPermissionBeforePatch() = runTest {
        val gates = FakeGates(permission = false)
        try {
            cameraTurnOn(gates)
            fail("expected CameraOrderError")
        } catch (e: CameraOrderError) {
            assertEquals("permission", e.step)
        }
        assertEquals(listOf("permission"), gates.order)
    }

    @Test fun cameraOnWithoutPublishPermissionUnwinds() = runTest {
        val gates = FakeGates(publishPermission = false)
        try {
            cameraTurnOn(gates)
            fail("expected CameraOrderError")
        } catch (e: CameraOrderError) {
            assertEquals("publishPermission", e.step)
        }
        assertEquals(listOf("permission", "patchOn", "await", "unpublish", "patchOff"), gates.order)
    }

    @Test fun sideColumnKeepsItsButtonsAndShowsTheRestAsItFits() {
        // A phone on its side, 411 dp less the status and gesture bars: Back, Mute, Camera, More, Leave.
        assertEquals(VoiceSideFit(heading = true, strip = true, scroll = false), voiceSideFit(363f, 5, others = true))
        assertEquals(VoiceSideFit(heading = true, strip = false, scroll = false), voiceSideFit(363f, 5, others = false))
        // With Chat as a sixth button the name still fits, a strip of tiles no longer.
        assertEquals(VoiceSideFit(heading = true, strip = false, scroll = false), voiceSideFit(363f, 6, others = true))
        // Five buttons need 256 dp, and 296 with the name.
        assertEquals(VoiceSideFit(heading = true, strip = false, scroll = false), voiceSideFit(296f, 5, others = true))
        assertEquals(VoiceSideFit(heading = false, strip = false, scroll = false), voiceSideFit(256f, 5, others = true))
        // Under the keyboard not even the buttons fit: they scroll.
        assertEquals(VoiceSideFit(heading = false, strip = false, scroll = true), voiceSideFit(180f, 5, others = true))
    }

    @Test fun cameraOffUnpublishesThenPatches() = runTest {
        val gates = FakeGates()
        cameraTurnOff(gates)
        assertEquals(listOf("unpublish", "patchOff"), gates.order)
    }
}
