package com.kevinpostal.fiberirc.data.voice

import com.kevinpostal.fiberirc.data.irc.MediaLinks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The longest position the gateway takes for a synced video. */
internal const val VOICE_WATCH_MAX_POSITION_MS = 86_400_000L

/** How many server-browser commands one request carries, how far one scroll may go, and how long one text may be. */
private const val BROWSER_BATCH_MAX = 16
private const val BROWSER_SCROLL_LIMIT = 2000
private const val BROWSER_TEXT_MAX = 2000

/** Width of the server browser's page in its own pixels, whatever size its picture arrives in. */
internal const val BROWSER_PAGE_WIDTH = 1280

/**
 * A finger's way of [dragPx] over a picture shown [shownWidthPx] wide, in pixels of the server browser's page. The
 * picture shows the whole page width, so both axes share this scale; the size of the received video frame, which
 * the network shrinks at will, plays no part.
 */
internal fun browserPagePixels(dragPx: Float, shownWidthPx: Int): Float = dragPx * BROWSER_PAGE_WIDTH / shownWidthPx

/**
 * What turns [sent], the text a page already has, into [now]: how many characters to delete from its end, then
 * what to type. A keyboard's word in progress changes like this: it grows by a letter, loses one, or is replaced
 * by its correction.
 */
internal fun typedChange(sent: String, now: String): Pair<Int, String> {
    var same = 0
    while (same < sent.length && same < now.length && sent[same] == now[same]) same++
    // Two characters outside the basic plane can share their first half: never cut one in two.
    if (same > 0 && Character.isHighSurrogate(sent[same - 1])) same--
    return sent.codePointCount(same, sent.length) to now.substring(same)
}

/** What "Share link" does with a pasted text, given the room's server browser. */
internal sealed interface ShareLinkStep {
    /** Neither a YouTube link nor an http(s) address. */
    data object Invalid : ShareLinkStep
    /** A YouTube link: it plays in sync for everyone. */
    data class Watch(val videoId: String, val startSeconds: Int) : ShareLinkStep
    /** A website, and this person steers the running server browser: it goes there. */
    data class Navigate(val url: String) : ShareLinkStep
    /** A website while [name] runs a server browser this person may not steer: nothing is sent. */
    data class Taken(val name: String) : ShareLinkStep
    /** A website and no server browser (or one that is closing): a new one starts. */
    data class Start(val url: String) : ShareLinkStep
}

internal fun shareLinkStep(text: String, browser: VoiceBrowserState?): ShareLinkStep {
    MediaLinks.youtubeLink(text)?.let { (videoId, startSeconds) -> return ShareLinkStep.Watch(videoId, startSeconds) }
    val url = MediaLinks.websiteUrl(text) ?: return ShareLinkStep.Invalid
    return when {
        browser?.running != true -> ShareLinkStep.Start(url)
        browser.canControl -> ShareLinkStep.Navigate(url)
        else -> ShareLinkStep.Taken(browser.starterUsername)
    }
}

/**
 * How long ago [VoiceWatchState.positionMs] was true, for the hosted player's `apply`: the server's own delay
 * plus [sinceArrivalMs], the time since the snapshot carrying [watch] arrived. Zero while paused.
 */
internal fun watchElapsedMs(watch: VoiceWatchState, sinceArrivalMs: Long): Long =
    if (watch.playing) (watch.nowMs - watch.updatedAtMs).coerceAtLeast(0) + sinceArrivalMs.coerceAtLeast(0) else 0

/** What the hosted player page (`<site>/watch-player.html`) reports through `window.fiberWatch.take()`. */
internal sealed interface WatchPageEvent {
    /** The page can take `apply`. */
    data object Ready : WatchPageEvent
    /** The local controller changed playback. */
    data class Report(val playing: Boolean, val positionMs: Long) : WatchPageEvent
    /** The device refused to start playback without a tap (or stopped refusing). */
    data class Blocked(val blocked: Boolean) : WatchPageEvent
    /** YouTube cannot play this video here. */
    data class Error(val code: Int) : WatchPageEvent
}

