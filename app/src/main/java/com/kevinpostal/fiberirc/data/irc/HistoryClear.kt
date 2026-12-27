package com.kevinpostal.fiberirc.data.irc

import com.kevinpostal.fiberirc.data.api.SiteApi
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

internal data class ClearBoundary(val eid: Long, val timeMs: Long) {
    fun includes(row: IrcLine): Boolean = row.eid?.let { it in 1..eid } ?: (row.time.toEpochMilli() <= timeMs)
}

/** Retained by the connection, not by the menu. After an ambiguous POST, only query this same operation. */
internal class HistoryClear(private val buffer: String) {
    private val id = UUID.randomUUID().toString()
    private var statusOnly = false
    private var server: String? = null
    private var cutoff: ClearBoundary? = null
    private var running = false
    var terminal = false
        private set

    suspend fun execute(api: SiteApi, network: String): ClearBoundary {
        check(!running) { "A clear request is already in progress." }
        running = true
        try {
            val path = api.url("api", "networks", network, "buffers", "clear").encodedPath.substringAfter("/api")
            val body = buildJsonObject { put("buffer", buffer); put("operationId", id) }
            val until = System.nanoTime() + 600_000_000_000L
            do {
                val polling = statusOnly
                statusOnly = true
                val response = if (polling) api.rawApiRequest("GET", "$path/$id", null, null, emptyMap())
                    else api.rawApiRequest("POST", path, null, body, emptyMap())
                val answer = response.getOrElse { error("Clear not confirmed. Retry to check the same request.") }
                if (answer.code == 409) {
                    terminal = true
                    error("Clear request conflicted. Review the buffer before retrying.")
                }
                val data = runCatching { Json.parseToJsonElement(answer.body).jsonObject }.getOrNull()
                val unknown = "Clear not confirmed. Retry to check the same request."
                check(data != null && data["operationId"] == JsonPrimitive(id)) { unknown }
                val name = (data["buffer"] as? JsonPrimitive)?.contentOrNull
                val currentServer = (data["serverId"] as? JsonPrimitive)?.contentOrNull
                check(name == null || name.equals(buffer, true)) { unknown }
                check(server == null || currentServer == null || server == currentServer) { unknown }
                if (!currentServer.isNullOrBlank()) server = currentServer
                val rawId = (data["cutoffEid"] as? JsonPrimitive)?.contentOrNull
                val eid = rawId?.toLongOrNull()?.takeIf { it > 0 && it.toString() == rawId }
                val timestamp = (data["legacyTimestampCutoffMs"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                val bound = if (eid != null && timestamp != null && timestamp > 0) ClearBoundary(eid, timestamp) else null
                if (bound != null) {
                    check(cutoff == null || cutoff == bound) { unknown }
                    cutoff = bound
                }
                when (data["state"]) {
                    JsonPrimitive("completed") -> {
                        check(answer.code == 200 && name != null && !currentServer.isNullOrBlank() && bound != null &&
                            (polling || data["status"] == JsonPrimitive("cleared"))) { unknown }
                        terminal = true
                        return bound
                    }
                    JsonPrimitive("not_accepted"), JsonPrimitive("failed") -> {
                        terminal = true
                        error("The server did not clear the backlog.")
                    }
                    JsonPrimitive("requested"), JsonPrimitive("admitted"), JsonPrimitive("pending") -> delay(3000)
                    else -> error(unknown)
                }
            } while (System.nanoTime() < until)
            error("Clear still pending. Retry to check progress.")
        } finally { running = false }
    }
}
