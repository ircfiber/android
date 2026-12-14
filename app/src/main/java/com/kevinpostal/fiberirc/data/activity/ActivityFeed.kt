package com.kevinpostal.fiberirc.data.activity

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** One mention row: a highlighted channel line, read or not (ports `MentionRow`). */
data class MentionRow(
    val key: String,
    val networkId: String,
    val networkName: String,
    val buffer: String,
    val t: Long,
    /** Sender and text when known; null until an unread highlight's history arrives. */
    val nick: String?,
    val text: String?,
    /** Still in the channel's unseen highlights. */
    val unread: Boolean,
    /** IRCv3 `msgid` when the row came from history; resolves the exact line on tap. */
    val msgid: String? = null,
)

/** A channel buffer as the feed sees it (existence, mute and archive state resolved by the caller). */
data class FeedBuffer(
    val networkId: String,
    val name: String,
    /** Newest read timestamp (ms); null = nothing read yet. */
    val readMarker: Long?,
    val archived: Boolean,
    val hidden: Boolean,
)

/** A still-unseen highlight, resolved from loaded history when present. */
data class UnreadHighlight(
    val networkId: String,
    val buffer: String,
    val t: Long,
    val nick: String?,
    val text: String?,
)

sealed interface ActivityFilter {
    data object All : ActivityFilter
    data object Me : ActivityFilter
    data object Words : ActivityFilter
    data class Channel(val key: String) : ActivityFilter
    data class Who(val nick: String) : ActivityFilter
    data class Word(val word: String) : ActivityFilter
}

fun channelKey(row: MentionRow): String = "${row.networkId}:${row.buffer.lowercase()}"

private val WORD_EDGE = "[a-zA-Z0-9_\\[\\]{}]"

fun wordRegex(word: String): Regex {
    val escaped = Regex.escape(word)
    return Regex("(?<!$WORD_EDGE)$escaped(?!$WORD_EDGE)", RegexOption.IGNORE_CASE)
}

/** Whether the line names you (your current nick on that network). */
fun mentionsMe(row: MentionRow, me: String): Boolean {
    if (me.isBlank() || row.text.isNullOrEmpty()) return false
    return wordRegex(me.trim()).containsMatchIn(row.text)
}

fun mentionsWord(row: MentionRow, word: String): Boolean {
    if (word.isBlank() || row.text.isNullOrEmpty()) return false
    return wordRegex(word.trim()).containsMatchIn(row.text)
}

/**
 * Every mention, newest first: unread highlights (resolved from loaded history when present) plus the
 * remembered history. Entries whose buffer is archived, hidden or gone — and ignored senders — are
 * dropped. `me` is the own nick per network.
 */
fun mentionRows(
    history: List<MentionRecord>,
    unread: List<UnreadHighlight>,
    buffers: Map<String, FeedBuffer>,
    isIgnored: (String) -> Boolean,
    me: (String) -> String,
): List<MentionRow> {
    fun bufferFor(networkId: String, buffer: String): FeedBuffer? {
        val buf = buffers["$networkId:${buffer.lowercase()}"] ?: return null
        if (buf.archived || buf.hidden) return null
        return buf
    }
    val rows = LinkedHashMap<String, MentionRow>()
    val unreadKeys = unread.map { "${it.networkId}:${it.buffer.lowercase()}:${it.t}" }.toSet()
    for (u in unread) {
        val buf = bufferFor(u.networkId, u.buffer) ?: continue
        if (u.nick != null && isIgnored(u.nick)) continue
        val key = "${u.networkId}:${buf.name}:${u.t}"
        rows[key] = MentionRow(
            key = key, networkId = u.networkId, networkName = "",
            buffer = buf.name, t = u.t, nick = u.nick, text = u.text, unread = true,
        )
    }
    for (entry in history) {
            val buf = bufferFor(entry.networkId, entry.buffer) ?: continue
            if (isIgnored(entry.nick)) continue
            val key = "${entry.networkId}:${buf.name}:${entry.t}"
            val known = rows[key]
            if (known != null) {
                rows[key] = known.copy(
                    nick = known.nick ?: entry.nick,
                    text = known.text ?: entry.text,
                    msgid = known.msgid ?: entry.msgid,
                )
                continue
            }
            rows[key] = MentionRow(
                key = key, networkId = entry.networkId, networkName = "",
                buffer = buf.name, t = entry.t, nick = entry.nick, text = entry.text,
                unread = unreadKeys.contains(key) || (buf.readMarker?.let { entry.t > it } == true),
                msgid = entry.msgid,
            )
        }
        return rows.values.sortedByDescending { it.t }
    }

/** Whether two filters select the same feed (ports `sameFilter`; tapping the active one resets to All). */
fun sameActivityFilter(a: ActivityFilter, b: ActivityFilter): Boolean = when {
    a is ActivityFilter.All && b is ActivityFilter.All -> true
    a is ActivityFilter.Me && b is ActivityFilter.Me -> true
    a is ActivityFilter.Words && b is ActivityFilter.Words -> true
    a is ActivityFilter.Channel && b is ActivityFilter.Channel -> a.key == b.key
    a is ActivityFilter.Who && b is ActivityFilter.Who -> a.nick.equals(b.nick, ignoreCase = true)
    a is ActivityFilter.Word && b is ActivityFilter.Word -> a.word.equals(b.word, ignoreCase = true)
    else -> false
}

    fun filterMentions(
        rows: List<MentionRow>,
        filter: ActivityFilter,
        words: List<String>,
        me: (networkId: String) -> String = { "" },
    ): List<MentionRow> =
        when (filter) {
            ActivityFilter.All -> rows
            ActivityFilter.Me -> rows.filter { mentionsMe(it, me(it.networkId)) }
            ActivityFilter.Words -> rows.filter { row -> words.any { mentionsWord(row, it) } }
            is ActivityFilter.Channel -> rows.filter { channelKey(it) == filter.key }
            is ActivityFilter.Who -> rows.filter { it.nick != null && it.nick.equals(filter.nick, ignoreCase = true) }
            is ActivityFilter.Word -> rows.filter { mentionsWord(it, filter.word) }
        }

