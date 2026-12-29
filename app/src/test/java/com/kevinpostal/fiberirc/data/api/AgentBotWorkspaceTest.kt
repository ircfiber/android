package com.kevinpostal.fiberirc.data.api

import com.kevinpostal.fiberirc.data.push.PushPayload
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.irc.agentHint
import com.kevinpostal.fiberirc.data.prefs.wireRows
import com.kevinpostal.fiberirc.ui.chat.candidate
import com.kevinpostal.fiberirc.ui.chat.resolveReceipts
import com.kevinpostal.fiberirc.ui.shell.AgentDraft
import com.kevinpostal.fiberirc.ui.shell.AgentSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

private class Fixture(private val data: JsonObject) : AgentWorkspaceClient {
    val sent = mutableListOf<Pair<String, JsonObject>>()
    var snapshot = data.getValue("tail").jsonObject
    val frames = MutableStateFlow(snapshot)
    var fail: Throwable? = null
    var resolved = data.getValue("resolve").jsonObject
    var authenticated = false
    override fun live(id: String, after: Long) = frames
    override suspend fun reauthenticate(password: String) { authenticated = password == "synthetic" }
    override suspend fun workspace(path: String, body: JsonObject?, patch: Boolean, push: PushPayload?): JsonObject {
        if (body != null) sent.add(path to body)
        return when (path) {
            "runs/184?view=tail" -> snapshot
            "runs/184/history" -> {
                val page = data.getValue("history").jsonObject
                val high = body!!.counter("through")
                val events = page.agentRows("events").filter { it.counter("seq") in (body.counter("after") + 1)..high }.take(3)
                buildJsonObject { put("through", high); put("events", JsonArray(events)) }
            }
            "runs/184/artifacts/result?offset=0" -> data.getValue("artifact").jsonObject
            "runs/resolve" -> resolved
            "runs/184/answer" -> { check(authenticated); buildJsonObject { put("state", "approved") } }
            "runs/184/turns" -> throw requireNotNull(fail)
            else -> error("Unexpected route: $path")
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AgentBotWorkspaceTest {
    private val data = requireNotNull(javaClass.getResourceAsStream("/workspace-v1.json")).bufferedReader().use {
        SiteJson.parseToJsonElement(it.readText()).jsonObject
    }
    private val api = Fixture(data)
    private val run = AgentSession(api, "184", AgentDraft())

    @Test fun hubTargetPinsTheEpochAndSecretTaskDoesNotEnterTheRoute() {
        assertEquals(1L, data.num("version"))
        val hub = AgentHub(data.getValue("hub").jsonObject)
        assertTrue(hub.enabled)
        assertEquals(1L, hub.attention)
        assertEquals(SiteJson.parseToJsonElement("""{"networkId":"testnet","channel":"#workshop","expectedEpoch":"testepoch","text":"private"}"""),
            hub.targets.single().start("private"))
    }

    @Test fun aMissingMiddlePageIsRecoveredInOrderWithoutReplayingTheTail() = runTest {
        val snapshot = api.tail("184")
        assertFalse(snapshot.needsRefresh(data.getValue("gap").jsonObject))
        assertEquals((3L..19L).toList(), api.catchUp(2, snapshot)!!.map { it.seq })
        assertEquals(listOf(2L, 5L, 8L), api.sent.map { it.second.num("after") })
        assertTrue(api.sent.all { it.second.num("through") == 9L })
        assertTrue(api.catchUp(19, snapshot)!!.isEmpty())
        val hole = JsonObject(api.snapshot + ("events" to JsonArray(api.snapshot.agentRows("events").drop(1))))
        assertTrue(runCatching { AgentTail(hole, "184") }.isFailure)
        assertTrue(api.artifact("184", "result").bytes.decodeToString().contains("notes.txt"))
    }

    @Test fun reviewRequiresExactTestDiffTurnAndDraftDestination() {
        val apply = AgentQuestion.parse(data.getValue("review").jsonObject)
        assertTrue(apply.complete(2))
        assertFalse(apply.complete(3))
        val proof = requireNotNull(apply.evidence)
        assertFalse(apply.copy(evidence = JsonObject(proof + ("patch" to JsonPrimitive("truncated")))).complete(2))
        assertFalse(apply.copy(evidence = JsonObject(proof + ("tests" to JsonArray(emptyList())))).complete(2))
        val draft = AgentQuestion.parse(data.getValue("draft").jsonObject)
        assertTrue(draft.complete(2))
        assertFalse(draft.copy(inputs = JsonObject(draft.inputs - "draftPR")).complete(2))
        assertFalse(draft.copy(inputs = JsonObject(draft.inputs + ("repoId" to JsonPrimitive("99")))).complete(2))
    }

    @Test fun siteAuthenticationNeverAnswersAndChangedEvidenceFencesDeviceConfirmation() = runTest {
        backgroundScope.launch { run.watch() }; runCurrent()
        val shown = requireNotNull(run.tail)
        assertTrue(shown.exact)
        run.reauth(shown, "synthetic")
        assertTrue(api.sent.isEmpty())
        backgroundScope.launch { run.watch() }; runCurrent()
        api.snapshot = JsonObject(api.snapshot + ("question" to data.getValue("draft")))
        run.decide(shown, "yes", "")
        assertEquals(AgentBotFailure.CHANGED, run.message)
        assertTrue(api.sent.isEmpty())
    }

    @Test fun unchangedFreshDecisionPostsOnlyTheReviewedIdentity() = runTest {
        backgroundScope.launch { run.watch() }; runCurrent()
        run.reauth(requireNotNull(run.tail), "synthetic")
        backgroundScope.launch { run.watch() }; runCurrent()
        val shown = requireNotNull(run.tail)
        run.decide(shown, "yes", "")
        run.decide(shown, "yes", "")
        assertEquals("runs/184/answer", api.sent.single().first)
        assertEquals(SiteJson.parseToJsonElement("""{"choice":"yes","revision":3,"questionId":"${shown.question!!.id}"}"""), api.sent.single().second)
    }

    @Test fun queueTimeoutKeepsTypedTextAndCannotAnswerTheQuestion() = runTest {
        backgroundScope.launch { run.watch() }; runCurrent()
        val snapshot = requireNotNull(run.tail)
        assertTrue(snapshot.queue); assertFalse(snapshot.steer); assertFalse(snapshot.follow)
        run.draft.text = "Inspect the spelling"
        api.fail = IOException()
        run.send(snapshot, "queue", run.draft.text, null)
        assertEquals("Inspect the spelling", run.draft.text)
        assertEquals("runs/184/turns", api.sent.single().first)
        assertEquals("queue", api.sent.single().second.agentString("mode"))
        run.error(AgentBotFailure(AgentBotFailure.UNAVAILABLE))
        assertNull(run.tail); assertTrue(run.events.isEmpty()); assertTrue(run.draft.text.isEmpty())
    }

    @Test fun restoredAndLiveHintsNeedUnambiguousVerifiedPartAndTarget() = runTest {
        val request = data.getValue("resolveRequest").jsonObject
        val hints = request.agentRows("messages")
        val wire = buildJsonArray {
            for (hint in hints) addJsonObject {
                put("c", "PRIVMSG"); put("m", hint.required("msgid")); put("t", 1000); put("x", "server echo")
                put("n", "bot"); put("a", hint.required("account")); put("ar", hint.required("run"))
            }
        }.toString()
        val lines = requireNotNull(wireRows(wire, "#workshop")).map {
            IrcLine(it.time, it.nick, it.params[1], IrcLineKind.MESSAGE, msgid = it.tags["msgid"], receipt = it.agentHint())
        }
        val candidates = lines.map { requireNotNull(it.candidate("#workshop")) }
        val verified = resolveReceipts(api, "testnet", "#workshop", candidates)
        assertEquals(request, api.sent.single().second)
        assertEquals(1, verified.values.count { !it.collapsed })
        assertTrue(verified.values.none { it.showOutput }) // the next turn was private
        val first = lines.first()
        assertNull(first.copy(edited = true).candidate("#workshop"))
        assertNull(first.copy(redacted = true).candidate("#workshop"))
        assertNull(first.copy(receipt = first.receipt!!.copy(account = "Other")).candidate("#workshop"))
        assertNull(first.candidate("#other"))
        assertTrue(resolveReceipts(api, "testnet", "#workshop", listOf(candidates.first(), candidates.first())).isEmpty())
        assertTrue(resolveReceipts(api, "testnet", "#workshop", listOf(candidates.first().copy(hint = "184/done"))).isEmpty())
    }
}
