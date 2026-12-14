package com.kevinpostal.fiberirc.ui.people

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kevinpostal.fiberirc.data.irc.ircFold
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallReach
import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.people.ContactRef
import com.kevinpostal.fiberirc.data.people.DirectoryKind
import com.kevinpostal.fiberirc.data.people.DirectoryMember
import com.kevinpostal.fiberirc.data.people.DirectoryRow
import com.kevinpostal.fiberirc.data.people.Friend
import com.kevinpostal.fiberirc.data.people.PresenceKind
import com.kevinpostal.fiberirc.data.people.contactKey
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** Ticks every [intervalMs] while composed (typing dots, call timers, relative times). */
@Composable
fun rememberNow(intervalMs: Long = 5_000L): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(intervalMs) {
        while (true) {
            delay(intervalMs)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** `99+` cap for row badges. */
fun badgeText(badge: Int): String = if (badge > 99) "99+" else badge.toString()

/**
 * Short relative time for a row's last activity (ports web `activityTime`): `now`, `{n}m`, the
 * locale short time today, `Yesterday`, else `MMM d`.
 */
fun activityTime(t: Long, now: Long): String {
    val d = now - t
    if (d < 60_000) return "now"
    if (d < 3_600_000) return "${d / 60_000}m"
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(t).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = at.toLocalDate()
    return when {
        day == today -> DateTimeFormatter.ofPattern("h:mm a").format(at)
        day == today.minusDays(1) -> "Yesterday"
        else -> DateTimeFormatter.ofPattern("MMM d").format(at)
    }
}

/**
 * The person screen's status line: `Online`, `Away[: msg]`, `Offline · {when}`, `Not signed in`
 * (signed out), `Not a friend`, `Service`, `Unknown`.
 */
fun personStatusText(row: DirectoryRow, now: Long): String {
    if (row.kind == DirectoryKind.SERVICE) return "Service"
    val status = row.status
    if (status != null) {
        if (status.signedOut) return "Not signed in"
        return when (status.kind) {
            PresenceKind.ONLINE -> "Online"
            PresenceKind.AWAY -> if (status.away.isNotEmpty()) "Away: ${status.away}" else "Away"
            PresenceKind.OFFLINE ->
                if (status.lastOnlineAt > 0) "Offline · ${activityTime(status.lastOnlineAt, now)}"
                else "Offline"
        }
    }
    if (!row.isFriend) return "Not a friend"
    return "Unknown"
}

/**
 * The person header's subline: `[other nicks] · on {networks} · {status}` (ports the web person
 * header: nick when different, network(s), status text).
 */
fun personSubline(row: DirectoryRow, statusText: String): String {
    val parts = ArrayList<String>(3)
    val primary = row.primary.nick
    val others = row.members.map { it.nick }.distinct().filter { !it.equals(primary, ignoreCase = true) }
    if (others.isNotEmpty()) parts.add(others.joinToString(", "))
    val networks = row.members.map { it.net.name }.distinct()
    parts.add("on ${networks.joinToString(", ")}")
    parts.add(statusText)
    return parts.joinToString(" · ")
}

/** What the person screen's call button does for the active member. */
enum class PersonCallAction {
    CALL, CALLING, ON_CALL, DISABLED_OFFLINE, DISABLED_NEEDS_FRIEND, DISABLED_BUSY,
}

/**
 * Call-button state from dial reachability: an active call with a member shows the timer, an
 * outgoing one cancels, `AVAILABLE` dials, anything else explains why it cannot.
 */
fun personCallAction(
    reach: CallReach,
    outgoingForMember: Boolean,
    activeForMember: Boolean,
    anyActiveCall: Boolean,
): PersonCallAction = when {
    activeForMember -> PersonCallAction.ON_CALL
    outgoingForMember -> PersonCallAction.CALLING
    anyActiveCall -> PersonCallAction.DISABLED_BUSY
    reach == CallReach.AVAILABLE -> PersonCallAction.CALL
    reach == CallReach.NEEDS_FRIEND -> PersonCallAction.DISABLED_NEEDS_FRIEND
    else -> PersonCallAction.DISABLED_OFFLINE
}

/** Whether [call] is with any of [members] (the viewer's network id plus the other party's nick). */
fun callInvolvesMembers(call: CallView, members: List<DirectoryMember>): Boolean =
    members.any { it.net.networkId == call.networkId && it.nick.equals(call.nick, ignoreCase = true) }

/** The newest call with any of the row's members, or null. */
fun latestCallForRow(row: DirectoryRow, calls: List<CallView>): CallView? =
    calls.filter { callInvolvesMembers(it, row.members) }
        .maxByOrNull { it.endedAt ?: it.answeredAt ?: it.createdAt }

/** The friend entry backing a member, if the member is a friend. */
fun friendForMember(friends: List<Friend>, networkId: String, nick: String): Friend? =
    friends.firstOrNull { it.networkId == networkId && ircFold(it.nick) == ircFold(nick) }

/** The stable prefs key for a dismissed "same person?" pair (order-independent). */
fun linkPairKey(a: DirectoryRow, b: DirectoryRow): String =
    listOf(a.key, b.key).sorted().joinToString("|")

/** `web hub.*` nick-problem key → English message (matches `people_*` strings). */
fun nickProblemMessage(problem: String): String = when (problem) {
    "hub.emptyNick" -> "Enter a nickname"
    "hub.longNick" -> "Use at most 64 UTF-8 bytes"
    "hub.badNick" -> "Nicknames cannot contain spaces, commas or control characters"
    "hub.channelNick" -> "Enter a nickname, not a channel"
    else -> ""
}

/** `web hub.*` nick-problem key → `people_*` string for Compose (the `String` form stays for unit tests). */
fun nickProblemMessageRes(problem: String): Int = when (problem) {
    "hub.emptyNick" -> R.string.people_empty_nick
    "hub.longNick" -> R.string.people_long_nick
    "hub.badNick" -> R.string.people_bad_nick
    "hub.channelNick" -> R.string.people_channel_nick
    else -> R.string.people_request_failed
}

/** A nick with an unexpired `+typing` state in [buffer], or null. */
fun typingName(buffer: IrcBuffer?, now: Instant = Instant.now()): String? {
    if (buffer == null) return null
    for ((nick, until) in buffer.typing) {
        if (until.isAfter(now)) return nick
    }
    return null
}

/** Contact refs for every member (for availability and `markSeen`). */
fun DirectoryRow.memberRefs(): List<ContactRef> =
    members.map { ContactRef(it.net.networkId, it.nick) }

/** Availability lookup for one member (`NONE` when the last answer did not cover it). */
fun reachFor(availability: Map<String, CallReach>, networkId: String, nick: String): CallReach =
    availability[contactKey(networkId, nick)] ?: CallReach.NONE
