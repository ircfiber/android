package com.kevinpostal.fiberirc.ui.chat.style

import com.kevinpostal.fiberirc.data.irc.ArtFontCatalog
import com.kevinpostal.fiberirc.data.irc.ArtFontKind
import com.kevinpostal.fiberirc.data.irc.CaseMode
import com.kevinpostal.fiberirc.data.irc.ColorMode
import com.kevinpostal.fiberirc.data.irc.ComposeStyle
import com.kevinpostal.fiberirc.data.irc.ComposeStyleRecent
import com.kevinpostal.fiberirc.data.irc.FontMode
import com.kevinpostal.fiberirc.data.irc.RainbowPalette
import com.kevinpostal.fiberirc.data.irc.UnicodeStyle
import com.kevinpostal.fiberirc.data.prefs.DeviceSettings
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** Ports `FiberIRCTests/ComposeStyleDraftTests.swift`. */
class ComposeStyleDraftTest {
    companion object {
        /** Gradle runs unit tests from the module directory, so the bundled assets are on disk here. */
        @JvmStatic
        @BeforeClass
        fun installAssets() {
            val root = File("src/main/assets")
            com.kevinpostal.fiberirc.data.irc.ArtFontAssets.install(
                object : com.kevinpostal.fiberirc.data.irc.ArtFontAssets.Source {
                    override fun list(dir: String) = File(root, dir).list()?.toList().orEmpty()
                    override fun open(path: String) = File(root, path).takeIf { it.isFile }?.readBytes()
                },
            )
        }
    }

    private fun hit(draft: ComposeStyleDraft, query: String, group: String, label: String): SearchTarget {
        draft.searchQuery = query
        return draft.searchHits.first { it.group == group && it.label == label }
    }

    @Test
    fun seedsFromTheActiveStyleElseTheLastOne() {
        val last = ComposeStyle(italic = true)
        assertEquals(last, ComposeStyleDraft.seedFor(DeviceSettings(composeStyleLast = last)))

        val active = ComposeStyle(bold = true)
        assertEquals(active, ComposeStyleDraft.seedFor(DeviceSettings(composeStyle = active, composeStyleLast = last)))
        val draft = ComposeStyleDraft("", ComposeStyleDraft.seedFor(DeviceSettings(composeStyle = active)))
        assertEquals(active, draft.style)
        assertEquals(active, draft.initial)
    }

    @Test
    fun editsStayInTheDraftUntilApply() {
        val before = DeviceSettings()
        val draft = ComposeStyleDraft("hi", before.composeStyle, before.composeStyleRecents)
        draft.toggle(StyleAttribute.BOLD)
        assertFalse(before.composeStyle.bold)
        val after = draft.computeApply(before)
        assertTrue(after.composeStyle.bold)
        assertEquals(listOf("Bold"), after.composeStyleRecents.map { it.label })
    }

    @Test
    fun cancelConfirmsOnlyWhenDirty() {
        val clean = ComposeStyleDraft("hi")
        var cleanFinished: Boolean? = null
        clean.onFinish = { cleanFinished = it }
        clean.requestCancel()
        assertEquals(false, cleanFinished)
        assertFalse(clean.confirmingDiscard)

        val dirty = ComposeStyleDraft("hi")
        var dirtyFinished = false
        dirty.onFinish = { dirtyFinished = true }
        dirty.toggle(StyleAttribute.ITALIC)
        dirty.requestCancel()
        assertTrue(dirty.confirmingDiscard)
        assertFalse(dirtyFinished)
    }

    @Test
    fun applyDedupesRecentsByLabelAndCapsAtEight() {
        val seeded = ArrayList<ComposeStyleRecent>()
        seeded += ComposeStyleRecent(ComposeStyle(bold = true), "Bold", Instant.now())
        for (z in 1..7) {
            seeded += ComposeStyleRecent(ComposeStyle(caseMode = CaseMode.UPPER, zalgo = z % 4), "Old $z", Instant.now())
        }
        val draft = ComposeStyleDraft("hi", recents = seeded)
        draft.toggle(StyleAttribute.ITALIC)
        var recents = draft.computeApply(DeviceSettings()).composeStyleRecents
        assertEquals(8, recents.size)
        assertEquals("Italic", recents.first().label)
        assertFalse(recents.map { it.label }.contains("Old 7"))

        val again = ComposeStyleDraft("hi", recents = recents)
        again.reset()
        again.toggle(StyleAttribute.BOLD)
        recents = again.computeApply(DeviceSettings()).composeStyleRecents
        assertEquals(8, recents.size)
        assertEquals("Bold", recents.first().label)
        assertEquals(1, recents.count { it.label == "Bold" })
    }

    @Test
    fun applyingAnInactiveStyleAddsNoRecent() {
        val draft = ComposeStyleDraft("hi")
        assertTrue(draft.computeApply(DeviceSettings()).composeStyleRecents.isEmpty())
    }

