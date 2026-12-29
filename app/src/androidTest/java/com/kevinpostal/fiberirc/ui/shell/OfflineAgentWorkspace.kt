package com.kevinpostal.fiberirc.ui.shell

import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.push.PushPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*

/** Instrumentation only. No app session, sockets, login, device prompt, or model provider. */
internal class OfflineAgentWorkspace : AgentWorkspaceClient {
    private val fixture = InstrumentationRegistry.getInstrumentation().context.assets.open("workspace-v1.json").use {
        SiteJson.parseToJsonElement(it.bufferedReader().readText()).jsonObject
    }
    private fun part(name: String) = fixture.getValue(name).jsonObject
    var current = part("tail")
    var hub = part("hub")
    val requests = mutableListOf<Pair<String, JsonObject>>()
    private val frames = MutableStateFlow(current)
    val home = AgentHomeState(this, "https://example.invalid").also { it.hub = AgentHub(hub); it.foreground = true }
    init { check(fixture.num("version") == 1L) }

    fun draftReview() { current = JsonObject(current + ("question" to part("draft"))); frames.value = current }
    fun progress(connected: Boolean) {
        val checkpoint = buildJsonObject {
            put("summary", "Checked the fixture folders.")
            put("next", "Report the results.")
        }
        val last = buildJsonObject {
            put("runId", "184"); put("seq", 6092); put("turn", 2); put("at", current.counter("updated"))
            put("kind", "checkpoint"); put("data", checkpoint)
        }
        current = JsonObject(current - "question" - "answer" + buildJsonObject {
            put("state", if (connected) "running" else "paused"); put("connected", connected)
            if (!connected) put("reason", "session_lost")
            put("seq", 6092); put("firstSeq", 6092); put("callCount", 2985)
            put("events", JsonArray(listOf(last))); put("queue", JsonArray(emptyList())); put("pendingCount", 0)
            put("checkpoint", JsonObject(checkpoint + ("seq" to JsonPrimitive(6092))))
        })
        frames.value = current
    }
    fun firstTurn(): AgentTail {
        val history = part("history")
        val rows = history.agentRows("events")
        val finished = JsonObject(current - "question" + buildJsonObject {
            put("events", JsonArray(rows)); put("seq", rows.last().counter("seq"))
            put("turn", 1); put("firstSeq", 1); put("channelClosed", false); put("state", "done")
            put("answer", rows.single { it.agentString("kind") == "answer" }.record("data")!!.required("text"))
        })
        return AgentTail(finished, "184")
    }
    override fun live(id: String, after: Long) = frames
    override suspend fun reauthenticate(password: String) { check(password == "fixture") }
    override suspend fun workspace(path: String, body: JsonObject?, patch: Boolean, push: PushPayload?): JsonObject {
        if (body != null) requests.add(path to body)
        return when (path) {
            "hub" -> {
                if (patch) hub = JsonObject(hub + ("enabled" to body!!.getValue("enabled")))
                hub
            }
            "sessions/search" -> part("search")
            "sessions" -> current
            "runs/184?view=tail" -> current
            "runs/184/history" -> part("history")
            "runs/184/read" -> buildJsonObject { put("seq", requireNotNull(body).counter("seq")) }
            "runs/184/turns" -> throw AgentBotFailure(AgentBotFailure.CHANGED)
            else -> error("Unexpected request: $path")
        }
    }
}
