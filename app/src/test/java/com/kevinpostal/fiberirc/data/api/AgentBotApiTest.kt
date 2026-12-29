package com.kevinpostal.fiberirc.data.api

import com.kevinpostal.fiberirc.data.prefs.MemoryPrefs
import com.kevinpostal.fiberirc.data.push.AgentBotPush
import com.kevinpostal.fiberirc.data.push.PushPayload
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class AgentBotApiTest {
    private val origin = "https://chat.example.invalid:8443"
    private val account = "11111111-1111-4111-a111-111111111111"
    private val network = "22222222-2222-4222-b222-222222222222"
    private val q = "33333333-3333-4333-a333-333333333333"
    private val event = "44444444-4444-4444-9444-444444444444"
    private val wire = mapOf(
        "category" to "agentbot_publish", "sender" to "AgentBot", "title" to "AgentBot",
        "body" to "Run 87 in #dev · Open the reviewed pull request?", "buffer" to "#dev", "preview" to "full",
        "userId" to account, "networkId" to network, "apiOrigin" to origin, "eventId" to event, "t" to "1727651234789",
        "agentLocked" to "false", "agentState" to "waiting", "runId" to "87", "revision" to "3", "questionId" to q,
    )
    private val push = PushPayload.parse(wire)!!
    private val snapshot = """{"runId":"87","networkId":"$network","channel":"#dev","state":"waiting","task":"release",
        "encrypted":false,"events":[],"cost":1234,"question":{"questionId":"$q","revision":3,"kind":"publish",
        "summary":"Open a pull request?","inputs":{"branch":"fix"},"private":false,"pending":false,"state":"pending","canAnswer":true}}"""
    private val requests = mutableListOf<Request>()
    private val jar = CookieJarStore(MemoryPrefs())
    private var current = true
    private var me = account
    private var run = snapshot
    private var afterGet: () -> Unit = {}
    private var postResult = """{"pending":true}"""
    private var postStatus = 200
    private var offline = false
    private fun cookie(value: String) = jar.saveFromResponse(origin.toHttpUrl(), listOf(Cookie.Builder()
        .hostOnlyDomain("chat.example.invalid").name("session").value(value).secure().build()))
    private val site = SiteApi(OkHttpClient.Builder().cookieJar(jar).addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        if (offline) throw IOException("offline")
        val body = when (request.url.encodedPath) {
            "/api/me" -> """{"id":"$me"}"""
            "/api/agentbot/runs/87" -> run.also { afterGet() }
            "/api/agentbot/runs/87/answer" -> postResult
            "/api/agentbot/hub", "/api/agentbot/sessions/search", "/api/me/reauth" -> """{"ok":true}"""
            else -> error("wrong destination")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
            .code(if (request.method == "POST") postStatus else 200).body(body.toResponseBody()).build()
    }.build(), origin)
    private var latestEvent = event
    private val api = site.agentBot(account, origin, { it.eventId == latestEvent }) { current }
    init { cookie("first") }

    @Test fun workspaceMutationsBindCookieAndOriginAndKeepSearchOutOfUrls() = runTest {
        api.workspace("hub", SiteJson.parseToJsonElement("""{"enabled":true,"revision":1}""").jsonObject, patch = true)
        api.workspace("sessions/search", SiteJson.parseToJsonElement("""{"query":"private text"}""").jsonObject)
        api.reauthenticate("synthetic")
        val writes = requests.filter { it.method != "GET" }
        assertEquals(listOf("PATCH", "POST", "POST"), writes.map { it.method })
        assertTrue(writes.all { it.header("Origin") == origin && it.header("Cookie") == "session=first" && it.body!!.isOneShot() })
        assertEquals(3, writes.map { UUID.fromString(it.header("Idempotency-Key")) }.distinct().size)
        assertTrue(writes.all { it.url.query == null })
        me = network
        assertTrue(attempt { api.workspace("hub", JsonObject(emptyMap()), patch = true) }.isFailure)
        assertEquals(3, requests.count { it.method != "GET" })
    }
    @Test fun onlySafeFullSummaryIsActionableAndRoundTrips() {
        assertTrue(AgentBotPush.canPublish(push))
        assertEquals(push, PushPayload.parse(push.toData().filterKeys { it in PushPayload.KEYS }))
        for ((key, value) in mapOf("preview" to "sender", "category" to "agentbot_run", "agentLocked" to "true",
            "agentState" to "running", "questionId" to "", "body" to "Open https://example.invalid", "title" to "Spoof")) {
            assertFalse(key, AgentBotPush.canPublish(PushPayload.parse(wire + (key to value))!!))
        }
        assertFalse(AgentBotPush.canPublish(PushPayload.parse(wire - "preview")!!))
        for ((key, value) in mapOf("agentLocked" to "0", "agentState" to "new", "questionId" to "abc", "runId" to "01",
            "revision" to "0", "eventId" to "", "apiOrigin" to "https://user@chat.example.invalid", "networkId" to "net")) {
            assertNull(key, PushPayload.parse(wire + (key to value)))
        }
    }

    @Test fun exactDecisionPostsOnceWithPinnedCookieOriginAndUniqueKey() = runTest {
        for (choice in listOf("yes", "no")) {
            api.load("87", push, AgentDecision(choice))
            val request = requests.last()
            assertEquals("POST", request.method)
            assertEquals(origin, request.header("Origin"))
            assertEquals("session=first", request.header("Cookie"))
            assertNotNull(UUID.fromString(request.header("Idempotency-Key")))
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            assertEquals("""{"questionId":"$q","revision":3,"choice":"$choice"}""", Buffer().also(body::writeTo).readUtf8())
        }
        assertEquals(2, requests.filter { it.method == "POST" }.map { it.header("Idempotency-Key") }.distinct().size)
    }

    @Test fun mismatchedAndMissingSessionsNeverSubmit() = runTest {
        suspend fun reject(p: PushPayload) = assertTrue(attempt { api.load("87", p, AgentDecision("yes")) }.isFailure)
        reject(push.copy(userId = network))
        reject(push.copy(apiOrigin = "$origin/"))
        current = false
        reject(push)
        current = true
        jar.clear("chat.example.invalid")
        reject(push)
        assertTrue(requests.isEmpty())
        cookie("first")
        me = network
        reject(push)
        assertEquals(listOf("/api/me"), requests.map { it.url.encodedPath })
        me = account
        afterGet = { cookie("second") }
        reject(push)
        afterGet = { current = false }
        reject(push)
        assertTrue(requests.none { it.method == "POST" })
    }

    @Test fun staleOrPrivateNotificationsNeverSubmit() = runTest {
        for ((old, new) in listOf(q to event, network to account, "#dev" to "#other", "waiting" to "held",
            "\"revision\":3" to "\"revision\":4", "publish" to "command", "\"private\":false" to "\"private\":true",
            "\"pending\":false" to "\"pending\":true", "\"encrypted\":false" to "\"encrypted\":true",
            "\"canAnswer\":true" to "\"canAnswer\":false", "\"canAnswer\":true" to "\"canAnswer\":\"true\"",
            "\"state\":\"pending\"" to "\"state\":\"superseded\"")) {
            run = snapshot.replace(old, new)
            assertTrue(new, attempt { api.load("87", push, AgentDecision("no")) }.isFailure)
        }
        assertTrue(requests.none { it.method == "POST" })
    }

    @Test fun lockedReplacementDuringSnapshotPreventsQuickAction() = runTest {
        afterGet = { latestEvent = UUID.randomUUID().toString() }
        val failure = attempt { api.load("87", push, AgentDecision("yes")) }.exceptionOrNull()
        assertEquals(AgentBotFailure.CHANGED, (failure as AgentBotFailure).reason)
        assertEquals(listOf("/api/me", "/api/agentbot/runs/87"), requests.map { it.url.encodedPath })
    }

    @Test fun conflictAndOfflineNeverReplay() = runTest {
        postStatus = 409
        val conflict = attempt { api.load("87", push, AgentDecision("yes")) }.exceptionOrNull()
        assertEquals(AgentBotFailure.CHANGED, (conflict as AgentBotFailure).reason)
        offline = true
        assertTrue(attempt { api.load("87", push, AgentDecision("no")) }.exceptionOrNull() is IOException)
        assertEquals(1, requests.count { it.method == "POST" })
    }

    @Test fun budgetRequiresSeparatelyConfirmedExactMicroDollars() = runTest {
        run = snapshot.replace("publish", "budget").replace("\"branch\":\"fix\"", "\"amount\":1234567")
        val reviewed = api.load("87", null)
        for (amount in listOf(null, 1234568L)) {
            assertTrue(attempt { api.load("87", null, AgentDecision("yes", reviewed, amount)) }.isFailure)
        }
        api.load("87", null, AgentDecision("yes", reviewed, 1234567))
        val body = requests.single { it.method == "POST" }.body!!
        assertTrue(Buffer().also(body::writeTo).readUtf8().contains("\"confirmedAmount\":1234567"))
    }

    @Test fun encryptedReviewRequiresBoundBridgeAndNeverFallsBack() = runTest {
        run = snapshot.replace("\"encrypted\":false", "\"encrypted\":true")
        val decision = AgentDecision("yes", api.load("87", push))
        assertTrue(attempt { api.load("87", push, decision) }.isFailure)
        assertTrue(requests.none { it.method == "POST" })
        postResult = """{"pending":true,"encryptedReply":{"networkId":"$network","channel":"#dev","gid":"g","epoch":"8","reply":"m1","text":"yes"}}"""
        val sent = mutableListOf<JsonObject>()
        assertTrue(attempt { api.load("87", push, decision) { sent.add(it); throw IOException() } }.isFailure)
        assertEquals(SiteJson.parseToJsonElement("""{"networkId":"$network","target":"#dev","gid":"g","epoch":"8","reply":"m1","text":"yes"}""").jsonObject, sent.single())
        assertEquals(1, requests.count { it.method == "POST" })
    }
}
