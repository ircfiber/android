package com.kevinpostal.fiberirc.ui.chat

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerSpellingTest {
    private fun flag(text: String, word: String, at: Int = text.indexOf(word)) = Misspelling(at, at + word.length, emptyList())

    @Test fun chatTokensAreNeverMisspelled() {
        val text = "/msg #chan @bob teh http://exampel.com :smiel: abc123 foo_bar x recieve"
        val words = listOf("msg", "chan", "bob", "teh", "exampel", "smiel", "abc123", "foo_bar", "recieve")
        val flagged = words.map { flag(text, it) } + flag(text, "x", text.indexOf(" x ") + 1) +
            // A checker that splits words at digits or underscores still flags part of one.
            flag(text, "abc") + flag(text, "foo")
        assertEquals(listOf(flag(text, "teh"), flag(text, "recieve")), ComposerSpelling.misspellings(text, flagged))
    }

    @Test fun doubleSlashIsTextAndRangesPastTheEndAreDropped() {
        val text = "//literal teh"
        val flagged = listOf(Misspelling(2, 9, emptyList()), Misspelling(10, 13, emptyList()), Misspelling(5, 99, emptyList()))
        assertEquals(flagged.take(2), ComposerSpelling.misspellings(text, flagged))
    }

    @Test fun theWordBeingTypedOrComposedIsNotUnderlined() {
        val teh = Misspelling(0, 3, listOf("the"))
        val typing = TextFieldValue("teh", TextRange(3))
        assertEquals(emptyList<Misspelling>(), ComposerSpelling.visible(listOf(teh), typing, focused = true))
        assertEquals(listOf(teh), ComposerSpelling.visible(listOf(teh), typing, focused = false))
        val composingIt = TextFieldValue("teh cat", TextRange(7), composition = TextRange(0, 3))
        assertEquals(emptyList<Misspelling>(), ComposerSpelling.visible(listOf(teh), composingIt, focused = true))
        val composingLater = TextFieldValue("teh cat", TextRange(7), composition = TextRange(4, 7))
        assertEquals(listOf(teh), ComposerSpelling.visible(listOf(teh), composingLater, focused = true))
    }

    @Test fun misspellingsLastUntilTheTextChangesBeforeThem() {
        val teh = Misspelling(0, 3, listOf("the"))
        assertEquals(listOf(teh), ComposerSpelling.current("teh cat", "teh cat and", listOf(teh)))
        assertEquals(emptyList<Misspelling>(), ComposerSpelling.current("teh cat", "te cat", listOf(teh)))
    }

    @Test fun aSuggestionReplacesTheWordAndPutsTheCaretAfterIt() {
        val replaced = ComposerSpelling.replace(TextFieldValue("teh cat"), Misspelling(0, 3, listOf("the")), "the")
        assertEquals("the cat", replaced.text)
        assertEquals(TextRange(3), replaced.selection)
    }
}
