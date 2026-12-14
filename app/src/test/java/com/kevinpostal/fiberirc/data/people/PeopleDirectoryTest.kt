package com.kevinpostal.fiberirc.data.people

import com.kevinpostal.fiberirc.data.calls.CallDirection
import com.kevinpostal.fiberirc.data.calls.CallState
import com.kevinpostal.fiberirc.data.calls.CallView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports `site/frontend/src/lib/peopleDirectory.test.ts`. */
class PeopleDirectoryTest {
    private fun net(
        id: String,
        queries: List<String> = emptyList(),
        hasMonitor: Boolean = false,
        away: Map<String, String> = emptyMap(),
        accounts: Map<String, String> = emptyMap(),
        realnames: Map<String, String> = emptyMap(),
    ) = DirNetwork(id, "Net-$id", "tester", hasMonitor, away, accounts, realnames, queries)

    private fun friend(networkId: String, nick: String, account: String = "", lastOnlineAt: Long = 0) =
        Friend("f-$networkId-$nick", networkId, nick, 1, account, lastOnlineAt)

    private fun contact(networkId: String, nick: String, personId: String, note: String = "") =
        Contact(networkId, nick, personId, note, 1)

    private fun call(
        networkId: String = "n",
        nick: String = "oak",
        direction: CallDirection = CallDirection.INCOMING,
        endReason: String = "missed",
        t: Long = 1_000_000,
        seen: Boolean = false,
    ) = CallView(
        "c1", direction, networkId, nick, CallState.ENDED, endReason, null, t, t, t, seen,
    )

    private fun input(
        networks: List<DirNetwork> = emptyList(),
        friends: List<Friend> = emptyList(),
        contacts: List<Contact> = emptyList(),
        calls: List<CallView> = emptyList(),
        messages: Map<String, DirChatLine> = emptyMap(),
        presence: Map<String, Map<String, Boolean?>> = emptyMap(),
        isIgnored: (String) -> Boolean = { _ -> false },
    ) = DirectoryInput(networks, friends, contacts, calls, messages, emptyMap(), presence, isIgnored)

    @Test
    fun foldsContactKeysPerRfc1459() {
        assertEquals(contactKey("n", "Oak["), contactKey("n", "oak{"))
    }

    @Test
    fun splitsSearchTerms() {
        assertEquals(listOf("permafrost", "ali"), searchTerms("  PERMAFROST  ali "))
        assertEquals(emptyList<String>(), searchTerms(""))
    }

    @Test
    fun matchesEveryTermAcrossNickNetworkAndHaystacks() {
        assertTrue(matchesPerson("Alice", "Libera", listOf("alice", "lib"), "note here"))
        assertFalse(matchesPerson("Alice", "Libera", listOf("alice", "nope"), "note here"))
    }

    @Test
    fun classifiesNickProblems() {
        assertEquals("hub.emptyNick", nickProblem(""))
        assertEquals("hub.longNick", nickProblem("x".repeat(65)))
        assertEquals("hub.badNick", nickProblem("a b"))
        assertEquals("hub.channelNick", nickProblem("#chan"))
        assertEquals("", nickProblem("oak"))
    }

