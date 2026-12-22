package com.kevinpostal.fiberirc.ui.people

import com.kevinpostal.fiberirc.data.calls.CallDirection
import com.kevinpostal.fiberirc.data.calls.CallReach
import com.kevinpostal.fiberirc.data.calls.CallState
import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.people.ContactRef
import com.kevinpostal.fiberirc.data.people.DirectoryKind
import com.kevinpostal.fiberirc.data.people.DirectoryLast
import com.kevinpostal.fiberirc.data.people.DirectoryMember
import com.kevinpostal.fiberirc.data.people.DirectoryRow
import com.kevinpostal.fiberirc.data.people.DirectoryStatus
import com.kevinpostal.fiberirc.data.people.DirNetwork
import com.kevinpostal.fiberirc.data.people.Friend
import com.kevinpostal.fiberirc.data.people.PresenceKind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Non-trivial Phase 5 presentation logic: status lines, sublines and call-button state. */
class PeopleUiTest {
    private fun net(id: String, name: String = "Net-$id", monitor: Boolean = true) =
        DirNetwork(id, name, "me", monitor, emptyMap(), emptyMap(), emptyMap(), listOf("oak"))

    private fun member(networkId: String, nick: String) = DirectoryMember(net(networkId), nick)

    private fun row(
        members: List<DirectoryMember> = listOf(member("n", "oak")),
        status: DirectoryStatus? = null,
        kind: DirectoryKind = DirectoryKind.PERSON,
        isFriend: Boolean = true,
        displayName: String = "oak",
        last: DirectoryLast? = null,
    ) = DirectoryRow(
        key = "n:oak", personId = "", members = members, primary = members.first(),
        isFriend = isFriend, displayName = displayName, status = status, kind = kind,
        badge = 0, last = last, waiting = false, note = "", realname = "",
    )

    private fun status(
        kind: PresenceKind,
        away: String = "",
        lastOnlineAt: Long = 0L,
        signedOut: Boolean = false,
    ) = DirectoryStatus(kind, away, lastOnlineAt, signedOut)

    @Test
    fun statusTextCoversEverySublineCase() {
        val now = 1_700_000_000_000L
        assertEquals("Service", personStatusText(row(kind = DirectoryKind.SERVICE), now))
        assertEquals("Online", personStatusText(row(status = status(PresenceKind.ONLINE)), now))
        assertEquals("Away", personStatusText(row(status = status(PresenceKind.AWAY)), now))
        assertEquals(
            "Away: lunch",
            personStatusText(row(status = status(PresenceKind.AWAY, away = "lunch")), now),
        )
        assertEquals("Offline", personStatusText(row(status = status(PresenceKind.OFFLINE)), now))
        assertEquals(
            "Offline · 5m",
            personStatusText(row(status = status(PresenceKind.OFFLINE, lastOnlineAt = now - 5 * 60_000)), now),
        )
        assertEquals(
            "Not signed in",
            personStatusText(row(status = status(PresenceKind.ONLINE, signedOut = true)), now),
        )
        assertEquals("Not a friend", personStatusText(row(status = null, isFriend = false), now))
        assertEquals("Unknown", personStatusText(row(status = null, isFriend = true), now))
    }

    @Test
    fun sublineJoinsOtherNicksNetworksAndStatus() {
        val members = listOf(member("n1", "oak"), member("n2", "oak_"))
        val text = personSubline(row(members = members), "Online")
        assertEquals("oak_ · on Net-n1, Net-n2 · Online", text)
        assertEquals("on Net-n · Offline", personSubline(row(), "Offline"))
    }

    @Test
    fun callButtonStateFromReach() {
        assertEquals(
            PersonCallAction.CALL,
            personCallAction(CallReach.AVAILABLE, outgoingForMember = false, activeForMember = false, anyActiveCall = false),
        )
        assertEquals(
            PersonCallAction.CALLING,
            personCallAction(CallReach.AVAILABLE, outgoingForMember = true, activeForMember = false, anyActiveCall = false),
        )
        assertEquals(
            PersonCallAction.ON_CALL,
            personCallAction(CallReach.OFFLINE, outgoingForMember = false, activeForMember = true, anyActiveCall = true),
        )
        assertEquals(
            PersonCallAction.DISABLED_BUSY,
            personCallAction(CallReach.AVAILABLE, outgoingForMember = false, activeForMember = false, anyActiveCall = true),
        )
        assertEquals(
            PersonCallAction.DISABLED_NEEDS_FRIEND,
            personCallAction(CallReach.NEEDS_FRIEND, outgoingForMember = false, activeForMember = false, anyActiveCall = false),
        )
        assertEquals(
            PersonCallAction.DISABLED_OFFLINE,
            personCallAction(CallReach.OFFLINE, outgoingForMember = false, activeForMember = false, anyActiveCall = false),
        )
        assertEquals(
            PersonCallAction.DISABLED_OFFLINE,
            personCallAction(CallReach.NONE, outgoingForMember = false, activeForMember = false, anyActiveCall = false),
        )
    }

