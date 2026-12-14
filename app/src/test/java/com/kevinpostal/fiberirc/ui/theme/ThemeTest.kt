package com.kevinpostal.fiberirc.ui.theme

import androidx.compose.ui.graphics.Color
import com.kevinpostal.fiberirc.data.prefs.DisplaySettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private data class Palette(val accent: Int, val onAccent: Int, val danger: Int)

    private val palettes: Map<Appearance, Palette> = mapOf(
        Appearance.DARK to Palette(accent = 0x1e72ff, onAccent = 0xffffff, danger = 0xf85149),
        Appearance.LIGHT to Palette(accent = 0x1e5fd1, onAccent = 0xffffff, danger = 0xb91c1c),
        Appearance.GRUVBOX to Palette(accent = 0xfabd2f, onAccent = 0x282828, danger = 0xff8a75),
        Appearance.MONOKAI to Palette(accent = 0xa6e22e, onAccent = 0x272822, danger = 0xff80ab),
        Appearance.DRACULA to Palette(accent = 0xbd93f9, onAccent = 0x282a36, danger = 0xff8080),
        Appearance.MIRC to Palette(accent = 0x000080, onAccent = 0xffffff, danger = 0xa00000),
    )

    private fun opaque(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

    private fun colorsOf(appearance: Appearance): FiberIrcColors = fiberIrcColors(appearance, systemDark = false)

    /** Every non-SYSTEM appearance resolves, and SYSTEM follows the OS flag. */
    @Test
    fun allSixAppearancesResolve() {
        val byAppearance = Appearance.entries.filter { it != Appearance.SYSTEM }.associateWith(::colorsOf)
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

    /** Accent/danger tokens are the exact web palette values (the hub strip fills/ring read these). */
    @Test
    fun accentAndDangerAreExactWebValues() {
        for ((appearance, p) in palettes) {
            val c = colorsOf(appearance)
            assertEquals("$appearance accent", opaque(p.accent), c.accent)
            assertEquals("$appearance danger", opaque(p.danger), c.offlineError)
            assertEquals("$appearance offline alias", c.offlineError, c.offline)
            assertEquals("$appearance error alias", c.offlineError, c.error)
        }
    }

    /**
     * Hub-strip rules: the active tile fills with the theme accent, the offline ring uses the theme
     * danger, the count badge paints `on-accent` on `danger` (web parity) — and no other token is red.
     */
    @Test
    fun hubTileRulesAndNothingElseRed() {
        for ((appearance, p) in palettes) {
            val c = colorsOf(appearance)
            val tokens = listOf(
                "background" to c.background, "panel" to c.panel, "panelAlt" to c.panelAlt,
                "inputArea" to c.inputArea, "inputPill" to c.inputPill,
                "inputPillBorder" to c.inputPillBorder, "field" to c.field, "hover" to c.hover,
                "border" to c.border, "borderDark" to c.borderDark,
                "groupedBackground" to c.groupedBackground, "groupedCell" to c.groupedCell,
                "rowHighlight" to c.rowHighlight, "selfRow" to c.selfRow, "noticeRow" to c.noticeRow,
                "unreadBar" to c.unreadBar, "unreadBarText" to c.unreadBarText,
                "seenDividerLine" to c.seenDividerLine, "seenDividerText" to c.seenDividerText,
                "drawerBackground" to c.drawerBackground, "networkRow" to c.networkRow,
                "textPrimary" to c.textPrimary, "textSecondary" to c.textSecondary,
                "textTertiary" to c.textTertiary, "heading" to c.heading, "chatText" to c.chatText,
                "logText" to c.logText, "logArrow" to c.logArrow, "noticeText" to c.noticeText,
                "bufferText" to c.bufferText, "bufferUnreadText" to c.bufferUnreadText,
                "bufferInactiveText" to c.bufferInactiveText, "link" to c.link, "fiber" to c.fiber,
                "submitGreen" to c.submitGreen, "online" to c.online, "offlineError" to c.offlineError,
                "eventNick" to c.eventNick, "eventTopic" to c.eventTopic,
                "artBackground" to c.artBackground, "badge" to c.badge, "badgeText" to c.badgeText,
                "accent" to c.accent, "accentActive" to c.accentActive, "avatarText" to c.avatarText,
            )
            // Badge and the offline ring (plus its aliases): the only red on screen.
            assertEquals("$appearance red tokens", setOf("offlineError", "badge"),
                tokens.filter { (_, color) -> isReddish(color) }.map { it.first }.toSet())
        }
    }

    /** Primary text on the chat surface reaches 4.5:1 in every variant. */
    @Test
    fun primaryTextContrastEverywhere() {
        for (appearance in palettes.keys) {
            val c = colorsOf(appearance)
            assertTrue("$appearance chatText", contrastRatio(c.chatText, c.background) >= 4.5)
            assertTrue("$appearance textPrimary", contrastRatio(c.textPrimary, c.background) >= 4.5)
            assertTrue("$appearance bufferText", contrastRatio(c.bufferText, c.background) >= 4.5)
        }
        assertTrue(contrastRatio(FiberIrcDarkColors.chatText, FiberIrcDarkColors.background) >= 4.5)
    }

    /** Secondary text, links, badge text and the unread bar reach 4.5:1 (palette themes). */
    @Test
    fun secondaryAndBadgeContrast() {
        for (appearance in palettes.keys.filter { it != Appearance.DARK }) {
            val c = colorsOf(appearance)
            assertTrue("$appearance muted", contrastRatio(c.textSecondary, c.background) >= 4.5)
            assertTrue("$appearance inactive", contrastRatio(c.bufferInactiveText, c.background) >= 4.5)
            assertTrue("$appearance link", contrastRatio(c.link, c.background) >= 4.5)
            assertTrue("$appearance badgeText", contrastRatio(c.badgeText, c.badge) >= 4.5)
            assertTrue("$appearance unreadBarText", contrastRatio(c.unreadBarText, c.unreadBar) >= 4.5)
            assertTrue("$appearance seenDividerText", contrastRatio(c.seenDividerText, c.background) >= 4.5)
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
