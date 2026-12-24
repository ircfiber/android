package com.kevinpostal.fiberirc.ui.chat

import android.os.SystemClock
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** A word the spell checker flagged: [start, end) in the text it checked, with its replacements. */
data class Misspelling(val start: Int, val end: Int, val suggestions: List<String>)

/** Key of a suggestion in the text toolbar. */
internal data class SpellingSuggestion(val text: String)

/** The composer's spelling rules: which flagged words to underline, and replacing one with a suggestion. */
object ComposerSpelling {
    /**
     * [flagged] minus what a chat line spells on purpose (the Linux client's `Spelling.cpp` has the same rules): the
     * first word of a /command, #channels and &channels, anything with an @, links, :emoji: codes, words with digits or
     * underscores, single letters, and ranges outside [text].
     */
    fun misspellings(text: String, flagged: List<Misspelling>): List<Misspelling> =
        flagged.filter { it.start >= 0 && it.start < it.end && it.end <= text.length && !onPurpose(text, it.start, it.end) }

    private fun onPurpose(text: String, start: Int, end: Int): Boolean {
        var from = start
        while (from > 0 && !text[from - 1].isWhitespace()) from--
        var to = end
        while (to < text.length && !text[to].isWhitespace()) to++
        val token = text.substring(from, to)
        // The whole run of word characters: a checker that splits `foo_bar` or `abc123` still flags part of one word.
        var wordStart = start
        while (wordStart > 0 && text[wordStart - 1].isWordPart()) wordStart--
        var wordEnd = end
        while (wordEnd < text.length && text[wordEnd].isWordPart()) wordEnd++
        val word = text.substring(wordStart, wordEnd)
        return (from == 0 && ComposerSend.isCommand(text)) || token[0] == '#' || token[0] == '&' || '@' in token ||
            "://" in token || token.startsWith("www.", ignoreCase = true) ||
            (token.length > 2 && token.startsWith(':') && token.endsWith(':')) ||
            word.any { it.isDigit() || it == '_' } || word.codePointCount(0, word.length) == 1
    }

    private fun Char.isWordPart(): Boolean = isLetterOrDigit() || this == '_'

    /** [misses] of [checked] that still hold in [text]: those before the first changed character. */
    fun current(checked: String, text: String, misses: List<Misspelling>): List<Misspelling> {
        val same = checked.commonPrefixWith(text).length
        return misses.filter { it.end <= same }
    }

    /** What to underline: never inside the IME's composing region, nor the word the caret sits right after while typing. */
    fun visible(misses: List<Misspelling>, value: TextFieldValue, focused: Boolean): List<Misspelling> = misses.filter { m ->
        val composing = value.composition
        val typing = focused && value.selection.collapsed && value.selection.end == m.end
        !typing && (composing == null || composing.end <= m.start || composing.start >= m.end)
    }

    /** The misspelling [selection] lies in. */
    fun at(misses: List<Misspelling>, selection: TextRange): Misspelling? =
        misses.firstOrNull { selection.min >= it.start && selection.max <= it.end }

    /** [value] with [miss] replaced by [suggestion], the caret after it. */
    fun replace(value: TextFieldValue, miss: Misspelling, suggestion: String): TextFieldValue =
        TextFieldValue(value.text.replaceRange(miss.start, miss.end, suggestion), TextRange(miss.start + suggestion.length))
}

/**
 * The spell checker the user picked in system Settings, one request in flight at a time. A request unanswered after
 * 2 s counts as lost; answers to an earlier request are dropped (a cookie of 0, from a service that doesn't echo it,
 * is accepted). With spell checking turned off in Settings there is no session and nothing is flagged.
 */
class ComposerSpellChecker(private val services: TextServicesManager?) : SpellCheckerSession.SpellCheckerSessionListener {
    /** The text [misses] were found in. */
    var checked by mutableStateOf("")
        private set
    var misses by mutableStateOf(emptyList<Misspelling>())
        private set
    private var session: SpellCheckerSession? = null
    private var latest = ""
    private var inFlight: String? = null
    private var inFlightId = 0
    private var nextId = 0
    private var sentAt = 0L

