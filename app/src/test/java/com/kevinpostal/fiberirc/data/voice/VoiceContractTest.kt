package com.kevinpostal.fiberirc.data.voice

import com.kevinpostal.fiberirc.data.api.SiteJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceContractTest {
    @Test
    fun participantLookupRequiresTheExactSessionAndRejectsAmbiguity() {
        fun decode(rows: String, target: String? = null) =
            VoiceContract.participantNicks(SiteJson.parseToJsonElement("""{"participants":[$rows]}"""), target)
        val first = """{"sessionId":"one","nick":"Renamed"}"""
        val second = """{"sessionId":"two","nick":"Other"}"""
        assertEquals(mapOf("one" to "Renamed"), decode(first, "one"))
        assertTrue(decode(first, "two").isEmpty())
        assertTrue(decode("$first,$second", "one").isEmpty())
        assertTrue(decode("$first,$first").isEmpty())
        assertTrue(decode("""$first,{"sessionId":"two","nick":true}""").isEmpty())
    }
    private fun fixture(): JsonObject {
        val stream = checkNotNull(javaClass.classLoader!!.getResourceAsStream("voice-v1.json"))
        return SiteJson.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
    }
    private fun rows(root: JsonObject, key: String): List<JsonObject> =
        (root.getValue(key) as JsonArray).map { it.jsonObject }

    @Test
    fun authorizedSnapshotsPreservePrivateFilteringNullRostersAndRevisions() {
        val vectors = rows(fixture(), "snapshots")
        val snapshots = vectors.map { VoiceContract.decodeSnapshot(it.getValue("value")) }
        assertEquals("9007199254740993", snapshots[0].revision)
        val locked = snapshots[0].rooms.first { it.slug == "restricted" }
        assertFalse(locked.canJoin)
        assertNull(locked.participantCount)
        assertNull(locked.participants)
        for ((vector, snapshot) in vectors.zip(snapshots)) {
            for (id in vector["hiddenRoomIds"] as? JsonArray ?: JsonArray(emptyList())) {
                assertFalse(snapshot.rooms.any { it.id == id.jsonPrimitive.content })
            }
        }
        assertEquals(VoiceVisibility.PRIVATE, snapshots[3].rooms.last().visibility)
        assertFalse(snapshots[4].available)
        assertNull(snapshots[4].rooms[0].participants)
        assertNull(snapshots[4].rooms[0].participantCount)
        assertTrue(snapshots[5].rooms.isEmpty())
        assertNull(snapshots[5].session)
        assertTrue(snapshots[6].canManage)
        val owner = checkNotNull(snapshots[1].session)
        val other = checkNotNull(snapshots[2].session)
        assertEquals(owner.id, other.id)
        assertTrue(owner.ownedByThisClient)
        assertFalse(other.ownedByThisClient)
        val otherProjection = SiteJson.encodeToJsonElement(VoiceSession.serializer(), other).jsonObject
        assertFalse("clientInstanceId" in otherProjection)
        assertFalse("token" in otherProjection)
    }

    @Test
    fun sessionStatesOperationsAndBroadcastsRetainTheirDistinctMeaning() {
        val root = fixture()
        val sessions = rows(root, "sessions").map { VoiceContract.decodeSession(it.getValue("value")) }
        assertEquals(listOf(VoiceSessionStatus.JOINING, VoiceSessionStatus.CONNECTED,
            VoiceSessionStatus.RECONNECTING, VoiceSessionStatus.REVOKING), sessions.map { it.status })
        assertEquals(listOf(0L, 1L, 2L, 3L), sessions.map { it.controlRevision })
        val operations = rows(root, "operations").map { VoiceContract.decodeOperation(it.getValue("value")) }
        assertEquals(listOf(VoiceOperationStatus.PENDING, VoiceOperationStatus.COMPLETE), operations.map { it.status })
        assertNull(operations[0].join)
        assertNull(operations[1].join)
        val events = rows(root, "events").map { VoiceContract.decodeEvent(it.getValue("value")) }
        assertEquals("9007199254740994", events[0].revision)
        assertEquals(VoiceEventKind.SESSION, events[1].type)
        assertEquals(sessions[0].id, events[1].sessionId)
        assertEquals(8L, events[1].controlRevision)
        assertEquals("voice_removed", events[1].reason)
        assertFalse("ownedByThisClient" in SiteJson.encodeToJsonElement(VoiceEvent.serializer(), events[1]).jsonObject)
    }

    @Test
    fun completedJoinRequiresTheOriginatingOwner() {
        val session = rows(fixture(), "sessions")[0].getValue("value").jsonObject
        val join = JsonObject(mapOf("session" to session, "liveKitUrl" to kotlinx.serialization.json.JsonPrimitive("wss://voice.invalid"),
            "token" to kotlinx.serialization.json.JsonPrimitive("decoder-test-not-a-credential"),
            "expiresAtMs" to kotlinx.serialization.json.JsonPrimitive(1_800_000_060_000L)))
        val complete = JsonObject(mapOf("status" to kotlinx.serialization.json.JsonPrimitive("complete"), "join" to join))
        val decoded = VoiceContract.decodeOperation(complete)
        assertEquals(session.getValue("id").jsonPrimitive.content, decoded.join?.session?.id)
        assertEquals(1_800_000_060_000L, decoded.join?.expiresAtMs)
        val pending = JsonObject(complete + ("status" to kotlinx.serialization.json.JsonPrimitive("pending")))
        assertTrue(runCatching { VoiceContract.decodeOperation(pending) }.isFailure)
        val other = JsonObject(session + ("ownedByThisClient" to kotlinx.serialization.json.JsonPrimitive(false)))
        val nonOwnerJoin = JsonObject(join + ("session" to other))
        assertTrue(runCatching { VoiceContract.decodeOperation(JsonObject(complete + ("join" to nonOwnerJoin))) }.isFailure)
    }

    @Test
    fun errorsRetainHttpStatusStableCodeAndStructuredParams() {
        for (vector in rows(fixture(), "errors")) {
            val status = vector.getValue("status").jsonPrimitive.int
            val body = vector.getValue("body").jsonObject
            val error = VoiceContract.decodeError(status, body)
            assertEquals(status, error.status)
            assertEquals(body.getValue("code").jsonPrimitive.content, error.code)
            assertEquals(body.getValue("error").jsonPrimitive.content, error.message)
            assertEquals(body.getValue("params"), error.params)
        }
    }

    @Test
    fun accountProjectionNeverCarriesUserSecrets() {
        val input = SiteJson.parseToJsonElement("""{"accountId":"account","username":"member","avatarUrl":null,"email":"not-real","passwordHash":"not-real","roles":["admin"]}""")
        val account = VoiceContract.decodeAccount(input)
        assertEquals(VoiceAccount("account", "member", null), account)
        val projection = kotlinx.serialization.json.Json.encodeToJsonElement(VoiceAccount.serializer(), account).jsonObject
        assertEquals(setOf("accountId", "username", "avatarUrl"), projection.keys)
    }

    @Test
    fun malformedAndLeakingVectorsFailClosed() {
        for (vector in rows(fixture(), "invalid")) {
            val value = vector.getValue("value")
            val rejected = runCatching {
                when (vector.getValue("kind").jsonPrimitive.content) {
                    "snapshot" -> VoiceContract.decodeSnapshot(value)
                    "session" -> VoiceContract.decodeSession(value)
                    "operation" -> VoiceContract.decodeOperation(value)
                    "event" -> VoiceContract.decodeEvent(value)
                    "error" -> VoiceContract.decodeError(409, value)
                    else -> throw AssertionError("Unhandled vector kind")
                }
            }.isFailure
            assertTrue("${vector["name"]}: ${vector["why"]}", rejected)
        }
    }

    @Test
    fun roomsDecodeKindAndMediaFlagsWithLegacyDefaults() {
        val snapshots = rows(fixture(), "snapshots").map { VoiceContract.decodeSnapshot(it.getValue("value")) }
        val lobby = snapshots[0].rooms.first { it.slug == "lobby" }
        // The canonical fixture predates the media flags: kind is present, the rest fall back.
        assertEquals(VoiceRoomKind.ROOM, lobby.kind)
        assertEquals(lobby.visibility == VoiceVisibility.PUBLIC, lobby.cameraAllowed)
        assertEquals(lobby.visibility == VoiceVisibility.PUBLIC, lobby.screenShareAllowed)
        assertEquals("", lobby.textChannel)
        assertTrue(lobby.joinTextChannel)
        assertTrue(lobby.chatBubbles)
        assertFalse(lobby.announceVoiceActivity)
        // Legacy participants and sessions read camera/screenShare as off.
        assertFalse(lobby.participants?.all { !it.camera && !it.screenShare } == false)
        assertFalse(snapshots[1].session?.camera == true)
        // Present values decode; unknown kinds and mistyped flags fail closed.
        val roomJson = (rows(fixture(), "snapshots")[0].getValue("value").jsonObject.getValue("rooms") as JsonArray)[0].jsonObject
        val withMedia = JsonObject(
            roomJson + mapOf(
                "kind" to JsonPrimitive("call"),
                "cameraAllowed" to JsonPrimitive(true),
                "screenShareAllowed" to JsonPrimitive(false),
                "textChannel" to JsonPrimitive("#lobby-chat"),
                "joinTextChannel" to JsonPrimitive(false),
                "chatBubbles" to JsonPrimitive(false),
                "announceVoiceActivity" to JsonPrimitive(true),
            ),
        )
        val snapshotJson = fixture().let { root ->
            val first = rows(root, "snapshots")[0].jsonObject
            JsonObject(first + ("value" to JsonObject(first.getValue("value").jsonObject + ("rooms" to JsonArray(listOf(withMedia))))))
        }
        val callRoom = VoiceContract.decodeSnapshot(snapshotJson.getValue("value")).rooms.single()
        assertEquals(VoiceRoomKind.CALL, callRoom.kind)
        assertTrue(callRoom.cameraAllowed)
        assertEquals("#lobby-chat", callRoom.textChannel)
        assertTrue(callRoom.announceVoiceActivity)
        assertTrue(runCatching { VoiceContract.decodeSnapshot(JsonObject(snapshotJson.getValue("value").jsonObject + ("rooms" to JsonArray(listOf(JsonObject(withMedia + ("kind" to JsonPrimitive("arena")))))))) }.isFailure)
        assertTrue(runCatching { VoiceContract.decodeSnapshot(JsonObject(snapshotJson.getValue("value").jsonObject + ("rooms" to JsonArray(listOf(JsonObject(withMedia + ("cameraAllowed" to JsonPrimitive("yes")))))))) }.isFailure)
    }

    @Test
    fun roomsDecodeBotsTheServerBrowserAndTheSyncedVideo() {
        val value = rows(fixture(), "snapshots")[0].getValue("value").jsonObject
        val lobbyJson = (value.getValue("rooms") as JsonArray)[0].jsonObject
        val person = (lobbyJson.getValue("participants") as JsonArray)[0].jsonObject
        val bot = JsonObject(person + mapOf(
            "accountId" to JsonPrimitive("bot-account"), "sessionId" to JsonPrimitive("bot-session"),
            "username" to JsonPrimitive("browser"), "bot" to JsonPrimitive(true),
        ))
        // A status this version has never heard of must not cost the whole room list.
        val browser = SiteJson.parseToJsonElement("""{"id":"browser-1","status":"warming","url":"https://example.com/",
            "title":"Example","starterAccountId":"starter","starterUsername":"kev","botAccountId":"bot-account",
            "botSessionId":"bot-session","startedAtMs":1766639990000,"canControl":true}""").jsonObject
        val watch = SiteJson.parseToJsonElement("""{"id":"watch-1","videoId":"dQw4w9WgXcQ","playing":true,
            "positionMs":12000,"updatedAtMs":1766640000000,"nowMs":1766640001234,"seq":7,"starterAccountId":"starter",
            "starterUsername":"kev","startedAtMs":1766639990000,"canControl":false}""").jsonObject
        val sharing = JsonObject(lobbyJson + mapOf(
            "kind" to JsonPrimitive("call"), "capacity" to JsonPrimitive(3), "participantCount" to JsonPrimitive(2),
            "participants" to JsonArray(listOf(person, bot)), "browser" to browser, "watch" to watch,
        ))
        fun decode(room: JsonObject) = VoiceContract.decodeSnapshot(JsonObject(value + ("rooms" to JsonArray(listOf(room))))).rooms.single()

        val room = decode(sharing)
        assertEquals(listOf(false, true), room.participants?.map { it.bot })
        assertEquals("warming", room.browser?.status)
        assertFalse(room.browser!!.running)
        assertEquals("bot-session", room.browser.botSessionId)
        assertTrue(room.browser.canControl)
        assertEquals(
            VoiceWatchState("watch-1", "dQw4w9WgXcQ", true, 12_000, 1_766_640_000_000, 1_766_640_001_234, 7, "starter", "kev", 1_766_639_990_000, false),
            room.watch,
        )
        // The bot is on the roster but is no person and holds no seat of the call.
        assertEquals(listOf(person.getValue("username").jsonPrimitive.content), room.humans().map { it.username })
        assertEquals(1, room.humanCount())
        assertEquals(2, room.seatCapacity())
        assertEquals(3, room.copy(kind = VoiceRoomKind.ROOM).seatCapacity())
        assertTrue(decode(JsonObject(sharing + ("browser" to JsonObject(browser + ("status" to JsonPrimitive("live")))))).browser!!.running)

        // Rooms from a gateway without the keys, and rooms sharing nothing, still decode.
        val plain = decode(lobbyJson)
        assertNull(plain.browser)
        assertNull(plain.watch)
        assertEquals(plain.participantCount, plain.humanCount())
        assertNull(decode(JsonObject(lobbyJson + mapOf("browser" to kotlinx.serialization.json.JsonNull, "watch" to kotlinx.serialization.json.JsonNull))).watch)

        for (bad in listOf(
            "videoId" to JsonPrimitive("dQw4w9WgXc"), "videoId" to JsonPrimitive("dQw4w9 gXcQ"),
            "seq" to JsonPrimitive(0), "seq" to JsonPrimitive("7"), "playing" to JsonPrimitive("yes"),
        )) {
            assertTrue("$bad", runCatching { decode(JsonObject(sharing + ("watch" to JsonObject(watch + bad)))) }.isFailure)
        }
        assertTrue(runCatching { decode(JsonObject(sharing + ("participants" to JsonArray(listOf(person, JsonObject(bot + ("bot" to JsonPrimitive("yes")))))))) }.isFailure)
    }

    @Test
    fun callRoomsAreNeverListed() {
        val snapshots = rows(fixture(), "snapshots").map { VoiceContract.decodeSnapshot(it.getValue("value")) }
        val lobby = snapshots[0].rooms.first { it.slug == "lobby" }
        val callRoom = lobby.copy(id = "call-1", slug = "call-1", kind = VoiceRoomKind.CALL)
        assertEquals(listOf(lobby), listedVoiceRooms(listOf(lobby, callRoom)))
        assertTrue(listedVoiceRooms(listOf(callRoom)).isEmpty())
    }
}