data class ChannelFacet(val key: String, val buffer: String, val count: Int, val unread: Int, val heat: List<Int>)
data class PersonFacet(val nick: String, val count: Int)
data class WordFacet(val word: String, val count: Int)

private const val HEAT_SLOTS = 6
private const val HEAT_SLOT_MS = 4 * 60 * 60 * 1000L

/** Sidebar groupings: channels (with a 24 h "when" bar), top senders, and word counts. */
fun activityFacets(
    rows: List<MentionRow>,
    words: List<String>,
    now: Long = System.currentTimeMillis(),
): Triple<List<ChannelFacet>, List<PersonFacet>, List<WordFacet>> {
    val channels = LinkedHashMap<String, ChannelFacet>()
    val people = LinkedHashMap<String, PersonFacet>()
    for (row in rows) {
        val key = channelKey(row)
        val facet = channels.getOrPut(key) {
            ChannelFacet(key, row.buffer, 0, 0, MutableList(HEAT_SLOTS) { 0 })
        }
        val heat = facet.heat.toMutableList()
        val slot = ((now - row.t) / HEAT_SLOT_MS).toInt()
        if (slot in 0 until HEAT_SLOTS) heat[HEAT_SLOTS - 1 - slot] += 1
        channels[key] = facet.copy(
            count = facet.count + 1,
            unread = facet.unread + if (row.unread) 1 else 0,
            heat = heat,
        )
        if (row.nick != null) {
            val nk = "${row.networkId}:${row.nick.lowercase()}"
            val person = people[nk]
            people[nk] = if (person != null) person.copy(count = person.count + 1)
            else PersonFacet(row.nick, 1)
        }
    }
    val channelList = channels.values.sortedWith(compareByDescending<ChannelFacet> { it.unread }.thenByDescending { it.count })
    val personList = people.values.sortedByDescending { it.count }.take(8)
    return Triple(channelList, personList, words.map { WordFacet(it, rows.count { row -> mentionsWord(row, it) }) })
}

/** Feed items after collapsing consecutive same-day, same-buffer runs behind their newest row. */
sealed interface FeedItem {
    data class Row(val row: MentionRow) : FeedItem
    data class More(val count: Int, val buffer: String) : FeedItem
}

fun collapseRuns(rows: List<MentionRow>): List<FeedItem> {
    val zone = ZoneId.systemDefault()
    fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    val out = ArrayList<FeedItem>()
    var i = 0
    while (i < rows.size) {
        val first = rows[i]
        var j = i + 1
        while (j < rows.size && rows[j].networkId == first.networkId &&
            rows[j].buffer.equals(first.buffer, ignoreCase = true) && day(rows[j].t) == day(first.t)
        ) j++
        out.add(FeedItem.Row(first))
        if (j - i > 1) out.add(FeedItem.More(j - i - 1, first.buffer))
        i = j
    }
    return out
}

private const val MINUTE_MS = 60_000L

/** "now", "12m", a clock time today, "Yesterday", otherwise "MMM d". */
fun activityTime(t: Long?, now: Long = System.currentTimeMillis()): String {
    if (t == null) return ""
    val age = now - t
    if (age < MINUTE_MS) return "now"
    if (age < 60 * MINUTE_MS) return "${age / MINUTE_MS}m"
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (at == today) {
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(java.util.Date(t))
    }
    if (at == today.minusDays(1)) return "Yesterday"
    return SimpleDateFormat("MMM d", Locale.getDefault()).format(java.util.Date(t))
}

/** One amber-tinted hit in an excerpt: UTF-16 [start]..<[end] of the row's text. */
data class ExcerptHit(val start: Int, val end: Int)

/**
 * Ranges of [text] naming you or a highlight word (ports `ActivityHome.segments`): one case-insensitive
 * alternation over the trimmed non-empty terms with the highlight word edges, so hits never start or end
 * inside a nick character.
 */
fun excerptHits(text: String, terms: List<String>): List<ExcerptHit> {
    val words = terms.map { it.trim() }.filter { it.isNotEmpty() }
    if (words.isEmpty() || text.isEmpty()) return emptyList()
    val pattern = "(?<!$WORD_EDGE)(${words.joinToString("|") { Regex.escape(it) }})(?!$WORD_EDGE)"
    val hits = ArrayList<ExcerptHit>()
    for (match in Regex(pattern, RegexOption.IGNORE_CASE).findAll(text)) {
        hits.add(ExcerptHit(match.range.first, match.range.last + 1))
    }
    return hits
}

/**
 * A feed day header (ports `ActivityHome.dayLabel`): Today, Yesterday, else "EEE, MMM d".
 * The UI reads the same value as the collapse runs' grouping key.
 */
fun dayLabel(t: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        at == today -> "Today"
        at == today.minusDays(1) -> "Yesterday"
        else -> java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
            .format(at)
    }
}
