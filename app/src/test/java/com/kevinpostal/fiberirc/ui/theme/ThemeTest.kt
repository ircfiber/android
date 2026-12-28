package com.kevinpostal.fiberirc.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.kevinpostal.fiberirc.data.prefs.DisplaySettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private val themes = Appearance.entries.filter { it != Appearance.SYSTEM }

    private fun colorsOf(appearance: Appearance): FiberIrcColors = fiberIrcColors(appearance, systemDark = false)

    /** Every non-SYSTEM appearance resolves, and SYSTEM follows the OS flag. */
    @Test
    fun allSixAppearancesResolve() {
        val byAppearance = themes.associateWith(::colorsOf)
        byAppearance.forEach { (id, colors) -> assertEquals(id, colors.theme) }
        assertEquals(6, byAppearance.size)
        assertEquals(6, byAppearance.values.map { it.accent }.toSet().size)
        assertEquals(FiberIrcDarkColors, fiberIrcColors(Appearance.SYSTEM, systemDark = true))
        assertEquals(FiberIrcLightColors, fiberIrcColors(Appearance.SYSTEM, systemDark = false))
        assertEquals(FiberIrcDarkColors, colorsOf(Appearance.DARK))
        assertEquals(FiberIrcLightColors, colorsOf(Appearance.LIGHT))
        assertEquals(FiberIrcGruvboxColors, colorsOf(Appearance.GRUVBOX))
        assertEquals(FiberIrcMonokaiColors, colorsOf(Appearance.MONOKAI))
        assertEquals(FiberIrcDraculaColors, colorsOf(Appearance.DRACULA))
        assertEquals(FiberIrcMircColors, colorsOf(Appearance.MIRC))
    }

    /** Scheme flags match the web `color-scheme` per theme (gruvbox/monokai/dracula are dark). */
    @Test
    fun darkFlagsMatchWebColorScheme() {
        assertTrue(FiberIrcGruvboxColors.dark)
        assertTrue(FiberIrcMonokaiColors.dark)
        assertTrue(FiberIrcDraculaColors.dark)
        assertTrue(FiberIrcDarkColors.dark)
        assertFalse(FiberIrcLightColors.dark)
        assertFalse(FiberIrcMircColors.dark)
    }

    @Test
    fun offlineRingsKeepTheirStatusColorIndependentOfCounts() {
        val offline = mapOf(
            Appearance.DARK to 0xf85149, Appearance.LIGHT to 0xb91c1e,
            Appearance.GRUVBOX to 0xff8a75, Appearance.MONOKAI to 0xff80ab,
            Appearance.DRACULA to 0xff8080, Appearance.MIRC to 0xa00000,
        )
        for (theme in themes) {
            val c = colorsOf(theme)
            assertEquals("$theme offline", Color(0xff000000.toInt() or offline.getValue(theme)), c.offline)
            assertEquals("$theme error", c.offline, c.error)
            assertTrue("$theme badge", isReddish(c.badge))
            assertTrue("$theme offline ring", c.badge != c.offline)
        }
    }

    @Test
    fun readableDrawerChatAndHubStates() {
        assertEquals(Color.Black, FiberIrcDarkColors.background)
        for (theme in themes) {
            val c = colorsOf(theme)
            fun readable(label: String, ink: Color, fill: Color, minimum: Double = 4.5) {
                val ratio = contrastRatio(ink, fill)
                assertTrue("$theme $label: $ratio", ratio >= minimum)
            }
            assertEquals("$theme art", Color.Black, c.artBackground)
            readable("chat", c.chatText, c.background)
            readable("timestamp", c.textTertiary, c.background)
            readable("link", c.link, c.background)
            readable("new messages", c.seenDividerText, c.background)
            readable("mention body", c.chatText, c.rowHighlight)
            readable("mention time", c.textTertiary, c.rowHighlight)
            readable("mention link", c.link, c.rowHighlight)
            readable("own name", c.mentionMark, c.rowHighlight)
            readable("idle", c.bufferText, c.drawerBackground)
            readable("unread", c.bufferUnreadText, c.drawerBackground)
            readable("offline", c.bufferInactiveText, c.networkRow)
            readable("hover", c.textPrimary, c.hover)
            readable("selected", c.onSelected, c.selected)
            if (c.selectedEdge != Color.Transparent) readable("edge", c.selectedEdge, c.selected, 3.0)
            readable("header", c.textSecondary, c.navBar)
            readable("badge", c.badgeText, c.badge)
            readable("unread bar", c.unreadBarText, c.unreadBar)
            readable("tile and send", c.onAccent, c.accent)
            readable("focus", c.focus, c.inputPill, 3.0)
            readable("placeholder", c.textTertiary, c.inputPill)
            // The two extremes behind the tinted glass bound every blurred chat backdrop.
            for (backdrop in listOf(Color.Black, Color.White)) {
                val pill = c.inputPill.copy(alpha = 0.9f).compositeOver(backdrop)
                readable("glass draft", c.heading, pill)
                readable("glass placeholder", c.textTertiary, pill)
                readable("glass focus", c.focus, pill, 3.0)
            }
        }
    }

    /** Web `TEXT_SIZE_PRESET_RATIO`: exact s|m|l|xl|xxl ratios, decoded case-insensitively. */
    @Test
    fun textSizePresetRatios() {
        assertEquals(0.875f, TextSizePreset.S.ratio)
        assertEquals(1f, TextSizePreset.M.ratio)
        assertEquals(1.125f, TextSizePreset.L.ratio)
        assertEquals(1.25f, TextSizePreset.XL.ratio)
        assertEquals(1.5f, TextSizePreset.XXL.ratio)
        assertEquals(TextSizePreset.XL, TextSizePreset.decode("xl"))
        assertEquals(TextSizePreset.M, TextSizePreset.decode("nope"))
        assertEquals(TextSizePreset.M, TextSizePreset.decode(null))
        // The log size is the preset times the chat-scale multiplier.
        assertEquals(15f * 1.125f * 1.1f, chatTextSp(15f, TextSizePreset.L, 110), 0.001f)
    }

    /** Web `isChatScalePct`: integers 80–140 in steps of 5. */
    @Test
    fun chatScalePctRange() {
        assertTrue(isChatScalePct(80))
        assertTrue(isChatScalePct(100))
        assertTrue(isChatScalePct(85))
        assertTrue(isChatScalePct(140))
        assertFalse(isChatScalePct(79))
        assertFalse(isChatScalePct(141))
        assertFalse(isChatScalePct(82))
    }

    /** Stored appearance values round-trip; the enum names lowercase to the web theme IDs. */
    @Test
    fun appearancePersistedPerDevice() {
        for (appearance in Appearance.entries) {
            assertEquals(appearance, DisplaySettingsStore.decode(appearance.name.lowercase()))
        }
        assertEquals(Appearance.SYSTEM, DisplaySettingsStore.decode("hcDark"))
        assertEquals(Appearance.SYSTEM, DisplaySettingsStore.decode(null))
        assertEquals(
            listOf("system", "light", "dark", "gruvbox", "monokai", "dracula", "mirc"),
            Appearance.entries.map { it.name.lowercase() },
        )
    }
    /** Reddish: within ~22° of pure red, clearly saturated and not near-black. */
    private fun isReddish(c: Color): Boolean {
        val hsb = rgbToHsb(c.red.toDouble(), c.green.toDouble(), c.blue.toDouble())
        val hueDist = minOf(hsb[0], 1 - hsb[0])
        return hueDist < 0.06 && hsb[1] > 0.4 && hsb[2] > 0.25
    }
}