    @Test
    fun colourKindKeepsTheBackgroundAndResetsTheTarget() {
        val draft = ComposeStyleDraft("hi")
        draft.setColourKind(ColourKind.SOLID)
        draft.colourTarget = ColourTarget.BACKGROUND
        draft.pickSwatch(1)
        assertEquals(ColorMode.Solid(fg = 4, bg = 1), draft.style.color)
        draft.setColourKind(ColourKind.GRADIENT)
        assertEquals(ColorMode.Gradient(from = 52, to = 60, bg = 1), draft.style.color)
        assertEquals(ColourTarget.FROM, draft.colourTarget)
    }

    @Test
    fun wordCycleKeepsOneToEightColours() {
        val draft = ComposeStyleDraft("hi")
        draft.setColourKind(ColourKind.WORD_CYCLE)
        assertEquals(ColourTarget.WORDS, draft.colourTarget)
        draft.pickSwatch(4)
        draft.pickSwatch(12)
        assertEquals(listOf(12), draft.selectedCodes(ColourTarget.WORDS))
        for (code in 20..30) draft.pickSwatch(code)
        assertEquals(listOf(12, 20, 21, 22, 23, 24, 25, 26), draft.selectedCodes(ColourTarget.WORDS))
    }

    @Test
    fun solidTargetsEditForegroundAndBackground() {
        val draft = ComposeStyleDraft("hi")
        draft.setColourKind(ColourKind.SOLID)
        draft.colourTarget = ColourTarget.TEXT
        draft.pickSwatch(9)
        assertEquals(ColorMode.Solid(fg = 9, bg = null), draft.style.color)
        draft.colourTarget = ColourTarget.BACKGROUND
        draft.pickSwatch(2)
        assertEquals(listOf(2), draft.selectedCodes(ColourTarget.BACKGROUND))
        draft.pickSwatch(-1)
        assertEquals(ColorMode.Solid(fg = 9, bg = null), draft.style.color)
    }

    @Test
    fun searchPicksAFigletFont() {
        val draft = ComposeStyleDraft("hi")
        val standard = hit(draft, "FIGlet Standard", "FIGlet", "Standard")
        draft.pick(standard)
        assertEquals(FontMode.Figlet("Standard"), draft.style.font)
        assertEquals(StyleTab.FONT, draft.tab)
        assertEquals("", draft.searchQuery)
    }

    @Test
    fun lockedHitsChangeNothing() {
        val draft = ComposeStyleDraft("hi")
        val tdf = ArtFontCatalog.list(ArtFontKind.TDF).first()
        draft.pickFont(tdf)
        val rainbow = hit(draft, "rainbow", "Colour", "Rainbow")
        assertTrue(draft.isLocked(rainbow))
        val before = draft.style
        draft.pick(rainbow)
        assertEquals(before, draft.style)

        draft.setFontFamily(ArtFamily.FIGLET)
        val zalgo = hit(draft, "Zalgo 1", "Zalgo", "1")
        assertTrue(draft.isLocked(zalgo))
        draft.pick(zalgo)
        assertEquals(0, draft.style.zalgo)
    }

    @Test
    fun loadRecentFillsTheDraftOnly() {
        val underline = ComposeStyle(underline = true)
        val draft = ComposeStyleDraft("hi")
        draft.loadRecent(ComposeStyleRecent(underline, "Underline", Instant.now()))
        assertEquals(underline, draft.style)
        assertTrue(draft.isDirty)
    }

    @Test
    fun fontFamilyDefaults() {
        val draft = ComposeStyleDraft("hi")
        draft.galleryKind = ArtFontKind.TDF
        draft.setFontFamily(ArtFamily.FIGLET)
        val figlets = ArtFontCatalog.list(ArtFontKind.FIGLET)
        val expected = if (figlets.any { it.name == "ANSI Regular" }) "ANSI Regular" else figlets.first().name
        assertEquals(expected, draft.style.font.fontName)
        assertEquals(ArtFontKind.FIGLET, draft.galleryKind)

        draft.setUnicode(UnicodeStyle.CIRCLED)
        draft.setFontFamily(ArtFamily.UNICODE)
        assertEquals(FontMode.Unicode(UnicodeStyle.CIRCLED), draft.style.font)
    }

    @Test
    fun previewMeasuresWireLines() {
        val preview = previewFor(ComposeStyle(bold = true), "hi")
        assertEquals(1, preview.lines.size)
        assertTrue(preview.longest > 0)
        assertEquals(0, preview.over)
        assertNotNull(previewFor(ComposeStyle(), ""))
    }

    @Test
    fun paletteRainbowsListSevenAndTwelve() {
        assertEquals(7, com.kevinpostal.fiberirc.data.irc.RAINBOW_CLASSIC.size)
        assertEquals(12, com.kevinpostal.fiberirc.data.irc.RAINBOW_SMOOTH.size)
        val classic = ComposeStyleDraft("hi").let {
            it.setColourKind(ColourKind.RAINBOW)
            it.style.color
        }
        assertEquals(ColorMode.Rainbow(RainbowPalette.CLASSIC), classic)
    }
}
