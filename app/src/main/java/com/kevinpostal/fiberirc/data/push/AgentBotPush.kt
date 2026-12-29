package com.kevinpostal.fiberirc.data.push

import com.kevinpostal.fiberirc.data.api.originOf
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal val agentRunId = Regex("[1-9][0-9]{0,19}")
internal val agentUuid = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")
internal val agentStates = setOf("queued", "starting", "running", "waiting", "paused", "stopping", "done", "held", "stopped", "failed", "superseded")

/** Notification metadata only. Neither a link nor an answer can supply a destination URL. */
@ConsistentCopyVisibility
data class AgentBotPush internal constructor(
    val runId: String,
    val questionId: String?,
    val revision: Long,
    val state: String,
    val locked: Boolean,
) {
    val finished: Boolean get() = state in setOf("done", "held", "stopped", "failed", "superseded")

    companion object {
        const val PUBLISH = "agentbot_publish"
        const val RUN = "agentbot_run"
        internal val keys = listOf("runId", "questionId", "revision", "agentState", "agentLocked")
        private val safeChannel = Regex("#[a-zA-Z0-9#_.-]{1,49}")

        internal fun parse(data: Map<String, String>): AgentBotPush? {
            val id = data["runId"]?.takeIf(agentRunId::matches) ?: return null
            val question = data["questionId"]?.takeIf { it.isNotEmpty() }
            if (question != null && !agentUuid.matches(question)) return null
            val revision = data["revision"]?.takeIf(agentRunId::matches)?.toLongOrNull() ?: return null
            val state = data["agentState"]?.takeIf { it in agentStates } ?: return null
            val locked = data["agentLocked"]?.toBooleanStrictOrNull() ?: return null
            val origin = data["apiOrigin"]?.toHttpUrlOrNull() ?: return null
            if (!origin.isHttps || originOf(origin) != data["apiOrigin"]) return null
            if (data["sender"] != "AgentBot" || listOf("networkId", "userId", "eventId").any { !agentUuid.matches(data[it].orEmpty()) }) return null
            if ((data["t"]?.toLongOrNull() ?: 0) <= 0) return null
            val channel = data["buffer"].orEmpty()
            if (channel.isBlank() || channel.length > 255 || channel.any { it.isISOControl() }) return null
            return AgentBotPush(id, question, revision, state, locked)
        }

        internal fun canPublish(p: PushPayload): Boolean {
            val run = p.agent ?: return false
            return p.category == PUBLISH && run.state == "waiting" && !run.locked && run.questionId != null &&
                p.preview == "full" && safeChannel.matches(p.buffer) && p.title == "AgentBot" &&
                p.body == "Run ${run.runId} in ${p.buffer} · Open the reviewed pull request?"
        }
    }
}
