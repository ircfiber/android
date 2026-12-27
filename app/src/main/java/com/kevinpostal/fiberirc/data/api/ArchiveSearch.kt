package com.kevinpostal.fiberirc.data.api

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class ArchiveHit(
    val networkId: String, val channel: String, val rowId: String, val t: Long,
    val nick: String, val hostmask: String, val text: String, val command: String,
) {
    init {
        require(networkId.length in 1..256 && rowId.length in 1..8192 && channel.length in 2..512 &&
            channel.first() in "#&+!" && channel.none { it.isWhitespace() || it.isISOControl() || it == ',' })
        require(nick.length in 1..256 && hostmask.length <= 2048 && text.length <= 65536 &&
            command in setOf("PRIVMSG", "NOTICE") && t in -8640000000000000L..8640000000000000L)
    }
}

@Serializable
internal data class ArchiveResults(
    val indexState: String, val archiveState: String, val hits: List<ArchiveHit>, val nextCursor: String?,
) {
    init {
        require(indexState == "ready" || indexState == "catching_up")
        require(archiveState in setOf("healthy", "pending", "unknown", "gap"))
        require(hits.size <= 50 && (nextCursor == null || nextCursor.length in 1..4096))
    }
}

@Serializable
private data class ArchiveContext(val networkId: String, val channel: String, val matchedRowId: String, val rows: List<ArchiveHit>)

@Serializable
internal data class ArchiveSender(val nick: String, val hostmask: String)

@Serializable
private data class ArchiveSenders(val senders: List<ArchiveSender>)

internal data class ArchiveQuery(val network: String, val channel: String, val all: Boolean, val input: String, val day: String) {
    private val tokens = senderPattern.findAll(input).take(2).toList()
    val sender = tokens.firstOrNull()?.groupValues?.get(1).orEmpty()
    val phrase = tokens.firstOrNull()?.let {
        (input.substring(0, it.range.first).trimEnd() + " " + input.substring(it.range.last + 1).trimStart()).trim()
    } ?: input.trim()
    val problem = when {
        tokens.size > 1 -> "Use only one from:nick filter."
        tokens.isNotEmpty() && (sender.isBlank() || sender.length > 64 || sender.any { it in "@!" || it.isISOControl() }) -> "Enter a sender after from:."
        phrase.codePointCount(0, phrase.length) > 256 || phrase.any { it.isISOControl() } -> "Use up to 256 characters on one line."
        day.isNotEmpty() && (day.length != 10 || runCatching { LocalDate.parse(day) }.isFailure) -> "Use a valid UTC date (YYYY-MM-DD)."
        phrase.isEmpty() && sender.isEmpty() && day.isEmpty() -> "Search by phrase, from:nick or UTC day."
        else -> null
    }

    fun withSender(nick: String): String = tokens.firstOrNull()?.let { input.replaceRange(it.range, " from:$nick").trimStart() } ?: input

    private fun body(extra: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("networkId", network); put("channel", channel); put("scope", if (all) "all" else "channel")
        extra()
    }

    suspend fun search(api: SiteApi, cursor: String?): ArchiveResults {
        require(problem == null)
        val request = body {
            if (phrase.isNotEmpty()) put("phrase", phrase)
            if (sender.isNotEmpty()) put("sender", sender)
            if (day.isNotEmpty()) put("day", day)
            if (cursor != null) put("cursor", cursor)
        }
        require(request.toString().toByteArray().size <= 8192)
        val result = api.postJson("api/message-search", request).decodeAs(ArchiveResults.serializer()).getOrThrow()
        require(result.hits.all { it.networkId == network && (all || it.channel.equals(channel, true)) })
        return result
    }

    suspend fun senders(api: SiteApi): List<ArchiveSender> {
        require(sender.isNotEmpty() && problem == null)
        val result = api.postJson("api/message-search/senders", body { put("prefix", sender) })
            .decodeAs(ArchiveSenders.serializer()).getOrThrow().senders
        require(result.size <= 5 && result.all { it.nick.length in 1..256 && it.hostmask.length <= 2048 })
        return result
    }

    companion object {
        private val senderPattern = Regex("(?i)(?:^|\\s)from:@?(\\S*)")
    }
}

internal suspend fun ArchiveHit.context(api: SiteApi): List<ArchiveHit> {
    val request = buildJsonObject { put("networkId", networkId); put("channel", channel); put("rowId", rowId) }
    require(request.toString().toByteArray().size <= 8192)
    val result = api.postJson("api/message-search/context", request).decodeAs(ArchiveContext.serializer()).getOrThrow()
    require(result.networkId == networkId && result.channel.equals(channel, true) && result.matchedRowId == rowId)
    val rows = result.rows
    require(rows.size <= 21 && rows.count { it.rowId == rowId } == 1 && rows.distinctBy { it.rowId }.size == rows.size &&
        rows.all { it.networkId == networkId && it.channel == result.channel } && rows.zipWithNext().all { it.first.t <= it.second.t })
    return rows
}