    @Test
    fun badgeTextCapsAt99() {
        assertEquals("0", badgeText(0))
        assertEquals("7", badgeText(7))
        assertEquals("99+", badgeText(100))
        assertEquals("99+", badgeText(1000))
    }

    @Test
    fun activityTimeBuckets() {
        val evening = LocalDate.of(2023, 11, 14).atTime(22, 0).atZone(ZoneId.systemDefault())
        val now = evening.toInstant().toEpochMilli()
        assertEquals("now", activityTime(now - 1_000, now))
        assertEquals("5m", activityTime(now - 5 * 60_000, now))

        val morning = evening.withHour(2)
        val yesterday = evening.minusDays(1).withHour(23)
        val older = evening.minusDays(5)
        assertEquals(DateTimeFormatter.ofPattern("h:mm a").format(morning), activityTime(morning.toInstant().toEpochMilli(), now))
        assertEquals("Yesterday", activityTime(yesterday.toInstant().toEpochMilli(), now))
        assertEquals(DateTimeFormatter.ofPattern("MMM d").format(older), activityTime(older.toInstant().toEpochMilli(), now))
    }

    @Test
    fun linkPairKeyIsOrderIndependent() {
        val a = row(members = listOf(member("n1", "oak")))
        val b = row(members = listOf(member("n2", "oak")))
        assertEquals(linkPairKey(a, b), linkPairKey(b, a))
    }

    @Test
    fun callsMatchMembersAndLatestWins() {
        val members = listOf(member("n", "oak"), member("m", "pine"))
        val old = CallView("1", CallDirection.OUTGOING, "n", "Oak", CallState.ENDED, "completed", null, 100, 110, 200, true)
        val new = CallView("2", CallDirection.INCOMING, "m", "pine", CallState.ENDED, "missed", null, 300, null, 400, false)
        val other = CallView("3", CallDirection.INCOMING, "n", "birch", CallState.ENDED, "missed", null, 500, null, 600, false)
        val r = row(members = members)
        assertTrue(callInvolvesMembers(old, members))
        assertEquals(new, latestCallForRow(r, listOf(old, new, other)))
        assertNull(latestCallForRow(r, listOf(other)))
    }

    @Test
    fun friendLookupFoldsCase() {
        val friends = listOf(Friend("f1", "n", "Oak", 1, "oak", 0))
        assertEquals("f1", friendForMember(friends, "n", "oak")?.id)
        assertEquals("f1", friendForMember(friends, "n", "OAK")?.id)
        assertNull(friendForMember(friends, "m", "oak"))
    }

    @Test
    fun reachFallsBackToNone() {
        assertEquals(CallReach.AVAILABLE, reachFor(mapOf("n:oak" to CallReach.AVAILABLE), "n", "Oak"))
        assertEquals(CallReach.NONE, reachFor(emptyMap(), "n", "oak"))
    }

    @Test
    fun typingNameFindsUnexpiredState() {
        val buffer = IrcBuffer("oak", IrcBufferKind.QUERY)
        buffer.typing["oak"] = Instant.now().plusSeconds(60)
        buffer.typing["old"] = Instant.now().minusSeconds(1)
        assertEquals("oak", typingName(buffer))
        assertNull(typingName(null))
        assertNull(typingName(IrcBuffer("pine", IrcBufferKind.QUERY)))
    }

    @Test
    fun nickProblemMessagesMatchStrings() {
        assertEquals("Enter a nickname", nickProblemMessage("hub.emptyNick"))
        assertEquals("Use at most 64 UTF-8 bytes", nickProblemMessage("hub.longNick"))
        assertEquals(
            "Nicknames cannot contain spaces, commas or control characters",
            nickProblemMessage("hub.badNick"),
        )
        assertEquals("Enter a nickname, not a channel", nickProblemMessage("hub.channelNick"))
        assertEquals("", nickProblemMessage(""))
    }

    @Test
    fun memberRefsCoverEveryMember() {
        val r = row(members = listOf(member("n1", "oak"), member("n2", "oak")))
        assertEquals(
            listOf(ContactRef("n1", "oak"), ContactRef("n2", "oak")),
            r.memberRefs(),
        )
    }
}
