package com.kevinpostal.fiberirc.data.people

import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.irc.ircFold
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** `"<networkId>:<folded nick>"`, the directory's member key (ports `contactKey`, RFC 1459 folded). */
fun contactKey(networkId: String, nick: String): String = "$networkId:${ircFold(nick)}"

/** Lower-cased whitespace-separated search terms. */
fun searchTerms(query: String): List<String> =
    query.lowercase().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

/** Every term is a substring of nick + network name + haystacks. */
fun matchesPerson(nick: String, networkName: String, terms: List<String>, vararg haystacks: String): Boolean {
    val text = "$nick $networkName ${haystacks.joinToString(" ")}".lowercase()
    return terms.all { text.contains(it) }
}

/** Why a string cannot be a nick, as the web `hub.*` key; "" when it can (ports `nickProblem`). */
fun nickProblem(nick: String): String {
    if (nick.isEmpty()) return "hub.emptyNick"
    if (nick.toByteArray(Charsets.UTF_8).size > 64) return "hub.longNick"
    if (nick.any { it.isWhitespace() || it == ',' || (it.code in 0x00..0x1F) || (it.code in 0x7F..0x9F) }) return "hub.badNick"
    if (nick.first() == '#' || nick.first() == '+' || nick.first() == '&' || nick.first() == '!' || nick.first() == ':') return "hub.channelNick"
    return ""
}

enum class PeopleFilter { ALL, FRIENDS, UNREAD, WAITING }
enum class PeopleSort { RECENT, NAME, ONLINE }

/** One network as the directory sees it (DM buffers seed members; MONITOR gates status). */
data class DirNetwork(
    val networkId: String,
    val name: String,
    val currentNick: String,
    val hasMonitor: Boolean,
    val away: Map<String, String> = emptyMap(),
    val accounts: Map<String, String> = emptyMap(),
    val realnames: Map<String, String> = emptyMap(),
    val queryNicks: List<String> = emptyList(),
)

/** The newest non-ignored chat line for a member (its DM buffer's tail). */
data class DirChatLine(val text: String, val fromMe: Boolean, val t: Long)

/** Everything [buildDirectory] needs; the store assembles it from IRC clients, friends and calls. */
data class DirectoryInput(
    val networks: List<DirNetwork>,
    val friends: List<Friend> = emptyList(),
    val contacts: List<Contact> = emptyList(),
    val calls: List<CallView> = emptyList(),
    /** Newest chat line per [contactKey]. */
    val lastMessages: Map<String, DirChatLine> = emptyMap(),
    /** Per-query-buffer badge per [contactKey] (the store's existing per-buffer badge). */
    val queryBadges: Map<String, Int> = emptyMap(),
    /** MONITOR presence per network: folded nick → online. Absent = unknown. */
    val presence: Map<String, Map<String, Boolean?>> = emptyMap(),
    val isIgnored: (String) -> Boolean = { false },
)

data class DirectoryMember(
    val net: DirNetwork,
    val nick: String,
    val friend: Friend? = null,
    val contact: Contact? = null,
)

enum class PresenceKind { ONLINE, AWAY, OFFLINE }

data class DirectoryStatus(
    val kind: PresenceKind,
    val away: String,
    val lastOnlineAt: Long,
    val signedOut: Boolean,
)

sealed interface DirectoryLast {
    data class Message(val text: String, val fromMe: Boolean, val t: Long, val networkId: String) : DirectoryLast
    data class Call(val call: CallView, val t: Long) : DirectoryLast
}

val DirectoryLast.time: Long
    get() = when (this) {
        is DirectoryLast.Message -> t
        is DirectoryLast.Call -> t
    }

enum class DirectoryKind { PERSON, SERVICE }

data class DirectoryRow(
    val key: String,
    val personId: String,
    val members: List<DirectoryMember>,
    val primary: DirectoryMember,
    val isFriend: Boolean,
    val displayName: String,
    val status: DirectoryStatus?,
    val kind: DirectoryKind,
    val badge: Int,
    val last: DirectoryLast?,
    val waiting: Boolean,
    val note: String,
    val realname: String,
)

/** Known services nicks (native has no bot list; the web's bot flag comes from net metadata). */
private val SERVICE_NICKS = setOf("memoserv", "nickserv", "chanserv", "operserv", "hostserv", "botserv", "global")

