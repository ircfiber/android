package com.kevinpostal.fiberirc.ui.shell

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.support.FakeSiteServer
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomScreen
import com.kevinpostal.fiberirc.ui.voice.VoiceRoomsScreen
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** UI/control-plane behavior only. A real-device + real-SFU matrix remains mandatory for media. */
@RunWith(AndroidJUnit4::class)
class VoiceE2eTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var server: FakeSiteServer
    private lateinit var deps: Deps
    private var microphoneRequests = 0
    private var openedRoom: String? = null
    private val joinedLobby = """{"id":"own-session","roomId":"lobby","status":"connected","muted":true,
      "deafened":false,"serverMuted":false,"canSpeak":true,"controlRevision":4,"ownedByThisClient":true}"""
    private val watch = """{"id":"watch-1","videoId":"dQw4w9WgXcQ","playing":true,"positionMs":12000,
      "updatedAtMs":1766640000000,"nowMs":1766640001234,"seq":7,"starterAccountId":"starter",
      "starterUsername":"kev","startedAtMs":1766639990000,"canControl":true}"""
    private fun snapshot(session: String = "null", watch: String = "null") = """{
      "version":1,"enabled":true,"available":true,"canManage":false,"revision":"1",
      "limits":{"maxRoomCapacity":12,"maxParticipants":24},"defaultRoomId":"lobby",
      "rooms":[{"id":"lobby","slug":"lobby","name":"Lobby","description":"Community room",
        "visibility":"public","joinPolicy":"members","speakPolicy":"members","capacity":12,"revision":"1",
        "cameraAllowed":true,"screenShareAllowed":true,"textChannel":"","joinTextChannel":true,
        "closed":false,"isDefault":true,"canJoin":true,"canSpeak":true,"canModerate":false,"canManage":false,
        "participantCount":0,"participants":[],"watch":$watch},
       {"id":"restricted","slug":"restricted","name":"Restricted","description":"Access required",
        "visibility":"public","joinPolicy":"members","speakPolicy":"members","capacity":4,"revision":"1",
        "closed":false,"isDefault":false,"canJoin":false,"canSpeak":false,"canModerate":false,"canManage":false,
        "participantCount":null,"participants":null},
       {"id":"call-1","slug":"call-1","name":"alice","description":"1:1 call",
        "visibility":"private","joinPolicy":"members","speakPolicy":"members","capacity":2,"revision":"1",
        "kind":"call","cameraAllowed":true,"screenShareAllowed":true,"textChannel":"","joinTextChannel":true,
        "chatBubbles":true,"announceVoiceActivity":false,
        "closed":false,"isDefault":false,"canJoin":true,"canSpeak":true,"canModerate":false,"canManage":false,
        "participantCount":0,"participants":[]}],"session":$session}
    """.trimIndent()
    private fun hostRooms(session: String = "null") {
        openedRoom = null
        server.on("GET", "/api/voice", body = snapshot(session))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            deps.voice.bind("real-website-account-id")
            deps.voice.setVisible(true)
            deps.voice.requestMicrophone = { microphoneRequests++; false }
        }
        compose.setContent { VoiceRoomsScreen(deps.voice, onOpenRoom = { openedRoom = it }) }
        compose.waitUntil(5_000) { deps.voice.state.value.snapshot != null }
    }
    private fun hostRoom(roomId: String, session: String = "null", watch: String = "null") {
        server.on("GET", "/api/voice", body = snapshot(session, watch))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            deps.voice.bind("real-website-account-id")
            deps.voice.setVisible(true)
            deps.voice.requestMicrophone = { microphoneRequests++; false }
        }
        compose.setContent {
            VoiceRoomScreen(
                deps.voice, server.baseUrl, roomId, fiberClient = null, calls = null,
                onOpenThread = { _, _ -> }, onBack = {},
            )
        }
        compose.waitUntil(5_000) { deps.voice.state.value.snapshot != null }
    }
    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        server = FakeSiteServer(InstrumentationRegistry.getInstrumentation().targetContext)
        deps = Deps(app, server.baseUrl)
    }
    @After fun close() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { deps.voice.unbind() }
        server.shutdown()
    }
    @Test fun directoryRowTapOpensPreviewWithoutJoinOrMicrophone() {
        hostRooms()
        compose.onNodeWithTag("hubVoiceRoom.lobby").assertIsDisplayed().performClick()
        assertEquals("lobby", openedRoom)
        assertEquals(0, microphoneRequests)
        assertEquals(0, server.count("POST", "/api/voice/sessions"))
        assertNull(deps.voice.state.value.session)
    }
    @Test fun previewNeverJoinsOrRequestsMicrophone() {
        hostRoom("lobby")
        compose.onNodeWithTag("voiceJoinButton").assertExists().assertIsEnabled()
        compose.onNodeWithText("Camera allowed").assertExists()
        assertEquals(0, microphoneRequests)
        assertEquals(0, server.count("POST", "/api/voice/sessions"))
        assertNull(deps.voice.state.value.session)
    }
    @Test fun lockedRowDoesNotInventPresenceAndCannotJoin() {
        hostRooms()
        compose.onNodeWithTag("hubVoiceRoom.restricted").performScrollTo().assertIsDisplayed()
        compose.onNode(
            hasText("Join") and hasAnyAncestor(hasTestTag("hubVoiceRoom.restricted")),
        ).assertIsNotEnabled()
        val restricted = deps.voice.state.value.snapshot!!.rooms.first { it.id == "restricted" }
        assertNull(restricted.participants)
        assertNull(restricted.participantCount)
        assertEquals(0, microphoneRequests)
    }
    @Test fun callRoomNeverListed() {
        hostRooms()
        compose.onNodeWithTag("hubVoiceRoom.lobby").assertIsDisplayed()
        compose.onNodeWithTag("hubVoiceRoom.restricted").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("hubVoiceRoom.call-1").fetchSemanticsNodes().isEmpty())
    }
    @Test fun syncedVideoTakesTheStageInPlaceOfTheSoloCard() {
        hostRoom("lobby", joinedLobby, watch)
        compose.onNodeWithTag("voiceWatch").assertIsDisplayed()
        compose.onNodeWithText("YouTube · started by kev").assertIsDisplayed()
        compose.onNodeWithTag("voiceWatchStop").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("voiceSoloBody").fetchSemanticsNodes().isEmpty())
    }
    @Test fun serverSessionAloneDoesNotEnableSharing() {
        hostRoom("lobby", joinedLobby)
        compose.onNodeWithTag("voiceSoloBody").assertIsDisplayed()
        compose.onNodeWithTag("voiceMore").performClick()
        compose.onNodeWithText("Share link…").assertDoesNotExist()
        assertEquals(0, microphoneRequests)
    }
    @Test fun moreSheetOffersShareLink() {
        server.on("GET", "/api/voice", body = snapshot(joinedLobby))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            deps.voice.bind("real-website-account-id")
            deps.voice.setVisible(true)
        }
        compose.waitUntil(5_000) { deps.voice.state.value.session?.id == "own-session" }
        val connected = deps.voice.state.value.copy(phase = "connected")
        val lobby = checkNotNull(connected.snapshot).rooms.single { it.id == "lobby" }
        compose.setContent {
            com.kevinpostal.fiberirc.ui.voice.VoiceMore(deps.voice, connected, lobby, lobby.name, server.baseUrl,
                onOpen = { fail("Unexpected page: $it") }, onDismiss = { fail("Unexpected dismissal") })
        }
        compose.onNodeWithText("Share link…").assertIsDisplayed().performClick()
        compose.onNodeWithTag("voiceShareLink").assertIsDisplayed()
        assertEquals(0, server.count("PUT", "/api/voice/rooms/lobby/watch"))
        assertEquals(0, server.count("POST", "/api/voice/rooms/lobby/browser"))
    }
    @Test fun cancelledReplacementLeavesTheExistingSessionUntouched() {
        val active = """{"id":"old-session","roomId":"other-room","status":"connected","muted":true,
          "deafened":false,"serverMuted":false,"canSpeak":true,"controlRevision":4,"ownedByThisClient":true}"""
        hostRoom("lobby", active)
        compose.onNodeWithTag("voiceJoinButton").performScrollTo().performClick()
        compose.onNodeWithText("Move voice session?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals("old-session", deps.voice.state.value.session!!.id)
        assertEquals(0, server.count("POST", "/api/voice/sessions"))
        assertEquals(0, server.count("DELETE", "/api/voice/sessions/old-session"))
        assertEquals(0, microphoneRequests)
    }
}