/** The script whose answer [watchPageEvents] reads. */
internal const val WATCH_TAKE_SCRIPT = "window.fiberWatch ? window.fiberWatch.take() : ''"

/**
 * The events in what `WebView.evaluateJavascript` answered for [WATCH_TAKE_SCRIPT]: a JSON-encoded string holding
 * `{"events":[...]}`. Kinds this version does not know are skipped.
 */
internal fun watchPageEvents(answer: String?): List<WatchPageEvent> {
    if (answer == null) return emptyList()
    val events = runCatching {
        val text = (Json.parseToJsonElement(answer) as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (text.isNullOrEmpty()) null else (Json.parseToJsonElement(text) as? JsonObject)?.get("events") as? JsonArray
    }.getOrNull() ?: return emptyList()
    return events.mapNotNull { raw ->
        val event = raw as? JsonObject ?: return@mapNotNull null
        when (event.word("type")) {
            "ready" -> WatchPageEvent.Ready
            "report" -> {
                val playing = (event["playing"] as? JsonPrimitive)?.booleanOrNull
                val position = (event["positionMs"] as? JsonPrimitive)?.doubleOrNull
                if (playing == null || position == null) null else WatchPageEvent.Report(playing, position.toLong())
            }
            "blocked" -> (event["blocked"] as? JsonPrimitive)?.booleanOrNull?.let(WatchPageEvent::Blocked)
            "error" -> WatchPageEvent.Error(event.delta("code"))
            else -> null
        }
    }
}

/** The script handing [watch] to the hosted player page: `window.fiberWatch.apply(json)` with `json` as a string. */
internal fun watchApplyScript(watch: VoiceWatchState, elapsedMs: Long, muted: Boolean): String {
    val json = buildJsonObject {
        put("videoId", watch.videoId); put("playing", watch.playing); put("positionMs", watch.positionMs)
        put("elapsedMs", elapsedMs); put("seq", watch.seq); put("id", watch.id)
        put("canControl", watch.canControl); put("muted", muted)
    }.toString()
    return "window.fiberWatch.apply(${JsonPrimitive(json)})"
}

/** Server-browser commands a touch screen sends. Points are fractions of the page's picture. */
internal object BrowserCommands {
    val back: JsonObject = buildJsonObject { put("type", "back") }
    val forward: JsonObject = buildJsonObject { put("type", "forward") }
    val reload: JsonObject = buildJsonObject { put("type", "reload") }

    /** A tap; [right] for a long press. */
    fun click(x: Float, y: Float, right: Boolean): JsonObject = buildJsonObject {
        put("type", "click"); put("x", x.coerceIn(0f, 1f)); put("y", y.coerceIn(0f, 1f))
        if (right) put("button", "right")
    }

    /** A scroll of [dx], [dy] page pixels with the pointer at [x], [y]. */
    fun scroll(x: Float, y: Float, dx: Int, dy: Int): JsonObject = buildJsonObject {
        put("type", "scroll"); put("x", x.coerceIn(0f, 1f)); put("y", y.coerceIn(0f, 1f))
        put("dx", dx.coerceIn(-BROWSER_SCROLL_LIMIT, BROWSER_SCROLL_LIMIT))
        put("dy", dy.coerceIn(-BROWSER_SCROLL_LIMIT, BROWSER_SCROLL_LIMIT))
    }

    /** One of the gateway's named keys, such as `Enter` or `Backspace`. */
    fun key(name: String): JsonObject = buildJsonObject { put("type", "key"); put("key", name) }

    /**
     * Typed or pasted text as the gateway takes it: it refuses any control character (tab and newline too) and
     * more than 2000 characters, and a refused request costs the whole queue. So each run of control characters
     * becomes one space and the result is cut to 2000 characters. Null for no text at all.
     */
    fun text(typed: String): JsonObject? {
        val clean = StringBuilder()
        var count = 0
        var index = 0
        var inControls = false
        while (index < typed.length && count < BROWSER_TEXT_MAX) {
            val point = typed.codePointAt(index)
            index += Character.charCount(point)
            val control = Character.isISOControl(point)
            if (control && inControls) continue
            inControls = control
            clean.appendCodePoint(if (control) ' '.code else point)
            count++
        }
        if (count == 0) return null
        return buildJsonObject { put("type", "text"); put("text", clean.toString()) }
    }
}

/**
 * Takes at most 16 commands off the front of [queue] for one request: consecutive pointer moves keep only the
 * last, and consecutive scrolls add up (each axis within ±2000).
 */
internal fun takeBrowserBatch(queue: MutableList<JsonObject>): List<JsonObject> {
    val batch = ArrayList<JsonObject>(BROWSER_BATCH_MAX)
    var taken = 0
    for (command in queue) {
        val merged = batch.lastOrNull()?.let { mergedBrowserCommand(it, command) }
        if (merged != null) batch[batch.lastIndex] = merged
        else if (batch.size == BROWSER_BATCH_MAX) break
        else batch += command
        taken++
    }
    queue.subList(0, taken).clear()
    return batch
}

private fun JsonObject.word(key: String): String? = (this[key] as? JsonPrimitive)?.content
private fun JsonObject.delta(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0

/** [next] folded into [last] when the two are one gesture, else null. */
private fun mergedBrowserCommand(last: JsonObject, next: JsonObject): JsonObject? {
    val type = last.word("type")
    if (type != next.word("type")) return null
    return when (type) {
        "pointer" -> next.takeIf { last.word("action") == "move" && next.word("action") == "move" }
        "scroll" -> JsonObject(next + listOf("dx", "dy").associateWith { axis ->
            JsonPrimitive((last.delta(axis) + next.delta(axis)).coerceIn(-BROWSER_SCROLL_LIMIT, BROWSER_SCROLL_LIMIT))
        })
        else -> null
    }
}

/**
 * Which of the media server's membership events are a person coming or going. Those events name a session and
 * arrive before the roster does, and the server browser's bot must come and go silently.
 */
internal class VoiceMembershipRule {
    private val waiting = HashSet<String>()
    /** Sessions a snapshot has named as a bot. Kept, because the roster can drop a bot before the media server reports it gone. */
    private val bots = HashSet<String>()

    private fun learnBots(room: VoiceRoom?) {
        room?.browser?.botSessionId?.let { bots += it }
        room?.participants?.forEach { if (it.bot) bots += it.sessionId }
    }
    private fun isBot(room: VoiceRoom?, session: String): Boolean {
        learnBots(room)
        return session in bots
    }

    /** A session connected. True plays the join sound now; a session the roster does not know yet waits for [settle]. */
    fun joined(session: String, room: VoiceRoom?): Boolean {
        if (isBot(room, session)) return false
        if (room?.participants?.any { it.sessionId == session } == true) return true
        waiting += session
        return false
    }

    /**
     * A session disconnected. True plays the leave sound. A session that left before any snapshot named it is
     * silent, like its join was: a bot that came and went between two snapshots is that case.
     */
    fun left(session: String, room: VoiceRoom?): Boolean {
        val pending = waiting.remove(session)
        return !isBot(room, session) && !pending
    }

    /**
     * A snapshot arrived. Each waiting session it names is decided: true plays the join sound once when one of them
     * is a person. A session it does not name yet keeps waiting, because the roster only lists a session once the
     * gateway has seen it connect, which can be after the media server told this client.
     */
    fun settle(room: VoiceRoom): Boolean {
        learnBots(room)
        if (waiting.isEmpty()) return false
        var play = false
        val sessions = waiting.iterator()
        while (sessions.hasNext()) {
            val session = sessions.next()
            val bot = session in bots
            if (!bot && room.participants?.none { it.sessionId == session } != false) continue
            sessions.remove()
            if (!bot) play = true
        }
        return play
    }

    fun clear() { waiting.clear(); bots.clear() }
}