private fun lookupNickCI(map: Map<String, String>, nick: String): String? {
    map[nick]?.let { return it }
    val lower = nick.lowercase()
    for ((k, v) in map) if (k.lowercase() == lower) return v
    return null
}

private fun memberKey(member: DirectoryMember): String = contactKey(member.net.networkId, member.nick)

private fun callTime(call: CallView): Long = call.endedAt ?: call.answeredAt ?: call.createdAt

private fun lastOf(member: DirectoryMember, calls: List<CallView>, lastMessages: Map<String, DirChatLine>): DirectoryLast? {
    val key = memberKey(member)
    val message = lastMessages[key]?.let {
        DirectoryLast.Message(text = it.text, fromMe = it.fromMe, t = it.t, networkId = member.net.networkId)
    }
    var bestCall: CallView? = null
    var bestT = -1L
    for (call in calls) {
        if (contactKey(call.networkId, call.nick) != key) continue
        val t = callTime(call)
        if (t > bestT) {
            bestT = t
            bestCall = call
        }
    }
    val callLast = bestCall?.let { DirectoryLast.Call(it, bestT) }
    return if (callLast != null && (message == null || callLast.t > message.t)) callLast else message
}

private fun statusOf(member: DirectoryMember, presence: Map<String, Map<String, Boolean?>>): DirectoryStatus? {
    val friend = member.friend ?: return null
    // Presence is honest only for MONITORed friends.
    if (!member.net.hasMonitor) return null
    val online = presence[member.net.networkId]?.get(ircFold(member.nick)) ?: return null
    val away = lookupNickCI(member.net.away, member.nick).orEmpty()
    return DirectoryStatus(
        kind = if (online) {
            if (away.isNotEmpty()) PresenceKind.AWAY else PresenceKind.ONLINE
        } else {
            PresenceKind.OFFLINE
        },
        away = away,
        lastOnlineAt = friend.lastOnlineAt,
        signedOut = friend.account.isNotEmpty() && lookupNickCI(member.net.accounts, member.nick) == "" && online,
    )
}

private fun badgeOf(member: DirectoryMember, calls: List<CallView>, queryBadges: Map<String, Int>): Int {
    var badge = queryBadges[memberKey(member)] ?: 0
    val key = memberKey(member)
    for (call in calls) {
        if (call.direction == com.kevinpostal.fiberirc.data.calls.CallDirection.INCOMING &&
            call.endReason == "missed" && !call.seen &&
            contactKey(call.networkId, call.nick) == key
        ) badge += 1
    }
    return badge
}

private fun makeRow(
    sharedPersonId: String?,
    members: List<DirectoryMember>,
    calls: List<CallView>,
    contacts: List<Contact>,
    input: DirectoryInput,
): DirectoryRow {
    val lasts = members.map { lastOf(it, calls, input.lastMessages) }
    var primary = members[0]
    var primaryLast = lasts[0]
    for (i in 1 until members.size) {
        val t = lasts[i]?.time ?: -1L
        val pt = primaryLast?.time ?: -1L
        if (t > pt || (t == pt && !primary.friend.let { it != null } && members[i].friend != null)) {
            primary = members[i]
            primaryLast = lasts[i]
        }
    }
    var last: DirectoryLast? = null
    for (candidate in lasts) if (candidate != null && (last == null || candidate.time > last.time)) last = candidate
    val kind = if (SERVICE_NICKS.contains(ircFold(primary.nick))) DirectoryKind.SERVICE else DirectoryKind.PERSON
    var badge = 0
    for (member in members) badge += badgeOf(member, calls, input.queryBadges)
    val waiting = kind == DirectoryKind.PERSON && last != null &&
        (last is DirectoryLast.Message && !last.fromMe ||
            last is DirectoryLast.Call && last.call.direction == com.kevinpostal.fiberirc.data.calls.CallDirection.INCOMING &&
                last.call.endReason == "missed")
    val contactPersonId = members.firstNotNullOfOrNull { it.contact?.personId }
    val note = contactPersonId?.let { pid -> contacts.firstOrNull { it.personId == pid && it.note.isNotEmpty() }?.note }.orEmpty()
    return DirectoryRow(
        key = memberKey(primary),
        personId = sharedPersonId ?: memberKey(primary),
        members = members,
        primary = primary,
        isFriend = members.any { it.friend != null },
        displayName = primary.nick,
        status = statusOf(members.firstOrNull { it.friend != null } ?: primary, input.presence),
        kind = kind,
        badge = badge,
        last = last,
        waiting = waiting,
        note = note,
        realname = lookupNickCI(primary.net.realnames, primary.nick).orEmpty(),
    )
}