    fun check(text: String) {
        latest = text
        if (inFlight != null && SystemClock.uptimeMillis() - sentAt < 2_000) return
        send(text)
    }

    fun clear() {
        latest = ""
        inFlight = null
        checked = ""
        misses = emptyList()
    }

    private fun send(text: String) {
        val s = session ?: services?.newSpellCheckerSession(null, null, this, true)?.also { session = it }
        if (s == null) {
            inFlight = null
            return
        }
        inFlight = text
        inFlightId = ++nextId
        sentAt = SystemClock.uptimeMillis()
        s.getSentenceSuggestions(arrayOf(TextInfo(text, 0, text.length, inFlightId, inFlightId)), 5)
    }

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo?>?) {
        val sentences = results.orEmpty().filterNotNull()
        val cookie = sentences.firstNotNullOfOrNull { s ->
            (0 until s.suggestionsCount).firstNotNullOfOrNull { s.getSuggestionsInfoAt(it) }
        }?.cookie ?: 0
        if (cookie in 1 until inFlightId) return // an earlier request's late answer
        val text = inFlight ?: return
        inFlight = null
        if (text != latest) {
            if (latest.isNotBlank()) send(latest)
            return
        }
        val flagged = buildList {
            for (s in sentences) for (i in 0 until s.suggestionsCount) {
                val info = s.getSuggestionsInfoAt(i) ?: continue
                if ((info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO) == 0) continue
                val start = s.getOffsetAt(i)
                add(Misspelling(start, start + s.getLengthAt(i), (0 until maxOf(info.suggestionsCount, 0)).map(info::getSuggestionAt)))
            }
        }
        checked = text
        misses = ComposerSpelling.misspellings(text, flagged)
    }

    override fun onGetSuggestions(results: Array<out SuggestionsInfo?>?) = Unit

    fun close() {
        session?.close()
        session = null
    }
}

/** The composer's spell checker: checks [text] 250 ms after it stops changing. */
@Composable
fun rememberComposerSpellChecker(text: String, enabled: Boolean): ComposerSpellChecker {
    val context = LocalContext.current
    val checker = remember(context) { ComposerSpellChecker(context.getSystemService(TextServicesManager::class.java)) }
    DisposableEffect(checker) { onDispose { checker.close() } }
    LaunchedEffect(checker, text, enabled) {
        if (!enabled || text.isBlank()) {
            checker.clear()
            return@LaunchedEffect
        }
        delay(250)
        checker.check(text)
    }
    return checker
}

/** A wavy line under each of [misses], on every line it covers. */
fun DrawScope.drawMisspellings(layout: TextLayoutResult, misses: List<Misspelling>, color: Color) {
    val step = 2.dp.toPx()
    val amplitude = 1.dp.toPx()
    val below = 2.dp.toPx()
    val stroke = Stroke(width = 1.dp.toPx())
    val length = layout.layoutInput.text.length
    for (m in misses) {
        if (m.end > length) continue
        for (line in layout.getLineForOffset(m.start)..layout.getLineForOffset(m.end - 1)) {
            val from = maxOf(m.start, layout.getLineStart(line))
            val to = minOf(m.end, layout.getLineEnd(line, visibleEnd = true))
            if (from >= to) continue
            val a = layout.getBoundingBox(from)
            val b = layout.getBoundingBox(to - 1)
            val left = minOf(a.left, b.left)
            val right = maxOf(a.right, b.right)
            val y = layout.getLineBaseline(line) + below
            val path = Path().apply {
                moveTo(left, y)
                var x = left
                var up = true
                while (x < right) {
                    x = minOf(x + step, right)
                    lineTo(x, if (up) y - amplitude else y + amplitude)
                    up = !up
                }
            }
            drawPath(path, color, style = stroke)
        }
    }
}
