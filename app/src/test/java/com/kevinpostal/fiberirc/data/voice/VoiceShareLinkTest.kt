package com.kevinpostal.fiberirc.data.voice

import com.kevinpostal.fiberirc.data.irc.MediaLinks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceShareLinkTest {
    private val video = "dQw4w9WgXcQ"

    private fun person(session: String, bot: Boolean = false) = VoiceParticipant(
        accountId = "account-$session", sessionId = session, username = session, avatarUrl = null,
        role = VoiceRole.MEMBER, muted = false, deafened = false, serverMuted = false, bot = bot,
    )

    private fun browser(status: String = "live", canControl: Boolean = true, botSession: String? = "bot") = VoiceBrowserState(
        id = "browser-1", status = status, url = "https://example.com/", title = "Example",
        starterAccountId = "starter", starterUsername = "kev", botAccountId = "bot-account",
        botSessionId = botSession, startedAtMs = 0, canControl = canControl,
    )

    private fun room(vararg people: VoiceParticipant, browser: VoiceBrowserState? = null) = VoiceRoom(
        id = "lobby", slug = "lobby", name = "Lobby", description = "",
        visibility = VoiceVisibility.PUBLIC, joinPolicy = VoiceJoinPolicy.MEMBERS, speakPolicy = VoiceSpeakPolicy.MEMBERS,
        capacity = 12, revision = "1", closed = false, isDefault = true,
        canJoin = true, canSpeak = true, canModerate = false, canManage = false,
        participantCount = people.size, participants = people.toList(), browser = browser,
    )

    @Test
    fun youtubeLinksGiveTheVideoAndWhereItStarts() {
        assertEquals(video to 65, MediaLinks.youtubeLink("youtu.be/$video?t=1m5s"))
        assertEquals(video to 0, MediaLinks.youtubeLink("youtube.com/shorts/$video"))
        assertEquals(video to 90, MediaLinks.youtubeLink("  https://www.YouTube.com/watch?v=$video&t=90  "))
        assertEquals(video to 0, MediaLinks.youtubeLink("//m.youtube.com/watch?v=$video"))
        assertNull(MediaLinks.youtubeLink("example.com/watch?v=$video"))
        assertNull(MediaLinks.youtubeLink("youtube.com/watch?v=tooShort"))
        assertNull(MediaLinks.youtubeLink("javascript:alert(1)"))
        assertNull(MediaLinks.youtubeLink(""))
    }

    @Test
    fun websiteAddressesBecomeAbsoluteHttpLinksOrNothing() {
        assertEquals("https://example.com/a", MediaLinks.websiteUrl("example.com/a"))
        assertEquals("https://example.com/", MediaLinks.websiteUrl("  example.com "))
        assertEquals("http://example.com/?q=1", MediaLinks.websiteUrl("HTTP://Example.com?q=1"))
        // A colon followed by a digit is a port, not a scheme.
        assertEquals("https://localhost:8080/x", MediaLinks.websiteUrl("localhost:8080/x"))
        // What a browser's address bar takes: characters a strict parser refuses are percent-encoded, not refused.
        assertEquals("https://example.com/a%20b", MediaLinks.websiteUrl("example.com/a b"))
        assertEquals("https://example.com/search?q=a%7Cb", MediaLinks.websiteUrl("example.com/search?q=a|b"))
        assertEquals("https://example.com/%7Bid%7D?x=%5E%22%3C%3E", MediaLinks.websiteUrl("https://example.com/{id}?x=^\"<>"))
        assertNull(MediaLinks.websiteUrl("exa mple.com/a"))
        assertNull(MediaLinks.websiteUrl("javascript:alert(1)"))
        assertNull(MediaLinks.websiteUrl("mailto:someone@example.com"))
        assertNull(MediaLinks.websiteUrl("ftp://example.com/a"))
        assertNull(MediaLinks.websiteUrl("https://"))
        assertNull(MediaLinks.websiteUrl("   "))
    }

    @Test
    fun aLinkGoesToTheVideoTheRunningBrowserOrANewBrowser() {
        assertEquals(ShareLinkStep.Watch(video, 65), shareLinkStep("youtu.be/$video?t=1m5s", browser()))
        assertEquals(ShareLinkStep.Start("https://example.com/a"), shareLinkStep("example.com/a", null))
        // A browser that is closing is no browser: the start waits for it instead.
        assertEquals(ShareLinkStep.Start("https://example.com/a"), shareLinkStep("example.com/a", browser("stopping")))
        assertEquals(ShareLinkStep.Navigate("https://example.com/a"), shareLinkStep("example.com/a", browser("live")))
        assertEquals(ShareLinkStep.Navigate("https://example.com/a"), shareLinkStep("example.com/a", browser("starting")))
        assertEquals(ShareLinkStep.Taken("kev"), shareLinkStep("example.com/a", browser("live", canControl = false)))
        assertEquals(ShareLinkStep.Invalid, shareLinkStep("javascript:alert(1)", null))
        assertEquals(ShareLinkStep.Invalid, shareLinkStep("  ", browser()))
    }

    private fun move(x: Double) = buildJsonObject { put("type", "pointer"); put("action", "move"); put("x", x); put("y", 0.5) }
    private fun scroll(dx: Int, dy: Int, x: Double = 0.5) = buildJsonObject { put("type", "scroll"); put("x", x); put("y", 0.5); put("dx", dx); put("dy", dy) }

    @Test
    fun aBatchKeepsTheLastMoveAddsScrollsAndStopsAtSixteen() {
        val moves = mutableListOf(move(0.1), move(0.2), move(0.3))
        assertEquals(listOf(move(0.3)), takeBrowserBatch(moves))
        assertTrue(moves.isEmpty())

        val clicks = MutableList(20) { BrowserCommands.click(it / 20f, 0.5f, right = false) }
        val all = clicks.toList()
        assertEquals(all.take(16), takeBrowserBatch(clicks))
        assertEquals(all.drop(16), takeBrowserBatch(clicks))
        assertTrue(takeBrowserBatch(clicks).isEmpty())

        val scrolls = mutableListOf(scroll(0, 1500, x = 0.1), scroll(-30, 1500, x = 0.9))
        assertEquals(listOf(scroll(-30, 2000, x = 0.9)), takeBrowserBatch(scrolls))

        // Only neighbours merge: a press between two moves keeps both, in order.
        val down = buildJsonObject { put("type", "pointer"); put("action", "down"); put("x", 0.2); put("y", 0.5) }
        val mixed = mutableListOf(move(0.1), down, move(0.3), scroll(0, 10), BrowserCommands.back, scroll(0, 10))
        assertEquals(listOf(move(0.1), down, move(0.3), scroll(0, 10), BrowserCommands.back, scroll(0, 10)), takeBrowserBatch(mixed))
    }

    @Test
    fun touchCommandsStayInsideWhatTheGatewayTakes() {
        val click = BrowserCommands.click(1.2f, -0.1f, right = true)
        assertEquals(1f, click.getValue("x").jsonPrimitive.content.toFloat())
        assertEquals(0f, click.getValue("y").jsonPrimitive.content.toFloat())
        assertEquals("right", click.getValue("button").jsonPrimitive.content)
        assertFalse("button" in BrowserCommands.click(0.5f, 0.5f, right = false))
        assertEquals(-2000, BrowserCommands.scroll(0.5f, 0.5f, -5000, 3).getValue("dx").jsonPrimitive.int)
        assertEquals(buildJsonObject { put("type", "key"); put("key", "Backspace") }, BrowserCommands.key("Backspace"))
    }

    @Test
    fun aDragScrollsThePageByTheFingersWayWhateverSizeThePictureArrivesIn() {
        // The page is 1280 wide. Shown 320 px wide it is a quarter of its size, so 100 px of finger are 400 of page,
        // for a 1280x720 frame as for a 640x360 one: the frame's size is no input.
        assertEquals(400f, browserPagePixels(100f, 320), 0f)
        assertEquals(-400f, browserPagePixels(-100f, 320), 0f)
        assertEquals(100f, browserPagePixels(100f, BROWSER_PAGE_WIDTH), 0f)
        // Less than a page pixel stays a fraction for the caller to carry over.
        assertEquals(0.5f, browserPagePixels(1f, 2560), 0f)
    }

    @Test
    fun aWordInProgressReachesThePageAsTheDifferenceToWhatItHas() {
        // A suggesting keyboard rewrites its word letter by letter; the page must end with "the", not "tththe".
        assertEquals(0 to "t", typedChange("", "t"))
        assertEquals(0 to "h", typedChange("t", "th"))
        assertEquals(0 to "e", typedChange("th", "the"))
        assertEquals(0 to "", typedChange("the", "the"))
        // Backspace inside the word, and the keyboard's correction of a finished one.
        assertEquals(1 to "", typedChange("the", "th"))
        assertEquals(2 to "he", typedChange("teh", "the"))
        assertEquals(3 to "", typedChange("the", ""))
        // Counted in characters, and never half of one.
        assertEquals(1 to "", typedChange("a😀", "a"))
        assertEquals(1 to "😁", typedChange("😀", "😁"))
        assertEquals(0 to "😁", typedChange("😀", "😀😁"))
    }

    @Test
    fun typedTextCarriesNoControlCharactersAndAtMostTwoThousand() {
        fun sent(typed: String) = BrowserCommands.text(typed)?.getValue("text")?.jsonPrimitive?.content
        // The gateway refuses tab and newline like any other control character: each run becomes one space.
        assertEquals("first second", sent("first\tsecond"))
        assertEquals("héllo wörld ", sent("héllo\r\n\twörld\u0007"))
        assertEquals(" ", sent("\n\t\u0085"))
        // Counted in characters, not UTF-16 units.
        val long = sent("😀".repeat(2500))!!
        assertEquals(2000, long.codePointCount(0, long.length))
        assertEquals("a".repeat(1999) + " ", sent("a".repeat(1999) + "\n\n" + "b"))
        assertNull(sent(""))
    }

    @Test
    fun aBotComesAndGoesWithoutASound() {
        val rule = VoiceMembershipRule()
        val before = room(person("me"), person("alice"))
        val withBot = room(person("me"), person("alice"), person("bot", bot = true))
        // The roster already names the session.
        assertTrue(rule.joined("alice", before))
        assertFalse(rule.joined("bot", withBot))
        assertFalse(rule.left("bot", withBot))
        assertTrue(rule.left("alice", withBot))
        // The browser's state names its bot before the roster does.
        assertFalse(VoiceMembershipRule().joined("bot", room(person("me"), browser = browser(botSession = "bot"))))
        assertFalse(VoiceMembershipRule().left("bot", room(person("me"), browser = browser(botSession = "bot"))))
    }

    @Test
    fun aJoinTheRosterDoesNotKnowYetWaitsForTheSnapshotThatNamesIt() {
        val rule = VoiceMembershipRule()
        val before = room(person("me"))
        assertFalse(rule.joined("carol", before))
        // A snapshot from before the gateway saw the session decides nothing.
        assertFalse(rule.settle(before))
        assertTrue(rule.settle(room(person("me"), person("carol"))))
        // Once.
        assertFalse(rule.settle(room(person("me"), person("carol"))))

        assertFalse(rule.joined("bot", before))
        assertFalse(rule.settle(room(person("me"), person("carol"), person("bot", bot = true))))
        assertFalse(rule.settle(room(person("me"), person("carol"), person("bot", bot = true))))
        // The roster drops a stopped browser's bot before the media server reports it gone.
        assertFalse(rule.left("bot", room(person("me"), person("carol"))))

        // A session that came and went before any snapshot named it makes no sound at all.
        assertFalse(rule.joined("dave", before))
        assertFalse(rule.left("dave", before))
        assertFalse(rule.settle(room(person("me"), person("dave"))))
    }

    @Test
    fun elapsedTimeCountsTheServersDelayAndTheWaitSinceArrival() {
        val playing = VoiceWatchState("watch-1", video, true, 12_000, 1_000_000, 1_001_234, 7, "starter", "kev", 990_000, true)
        assertEquals(1_234 + 500, watchElapsedMs(playing, 500))
        assertEquals(1_234, watchElapsedMs(playing, -20))
        assertEquals(0, watchElapsedMs(playing.copy(playing = false), 500))
    }

    @Test
    fun thePlayerPageIsHandedTheStateAsAStringAndAnswersWithEvents() {
        val watch = VoiceWatchState("watch-1", video, true, 12_000, 1_000_000, 1_001_234, 7, "starter", "kev", 990_000, true)
        val script = watchApplyScript(watch, 1_734, muted = true)
        assertTrue(script.startsWith("window.fiberWatch.apply(\"") && script.endsWith("\")"))
        val argument = Json.parseToJsonElement(script.removePrefix("window.fiberWatch.apply(").removeSuffix(")")).jsonPrimitive
        assertTrue(argument.isString)
        assertEquals(
            Json.parseToJsonElement("""{"videoId":"$video","playing":true,"positionMs":12000,"elapsedMs":1734,"seq":7,"id":"watch-1","canControl":true,"muted":true}"""),
            Json.parseToJsonElement(argument.content) as JsonObject,
        )

        // `evaluateJavascript` answers with the page's string, JSON-encoded once more.
        val answer = JsonPrimitive(
            """{"events":[{"type":"ready"},{"type":"title","title":"A video"},{"type":"report","playing":false,"positionMs":65000},""" +
                """{"type":"blocked","blocked":true},{"type":"error","code":150},{"type":"later","x":1}]}""",
        ).toString()
        assertEquals(
            listOf(WatchPageEvent.Ready, WatchPageEvent.Report(false, 65_000), WatchPageEvent.Blocked(true), WatchPageEvent.Error(150)),
            watchPageEvents(answer),
        )
        // Before the page has loaded, and for anything that is not the page's answer.
        for (nothing in listOf(null, "null", "\"\"", "{}", "\"not json\"", "\"{\\\"events\\\":7}\"")) {
            assertTrue("$nothing", watchPageEvents(nothing).isEmpty())
        }
    }
}