/**
 * Every directory row: members seeded from every query buffer, every friend and every recent call on a
 * known network. A contact contributes a member only with a note or a shared `personId` (count ≥ 2).
 * Ignored nicks are dropped. Rows bucket by `personId`, else solo.
 */
fun buildDirectory(input: DirectoryInput): List<DirectoryRow> {
    val byNetwork = input.networks.associateBy { it.networkId }
    val members = LinkedHashMap<String, DirectoryMember>()
    fun get(net: DirNetwork, nick: String): DirectoryMember {
        val key = contactKey(net.networkId, nick)
        return members.getOrPut(key) { DirectoryMember(net, nick) }
    }
    for (net in input.networks) for (nick in net.queryNicks) get(net, nick)
    for (friend in input.friends) {
        val net = byNetwork[friend.networkId] ?: continue
        val key = contactKey(net.networkId, friend.nick)
        val existing = members[key]
        members[key] = (existing ?: DirectoryMember(net, friend.nick)).copy(net = net, nick = existing?.nick ?: friend.nick, friend = friend)
    }
    for (call in input.calls) {
        val net = byNetwork[call.networkId] ?: continue
        get(net, call.nick)
    }
    val personCounts = HashMap<String, Int>()
    for (contact in input.contacts) {
        if (!byNetwork.containsKey(contact.networkId)) continue
        personCounts[contact.personId] = (personCounts[contact.personId] ?: 0) + 1
    }
    for (contact in input.contacts) {
        val net = byNetwork[contact.networkId] ?: continue
        if (contact.note.isEmpty() && (personCounts[contact.personId] ?: 0) < 2) continue
        val key = contactKey(net.networkId, contact.nick)
        val existing = members[key]
        members[key] = (existing ?: DirectoryMember(net, contact.nick)).copy(net = net, nick = existing?.nick ?: contact.nick, contact = contact)
    }
    val buckets = LinkedHashMap<String, MutableList<DirectoryMember>>()
    val plain = ArrayList<DirectoryMember>()
    for (member in members.values) {
        if (input.isIgnored(member.nick)) continue
        val pid = member.contact?.personId
        if (pid != null) buckets.getOrPut(pid) { ArrayList() }.add(member) else plain.add(member)
    }
    val rows = ArrayList<DirectoryRow>()
    for ((personId, bucket) in buckets) rows.add(makeRow(if (bucket.size > 1) personId else null, bucket, input.calls, input.contacts, input))
    for (member in plain) rows.add(makeRow(null, listOf(member), input.calls, input.contacts, input))
    return rows
}

/** Whether the row matches a raw query: every whitespace-separated term hits nick, network, note or last text. */
fun DirectoryRow.matches(query: String): Boolean {
    val terms = searchTerms(query)
    if (terms.isEmpty()) return true
    return matchesPerson(
        displayName, "",
        terms,
        *members.map { it.nick }.toTypedArray(),
        *members.map { it.net.name }.toTypedArray(),
        note,
        (last as? DirectoryLast.Message)?.text.orEmpty(),
    )
}

fun filterRows(rows: List<DirectoryRow>, filter: PeopleFilter, query: String): List<DirectoryRow> =
    rows.filter { row ->
        when (filter) {
            PeopleFilter.FRIENDS -> if (!(row.isFriend && row.kind == DirectoryKind.PERSON)) false else row.matches(query)
            PeopleFilter.UNREAD -> if (row.badge <= 0) false else row.matches(query)
            PeopleFilter.WAITING -> if (!row.waiting) false else row.matches(query)
            PeopleFilter.ALL -> if (row.kind != DirectoryKind.PERSON) false else row.matches(query)
        }
    }

/** Bots and services, plus the query match. */
fun hiddenRows(rows: List<DirectoryRow>, query: String): List<DirectoryRow> =
    rows.filter { it.kind != DirectoryKind.PERSON && it.matches(query) }

private fun compareDirectoryName(a: DirectoryRow, b: DirectoryRow): Int =
    a.displayName.compareTo(b.displayName, ignoreCase = true)
        .takeIf { it != 0 } ?: a.primary.nick.compareTo(b.primary.nick, ignoreCase = true)