    @Test
    fun mergesLinkedContactsWithMostRecentPrimary() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak")), net("b", listOf("elm"))),
                contacts = listOf(contact("a", "oak", "p1"), contact("b", "elm", "p1")),
                messages = mapOf(
                    contactKey("a", "oak") to DirChatLine("hi", false, 200),
                    contactKey("b", "elm") to DirChatLine("hi", false, 100),
                ),
            ),
        )
        assertEquals(1, rows.size)
        assertEquals("p1", rows[0].personId)
        assertEquals(2, rows[0].members.size)
        assertEquals("oak", rows[0].primary.nick)
        assertEquals(contactKey("a", "oak"), rows[0].key)
    }

    @Test
    fun keepsUnlinkedMembersOnOwnKeys() {
        val rows = buildDirectory(input(networks = listOf(net("a", listOf("oak")))))
        assertEquals(1, rows.size)
        assertEquals(contactKey("a", "oak"), rows[0].personId)
        assertFalse(rows[0].isFriend)
        assertEquals("", rows[0].note)
    }

    @Test
    fun dropsIgnoredNicks() {
        val rows = buildDirectory(
            input(networks = listOf(net("a", listOf("oak"))), isIgnored = { it == "oak" }),
        )
        assertTrue(rows.isEmpty())
    }

    @Test
    fun nonFriendHasNullStatus() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak"), hasMonitor = true)),
                presence = mapOf("a" to mapOf("oak" to true)),
            ),
        )
        assertEquals(DirectoryKind.PERSON, rows[0].kind)
        assertNull(rows[0].status)
    }

    @Test
    fun friendWithoutMonitorHasNullStatus() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak"))),
                friends = listOf(friend("a", "oak")),
                presence = mapOf("a" to mapOf("oak" to true)),
            ),
        )
        assertNull(rows[0].status)
    }

    @Test
    fun reportsOnlineStatusWithAwayAndLastOnline() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak"), hasMonitor = true, away = mapOf("Oak" to "lunch"))),
                friends = listOf(friend("a", "oak", account = "oak-acc", lastOnlineAt = 123)),
                presence = mapOf("a" to mapOf("oak" to true)),
            ),
        )
        assertEquals(
            DirectoryStatus(PresenceKind.AWAY, "lunch", 123, false),
            rows[0].status,
        )
    }

    @Test
    fun signedOutOnlyWhenSyncSeesNickLoggedOut() {
        fun status(accounts: Map<String, String>?, account: String, online: Boolean?): Boolean? {
            val rows = buildDirectory(
                input(
                    networks = listOf(net("a", listOf("oak"), hasMonitor = true, accounts = accounts ?: emptyMap())),
                    friends = listOf(friend("a", "oak", account = account)),
                    presence = mapOf("a" to mapOf("oak" to online)),
                ),
            )
            return rows[0].status?.signedOut
        }
        assertEquals(true, status(mapOf("oak" to ""), "oak-acc", true))
        assertEquals(false, status(null, "oak-acc", true))
        assertEquals(false, status(mapOf("other" to ""), "oak-acc", true))
        assertEquals(false, status(mapOf("oak" to ""), "", true))
        assertEquals(false, status(mapOf("oak" to ""), "oak-acc", false))
    }

    @Test
    fun collapsesServicesOutOfAllAndIntoHidden() {
        val rows = buildDirectory(
            input(networks = listOf(net("a", listOf("oak", "NickServ", "Global")))),
        )
        assertEquals(listOf("Global", "NickServ", "oak"), rows.map { it.primary.nick }.sorted())
        assertEquals(1, filterRows(rows, PeopleFilter.ALL, "").size)
        val kinds = rows.associate { it.primary.nick to it.kind }
        assertEquals(DirectoryKind.SERVICE, kinds["NickServ"])
        assertEquals(DirectoryKind.SERVICE, kinds["Global"])
        assertEquals(
            listOf("Global", "NickServ"),
            hiddenRows(rows, "").map { it.primary.nick }.sorted(),
        )
        assertTrue(hiddenRows(rows, "oak").isEmpty())
        assertEquals(1, hiddenRows(rows, "glob").size)
    }

    @Test
    fun countsMissedCallAsWaitingWithBadgeUntilSeen() {
        fun rows(seen: Boolean) = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak"))),
                calls = listOf(call(networkId = "a", t = 1_000_000, seen = seen)),
            ),
        )
        val unseen = rows(false)
        assertEquals(1, unseen.size)
        assertTrue(unseen[0].waiting)
        assertEquals(1, unseen[0].badge)
        assertTrue(unseen[0].last is DirectoryLast.Call)
        assertEquals(0, rows(true)[0].badge)
    }

    @Test
    fun waitingOnInboundMessageButNotOwnLines() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak", "ash"))),
                messages = mapOf(
                    contactKey("a", "oak") to DirChatLine("hi", false, 1_000_000),
                    contactKey("a", "ash") to DirChatLine("hi", true, 1_000_500),
                ),
            ),
        )
        val byNick = rows.associateBy { it.primary.nick }
        assertTrue(byNick.getValue("oak").waiting)
        assertEquals(false, (byNick.getValue("oak").last as DirectoryLast.Message).fromMe)
        assertFalse(byNick.getValue("ash").waiting)
    }

    @Test
    fun sortRecentPutsMessagesFirstThenFriendsThenAZ() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("zed", "amy"))),
                friends = listOf(friend("a", "amy")),
                messages = mapOf(contactKey("a", "zed") to DirChatLine("hi", false, 1_000_000)),
            ),
        )
        assertEquals(listOf("zed", "amy"), sortRows(rows, PeopleSort.RECENT).map { it.primary.nick })
    }

    @Test
    fun sortOnlineOrdersOnlineAwayOfflineNone() {
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak", "ash", "elm", "bob"), hasMonitor = true)),
                friends = listOf(friend("a", "oak"), friend("a", "ash"), friend("a", "elm")),
                presence = mapOf("a" to mapOf("oak" to true, "ash" to true, "elm" to false)),
            ),
        )
        // ash is online but has no away message here; force away via away map below.
        val withAway = buildDirectory(
            input(
                networks = listOf(
                    net("a", listOf("oak", "ash", "elm", "bob"), hasMonitor = true, away = mapOf("ash" to "lunch")),
                ),
                friends = listOf(friend("a", "oak"), friend("a", "ash"), friend("a", "elm")),
                presence = mapOf("a" to mapOf("oak" to true, "ash" to true, "elm" to false)),
            ),
        )
        assertEquals(
            listOf("oak", "ash", "elm", "bob"),
            sortRows(withAway, PeopleSort.ONLINE).map { it.primary.nick },
        )
        assertEquals(
            listOf("online", "away", "offline", "other"),
            groupRows(sortRows(withAway, PeopleSort.ONLINE), PeopleSort.ONLINE, 0).map { it.id },
        )
        assertEquals(rows.size, withAway.size)
    }

    @Test
    fun groupsTodayYesterdayByCalendarDay() {
        val zone = java.time.ZoneId.systemDefault()
        val now = java.util.Date(2026, 5, 15, 12, 0).toInstant()
        val today = now.atZone(zone).toLocalDate().atTime(0, 1).atZone(zone).toInstant().toEpochMilli()
        val yesterday = now.atZone(zone).toLocalDate().minusDays(1).atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
        val rows = buildDirectory(
            input(
                networks = listOf(net("a", listOf("oak", "ash"))),
                messages = mapOf(
                    contactKey("a", "oak") to DirChatLine("hi", false, today),
                    contactKey("a", "ash") to DirChatLine("hi", false, yesterday),
                ),
            ),
        )
        val groups = groupRows(sortRows(rows, PeopleSort.RECENT), PeopleSort.RECENT, now.toEpochMilli())
        assertEquals(listOf("today", "yesterday"), groups.map { it.id })
        assertEquals(listOf("oak"), groups[0].rows.map { it.primary.nick })
        assertEquals(listOf("ash"), groups[1].rows.map { it.primary.nick })
    }

    @Test
    fun onlineNowListsOnlineAndAwayNeverOffline() {
        val rows = buildDirectory(
            input(
                networks = listOf(
                    net("a", listOf("oak", "ash", "elm"), hasMonitor = true, away = mapOf("ash" to "x")),
                ),
                friends = listOf(friend("a", "oak"), friend("a", "ash"), friend("a", "elm")),
                presence = mapOf("a" to mapOf("oak" to true, "ash" to true, "elm" to false)),
            ),
        )
        assertEquals(listOf("ash", "oak"), onlineNow(rows).map { it.primary.nick }.sorted())
    }

    @Test
    fun linkCandidatePrefersRealnameThenCrossNetworkNick() {
        val rows = buildDirectory(
            input(
                networks = listOf(
                    net("a", listOf("oak"), realnames = mapOf("oak" to "Oak Person")),
                    net("b", listOf("elm"), realnames = mapOf("elm" to "oak person")),
                    net("c", listOf("oak")),
                ),
            ),
        )
        val oak = rows.first { it.key == contactKey("a", "oak") }
        assertEquals(contactKey("b", "elm"), linkCandidate(oak, rows, emptySet())?.key)
        val dismissed = setOf(listOf("a:oak", "b:elm").sorted().joinToString("|"))
        assertEquals(contactKey("c", "oak"), linkCandidate(oak, rows, dismissed)?.key)
        assertNull(linkCandidate(oak, rows, dismissed + setOf(listOf("a:oak", "c:oak").sorted().joinToString("|"))))
    }

    @Test
    fun linkCandidateIgnoresShortRealnames() {
        val rows = buildDirectory(
            input(
                networks = listOf(
                    net("a", listOf("oak"), realnames = mapOf("oak" to "x")),
                    net("b", listOf("elm"), realnames = mapOf("elm" to "x")),
                ),
            ),
        )
        assertNull(linkCandidate(rows[0], rows, emptySet()))
    }

    @Test
    fun dayBucketComparesLocalCalendarDates() {
        val zone = java.time.ZoneId.systemDefault()
        fun at(y: Int, m: Int, d: Int, h: Int, min: Int) =
            java.util.Date(y, m, d, h, min).toInstant().toEpochMilli()
        val now = at(2026, 5, 15, 12, 0)
        assertEquals(DayBucket.TODAY, dayBucket(at(2026, 5, 15, 0, 1), now))
        assertEquals(DayBucket.YESTERDAY, dayBucket(at(2026, 5, 14, 23, 59), now))
        assertEquals(DayBucket.EARLIER, dayBucket(at(2026, 5, 13, 12, 0), now))
        assertEquals(zone, zone)
    }
}