private fun compareDirectoryRecent(a: DirectoryRow, b: DirectoryRow): Int {
    val la = a.last
    val lb = b.last
    if (la != null && lb != null && la.time != lb.time) return lb.time.compareTo(la.time)
    if ((la != null) != (lb != null)) return if (la != null) -1 else 1
    if (a.isFriend != b.isFriend) return if (a.isFriend) -1 else 1
    return compareDirectoryName(a, b)
}

private val onlineRank: Map<PresenceKind?, Int> = mapOf(
    PresenceKind.ONLINE to 0, PresenceKind.AWAY to 1, PresenceKind.OFFLINE to 2, null to 3,
)

fun sortRows(rows: List<DirectoryRow>, sort: PeopleSort): List<DirectoryRow> =
    when (sort) {
        PeopleSort.NAME -> rows.sortedWith(::compareDirectoryName)
        PeopleSort.ONLINE -> rows.sortedWith { a, b ->
            (onlineRank[a.status?.kind] ?: 3).compareTo(onlineRank[b.status?.kind] ?: 3)
                .takeIf { it != 0 } ?: compareDirectoryRecent(a, b)
        }
        PeopleSort.RECENT -> rows.sortedWith(::compareDirectoryRecent)
    }

enum class DayBucket { TODAY, YESTERDAY, EARLIER }

fun dayBucket(t: Long, now: Long): DayBucket {
    val zone = ZoneId.systemDefault()
    val at: LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        at == today -> DayBucket.TODAY
        at == today.minusDays(1) -> DayBucket.YESTERDAY
        else -> DayBucket.EARLIER
    }
}

data class DirectoryGroup(val id: String, val rows: List<DirectoryRow>)

fun groupRows(rows: List<DirectoryRow>, sort: PeopleSort, now: Long): List<DirectoryGroup> {
    if (sort == PeopleSort.NAME) return if (rows.isEmpty()) emptyList() else listOf(DirectoryGroup("all", rows))
    if (sort == PeopleSort.ONLINE) {
        val groups = listOf(
            DirectoryGroup("online", ArrayList()),
            DirectoryGroup("away", ArrayList()),
            DirectoryGroup("offline", ArrayList()),
            DirectoryGroup("other", ArrayList()),
        )
        for (row in rows) {
            val target = when (row.status?.kind) {
                PresenceKind.ONLINE -> 0
                PresenceKind.AWAY -> 1
                PresenceKind.OFFLINE -> 2
                null -> 3
            }
            (groups[target].rows as MutableList).add(row)
        }
        return groups.filter { it.rows.isNotEmpty() }
    }
    val groups = listOf(
        DirectoryGroup("today", ArrayList()),
        DirectoryGroup("yesterday", ArrayList()),
        DirectoryGroup("earlier", ArrayList()),
        DirectoryGroup("none", ArrayList()),
    )
    for (row in rows) {
        val target = row.last?.let {
            when (dayBucket(it.time, now)) {
                DayBucket.TODAY -> 0
                DayBucket.YESTERDAY -> 1
                DayBucket.EARLIER -> 2
            }
        } ?: 3
        (groups[target].rows as MutableList).add(row)
    }
    return groups.filter { it.rows.isNotEmpty() }
}

/** Online now: person rows with a non-offline status (the strip above the list). */
fun onlineNow(rows: List<DirectoryRow>): List<DirectoryRow> =
    rows.filter { it.kind == DirectoryKind.PERSON && it.status != null && it.status.kind != PresenceKind.OFFLINE }

/**
 * The first other person row that looks like the same human (a shared realname of ≥2 chars, or a shared
 * nick on another network), skipping dismissed pairs.
 */
fun linkCandidate(row: DirectoryRow, rows: List<DirectoryRow>, dismissed: Set<String>): DirectoryRow? {
    for (other in rows) {
        if (other.key == row.key || other.kind != DirectoryKind.PERSON) continue
        val pair = listOf(row.key, other.key).sorted().joinToString("|")
        if (dismissed.contains(pair)) continue
        val realEqual = row.realname.length >= 2 && other.realname.length >= 2 &&
            row.realname.equals(other.realname, ignoreCase = true)
        var nickEqual = false
        if (!realEqual) {
            outer@ for (member in row.members) {
                for (candidate in other.members) {
                    if (member.net.networkId != candidate.net.networkId &&
                        ircFold(member.nick) == ircFold(candidate.nick)
                    ) {
                        nickEqual = true
                        break@outer
                    }
                }
            }
        }
        if (realEqual || nickEqual) return other
    }
    return null
}
