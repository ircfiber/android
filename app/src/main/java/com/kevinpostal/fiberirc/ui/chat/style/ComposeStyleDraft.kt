package com.kevinpostal.fiberirc.ui.chat.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kevinpostal.fiberirc.data.irc.ArtFontCatalog
import com.kevinpostal.fiberirc.data.irc.ArtFontEntry
import com.kevinpostal.fiberirc.data.irc.ArtFontKind
import com.kevinpostal.fiberirc.data.irc.ArtWrapMode
import com.kevinpostal.fiberirc.data.irc.CaseMode
import com.kevinpostal.fiberirc.data.irc.ColorMode
import com.kevinpostal.fiberirc.data.irc.ComposeStyle
import com.kevinpostal.fiberirc.data.irc.ComposeStylePipeline
import com.kevinpostal.fiberirc.data.irc.ComposeStyleRecent
import com.kevinpostal.fiberirc.data.irc.FontMode
import com.kevinpostal.fiberirc.data.irc.FontSortOrder
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.RainbowPalette
import com.kevinpostal.fiberirc.data.irc.UnicodeStyle
import com.kevinpostal.fiberirc.data.irc.clampArtWrapWidth
import com.kevinpostal.fiberirc.data.irc.composeStyleSummary
import com.kevinpostal.fiberirc.data.prefs.DeviceSettings
import java.time.Instant

/** The Style Studio's sections (bottom tab bar). */
enum class StyleTab(val title: String) {
    TEXT("Text"),
    COLOUR("Colour"),
    FONT("Font"),
    GALLERY("Gallery"),
}

/** `ColorMode`'s case without its payload: the Colour section's mode picker. */
enum class ColourKind(val label: String) {
    NONE("Off"),
    SOLID("Solid"),
    RAINBOW("Rainbow"),
    GRADIENT("Gradient"),
    WORD_CYCLE("Words"),
}

/** `FontMode`'s case without its payload: the Font section's family picker. */
enum class ArtFamily(val label: String) {
    NONE("None"),
    FIGLET("FIGlet"),
    TDF("TheDraw"),
    UNICODE("Unicode"),
}

/** Which colour of the current `ColorMode` the Colour section's one swatch grid edits. */
enum class ColourTarget(val label: String) {
    TEXT("Text"),
    BACKGROUND("Background"),
    FROM("From"),
    TO("To"),
    WORDS("Words"),
}

/** One settable text attribute (a row of the Text section's tile grid). */
enum class StyleAttribute(val label: String) {
    BOLD("Bold"),
    ITALIC("Italic"),
    UNDERLINE("Underline"),
    STRIKETHROUGH("Strikethrough"),
    MONOSPACE("Monospace"),
    REVERSE("Reverse"),
}

private fun ComposeStyle.withAttr(attr: StyleAttribute, on: Boolean): ComposeStyle = when (attr) {
    StyleAttribute.BOLD -> copy(bold = on)
    StyleAttribute.ITALIC -> copy(italic = on)
    StyleAttribute.UNDERLINE -> copy(underline = on)
    StyleAttribute.STRIKETHROUGH -> copy(strikethrough = on)
    StyleAttribute.MONOSPACE -> copy(monospace = on)
    StyleAttribute.REVERSE -> copy(reverse = on)
}

private fun ComposeStyle.attr(attr: StyleAttribute): Boolean = when (attr) {
    StyleAttribute.BOLD -> bold
    StyleAttribute.ITALIC -> italic
    StyleAttribute.UNDERLINE -> underline
    StyleAttribute.STRIKETHROUGH -> strikethrough
    StyleAttribute.MONOSPACE -> monospace
    StyleAttribute.REVERSE -> reverse
}

/** Display label of a Unicode pseudo-font (the web's `UNICODE_LABEL`). */
val UnicodeStyle.label: String
    get() = when (this) {
        UnicodeStyle.FULLWIDTH -> "Fullwidth"
        UnicodeStyle.BOLD -> "Bold"
        UnicodeStyle.ITALIC -> "Italic"
        UnicodeStyle.BOLD_ITALIC -> "Bold italic"
        UnicodeStyle.SCRIPT -> "Script"
        UnicodeStyle.FRAKTUR -> "Fraktur"
        UnicodeStyle.DOUBLE_STRUCK -> "Double-struck"
        UnicodeStyle.MONOSPACE -> "Monospace"
        UnicodeStyle.CIRCLED -> "Circled"
        UnicodeStyle.SMALL_CAPS -> "Small caps"
        UnicodeStyle.UPSIDE_DOWN -> "Upside down"
    }

/** The hero preview: pipeline output split into wire lines, with byte stats. */
data class StylePreview(
    val lines: List<String>,
    /** Longest line in UTF-8 bytes. */
    val longest: Int,
    /** Lines over the active target's payload budget. */
    val over: Int,
)

/**
 * Renders [raw] (or the sample text when it is blank) through the real pipeline and measures the
 * wire lines. Pure: the sheet runs it off the main thread, tests call it directly.
 */
fun previewFor(style: ComposeStyle, raw: String, budget: Int = ComposeStylePipeline.BUDGET_BYTES): StylePreview {
    val text = raw.trim { it.isWhitespace() }.ifEmpty { ComposeStyleDraft.SAMPLE }
    val lines = ComposeStylePipeline.render(text, style, wrapLongLines = false).split('\n')
        .filter { IrcFormatting.strip(it).trim { ch -> ch.isWhitespace() }.isNotEmpty() }
    val bytes = lines.map { it.toByteArray(Charsets.UTF_8).size }
    return StylePreview(lines, bytes.maxOrNull() ?: 0, bytes.count { it > budget })
}

sealed interface SearchAction {
    data class Attribute(val attr: StyleAttribute) : SearchAction
    data class Case(val mode: CaseMode) : SearchAction
    data class Zalgo(val level: Int) : SearchAction
    data class Colour(val kind: ColourKind) : SearchAction
    data class Unicode(val style: UnicodeStyle) : SearchAction
    data class Font(val entry: ArtFontEntry) : SearchAction
}

/** One searchable control. [hay] is the lowercased text the query matches against. */
data class SearchTarget(
    val id: String,
    val group: String,
    val label: String,
    val tab: StyleTab,
    val hay: String,
    val lock: SearchLock?,
    val action: SearchAction,
)

enum class SearchLock { ZALGO, COLOUR }

/**
 * Draft state behind the composer's "Aa" sheet (ports iOS `ComposeStyleDraft`, itself the web
 * client's Style Studio script): every control edits [style] only; the sheet commits it to
 * `DeviceSettingsStore` on Apply (and the Recent row), Cancel discards it. Plain Kotlin holding
 * Compose snapshot state (no Android UI types), so unit tests drive it on the JVM.
 */
class ComposeStyleDraft(sampleText: String, seed: ComposeStyle = ComposeStyle.Default, recents: List<ComposeStyleRecent> = emptyList()) {
    var style by mutableStateOf(seed)
    var tab by mutableStateOf(StyleTab.TEXT)
    var previewText by mutableStateOf(sampleText.trim { it.isWhitespace() }.ifEmpty { SAMPLE })
    var searchQuery by mutableStateOf("")
    var fontFilter by mutableStateOf("")
    var fontSort by mutableStateOf(FontSortOrder.ROWS)
    var galleryKind by mutableStateOf(if (seed.font.kind == "tdf") ArtFontKind.TDF else ArtFontKind.FIGLET)
    var gallerySample by mutableStateOf(sampleText.splitToSequence(WHITESPACE).firstOrNull { it.isNotEmpty() }?.take(14) ?: "Fiber")
    var galleryFilter by mutableStateOf("")
    var gallerySort by mutableStateOf(FontSortOrder.ROWS)
    var colourTarget by mutableStateOf(defaultTarget(seed.color))
    var confirmingDiscard by mutableStateOf(false)

    val initial: ComposeStyle = seed

    /** Read once: recents only change on Apply, which closes the sheet. */
    val recents: List<ComposeStyleRecent> = recents

    var onFinish: ((applied: Boolean) -> Unit)? = null

    private val galleryCache = LinkedHashMap<String, List<String>>()

    // region Derived

    val isActive: Boolean get() = style.isActive()
    val isDirty: Boolean get() = style != initial
    val summary: String get() = composeStyleSummary(style)
    val fontIsArt: Boolean get() = style.font.kind == "figlet" || style.font.kind == "tdf"

    /** TheDraw fonts carry their own colours. */
    val colorLocked: Boolean get() = style.font.kind == "tdf"
    val colourKind: ColourKind get() = colourKindOf(style.color.kind)
    val fontFamily: ArtFamily
        get() = when (style.font) {
            FontMode.None -> ArtFamily.NONE
            is FontMode.Figlet -> ArtFamily.FIGLET
            is FontMode.Tdf -> ArtFamily.TDF
            is FontMode.Unicode -> ArtFamily.UNICODE
        }

    // endregion

    // region Text

    fun toggle(attr: StyleAttribute) {
        style = style.withAttr(attr, !style.attr(attr))
    }

    fun setCase(mode: CaseMode) {
        style = style.copy(caseMode = mode)
    }

    fun setZalgo(level: Int) {
        style = style.copy(zalgo = level)
    }

    // endregion

    // region Colour

    private fun setColour(color: ColorMode) {
        style = style.copy(color = color)
    }

    /** The web's `setColorKind`: keeps the background across kinds, seeds each kind's defaults. */
    fun setColourKind(kind: ColourKind) {
        val bg = style.color.bg
        setColour(
            when (kind) {
                ColourKind.NONE -> ColorMode.None
                ColourKind.SOLID -> ColorMode.Solid(fg = 4, bg = bg)
                ColourKind.RAINBOW -> ColorMode.Rainbow(palette = RainbowPalette.CLASSIC, bg = bg)
                ColourKind.GRADIENT -> ColorMode.Gradient(from = 52, to = 60, bg = bg)
                ColourKind.WORD_CYCLE -> ColorMode.WordCycle(colors = listOf(4, 12), bg = bg)
            },
        )
        colourTarget = defaultTarget(style.color)
    }

    val colourTargets: List<ColourTarget>
        get() = when (colourKind) {
            ColourKind.NONE -> emptyList()
            ColourKind.SOLID -> listOf(ColourTarget.TEXT, ColourTarget.BACKGROUND)
            ColourKind.RAINBOW -> listOf(ColourTarget.BACKGROUND)
            ColourKind.GRADIENT -> listOf(ColourTarget.FROM, ColourTarget.TO, ColourTarget.BACKGROUND)
            ColourKind.WORD_CYCLE -> listOf(ColourTarget.WORDS, ColourTarget.BACKGROUND)
        }

    /** Codes currently set for [target]; `[-1]` = no background. */
    fun selectedCodes(target: ColourTarget): List<Int> = when (target) {
        ColourTarget.BACKGROUND -> listOf(style.color.bg ?: -1)
        ColourTarget.TEXT -> (style.color as? ColorMode.Solid)?.let { listOf(it.fg) } ?: emptyList()
        ColourTarget.FROM -> (style.color as? ColorMode.Gradient)?.let { listOf(it.from) } ?: emptyList()
        ColourTarget.TO -> (style.color as? ColorMode.Gradient)?.let { listOf(it.to) } ?: emptyList()
        ColourTarget.WORDS -> (style.color as? ColorMode.WordCycle)?.colors ?: emptyList()
    }

    /**
     * Sets the selected [colourTarget] to [code] (-1 = no background); words toggle like the web's
     * `toggleWordColor` (never below 1, never above 8).
     */
    fun pickSwatch(code: Int) {
        when (colourTarget) {
            ColourTarget.BACKGROUND -> setColour(style.color.withBg(if (code < 0) null else code))
            ColourTarget.TEXT -> (style.color as? ColorMode.Solid)?.let { setColour(it.copy(fg = code)) }
            ColourTarget.FROM -> (style.color as? ColorMode.Gradient)?.let { setColour(it.copy(from = code)) }
            ColourTarget.TO -> (style.color as? ColorMode.Gradient)?.let { setColour(it.copy(to = code)) }
            ColourTarget.WORDS -> (style.color as? ColorMode.WordCycle)?.let {
                val colors = it.colors.toMutableList()
                val i = colors.indexOf(code)
                if (i >= 0) {
                    if (colors.size <= 1) return
                    colors.removeAt(i)
                } else {
                    if (colors.size >= 8) return
                    colors += code
                }
                setColour(it.copy(colors = colors))
            }
        }
    }

    fun setPalette(palette: RainbowPalette) {
        (style.color as? ColorMode.Rainbow)?.let { setColour(it.copy(palette = palette)) }
    }

    // endregion

    // region Font

    /** The web's `setFontKind`. */
    fun setFontFamily(family: ArtFamily) {
        fontFilter = ""
        when (family) {
            ArtFamily.NONE -> style = style.copy(font = FontMode.None)
            ArtFamily.FIGLET, ArtFamily.TDF -> {
                val kind = if (family == ArtFamily.FIGLET) ArtFontKind.FIGLET else ArtFontKind.TDF
                galleryKind = kind
                if (style.font.kind != kind.name.lowercase()) {
                    val list = ArtFontCatalog.list(kind)
                    val preferred = if (kind == ArtFontKind.FIGLET) list.firstOrNull { it.name == "ANSI Regular" } else null
                    (preferred ?: list.firstOrNull())?.let { style = style.copy(font = ArtFontCatalog.fontMode(it)) }
                }
            }
            ArtFamily.UNICODE -> if (style.font !is FontMode.Unicode) style = style.copy(font = FontMode.Unicode(UnicodeStyle.BOLD))
        }
    }

    fun pickFont(entry: ArtFontEntry) {
        galleryKind = entry.kind
        style = style.copy(font = ArtFontCatalog.fontMode(entry))
    }

    fun setUnicode(unicode: UnicodeStyle) {
        style = style.copy(font = FontMode.Unicode(unicode))
    }

    fun setWrapMode(mode: ArtWrapMode) {
        style = style.copy(artWrap = style.artWrap.copy(mode = mode))
    }

    fun setWrapWidth(width: Int) {
        style = style.copy(artWrap = style.artWrap.copy(width = clampArtWrapWidth(width)))
    }

    // endregion

    // region Recents / reset

    /** Loads a Recent pill into the draft only; Apply still commits it. */
    fun loadRecent(recent: ComposeStyleRecent) {
        style = recent.style
        if (recent.style.font is FontMode.Tdf) galleryKind = ArtFontKind.TDF
        if (recent.style.font is FontMode.Figlet) galleryKind = ArtFontKind.FIGLET
        colourTarget = defaultTarget(style.color)
    }

    fun reset() {
        style = ComposeStyle.Default
        colourTarget = defaultTarget(style.color)
    }

    // endregion

    // region Font lists

    /** The current art family's catalogue, filtered by [fontFilter] and sorted by [fontSort]. */
    val fontEntries: List<ArtFontEntry>
        get() {
            val kind = artKindOf(style.font.kind) ?: return emptyList()
            return ArtFontCatalog.sort(ArtFontCatalog.filter(ArtFontCatalog.list(kind), fontFilter), fontSort)
        }

    val fontTotal: Int
        get() = artKindOf(style.font.kind)?.let { ArtFontCatalog.list(it).size } ?: 0

    val galleryEntries: List<ArtFontEntry>
        get() = ArtFontCatalog.sort(ArtFontCatalog.filter(ArtFontCatalog.list(galleryKind), galleryFilter), gallerySort)

    val galleryTotal: Int get() = ArtFontCatalog.list(galleryKind).size

    /** [gallerySample] (or "Fiber" while it's blank) rendered in [entry]; cached per font + sample. */
    fun galleryLines(entry: ArtFontEntry): List<String> {
        val sample = gallerySample.trim { it.isWhitespace() }.ifEmpty { "Fiber" }
        val key = "${entry.kind}:${entry.name}:$sample"
        galleryCache[key]?.let { return it }
        if (galleryCache.size > 200) galleryCache.clear()
        return ArtFontCatalog.renderSample(entry, sample).also { galleryCache[key] = it }
    }

    fun isSelected(entry: ArtFontEntry): Boolean =
        style.font.kind == entry.kind.name.lowercase() && style.font.fontName == entry.name

    // endregion

    // region Search

    private val index: List<SearchTarget> by lazy { buildIndex() }

    val searchHits: List<SearchTarget>
        get() {
            val q = searchQuery.trim { it.isWhitespace() }.lowercase()
            if (q.isEmpty()) return emptyList()
            return index.filter { it.hay.contains(q) }
        }

    fun isLocked(target: SearchTarget): Boolean = when (target.lock) {
        SearchLock.ZALGO -> fontIsArt
        SearchLock.COLOUR -> colorLocked
        null -> false
    }

    fun lockReason(target: SearchTarget): String? {
        if (!isLocked(target)) return null
        return when (target.lock) {
            SearchLock.ZALGO -> "Not with FIGlet or TheDraw fonts"
            SearchLock.COLOUR -> "TheDraw fonts carry their own colours"
            null -> null
        }
    }

    /** Runs a search hit: jumps to its section, applies it, clears the query. */
    fun pick(target: SearchTarget) {
        if (isLocked(target)) return
        tab = target.tab
        when (val a = target.action) {
            is SearchAction.Attribute -> style = style.withAttr(a.attr, true)
            is SearchAction.Case -> style = style.copy(caseMode = a.mode)
            is SearchAction.Zalgo -> style = style.copy(zalgo = a.level)
            is SearchAction.Colour -> setColourKind(a.kind)
            is SearchAction.Unicode -> style = style.copy(font = FontMode.Unicode(a.style))
            is SearchAction.Font -> {
                galleryKind = a.entry.kind
                style = style.copy(font = ArtFontCatalog.fontMode(a.entry))
            }
        }
        searchQuery = ""
    }

    // endregion

    // region Commit

    /**
     * The `DeviceSettings` Apply writes (iOS `ComposeStyleDraft.apply`): `composeStyle` always,
     * recents only when the style is active.
     */
    fun computeApply(current: DeviceSettings): DeviceSettings {
        val label = summary
        val withRecent = if (isActive) {
            (listOf(ComposeStyleRecent(style, label, Instant.now())) + recents.filterNot { it.label == label })
                .take(DeviceSettings.MAX_RECENTS)
        } else {
            recents
        }
        return current.copy(composeStyle = style, composeStyleRecents = withRecent)
    }

    fun finish(applied: Boolean) {
        onFinish?.invoke(applied)
    }

    fun requestCancel() {
        if (isDirty) {
            confirmingDiscard = true
        } else {
            finish(false)
        }
    }

    // endregion

    companion object {
        const val SAMPLE = "The quick brown fox jumps over the lazy dog"

        private val WHITESPACE = Regex("\\s+")

        /** The draft's seed (ports the `init` read): the active style, else the last switched-off one. */
        fun seedFor(current: DeviceSettings): ComposeStyle =
            if (current.composeStyle.isActive()) current.composeStyle else current.composeStyleLast

        /** Search hits listed before "+N more". */
        const val SEARCH_SHOWN = 12

        private fun defaultTarget(color: ColorMode): ColourTarget = when (color) {
            ColorMode.None, is ColorMode.Solid -> ColourTarget.TEXT
            is ColorMode.Rainbow -> ColourTarget.BACKGROUND
            is ColorMode.Gradient -> ColourTarget.FROM
            is ColorMode.WordCycle -> ColourTarget.WORDS
        }

        private fun buildIndex(): List<SearchTarget> {
            val out = ArrayList<SearchTarget>()
            fun add(
                id: String,
                group: String,
                label: String,
                tab: StyleTab,
                extra: String = "",
                lock: SearchLock? = null,
                action: SearchAction,
            ) {
                out += SearchTarget(id, group, label, tab, "$group $label $extra".lowercase(), lock, action)
            }
            for (attr in StyleAttribute.entries) add("attr:${attr.name.lowercase()}", "Text", attr.label, StyleTab.TEXT, action = SearchAction.Attribute(attr))
            val cases = listOf(CaseMode.NONE to "Off", CaseMode.UPPER to "UPPER", CaseMode.LOWER to "lower", CaseMode.MOCKING to "mOcKiNg")
            for ((mode, label) in cases) {
                add("case:${mode.name.lowercase()}", "Case", label, StyleTab.TEXT, mode.name.lowercase(), action = SearchAction.Case(mode))
            }
            for (level in 0..3) {
                add(
                    "zalgo:$level", "Zalgo", if (level == 0) "Off" else level.toString(), StyleTab.TEXT,
                    lock = if (level > 0) SearchLock.ZALGO else null, action = SearchAction.Zalgo(level),
                )
            }
            for (kind in ColourKind.entries) {
                add("colour:${kind.name.lowercase()}", "Colour", kind.label, StyleTab.COLOUR, "color", SearchLock.COLOUR, SearchAction.Colour(kind))
            }
            for (unicode in UnicodeStyle.entries) {
                add("unicode:${unicode.rawValue}", "Unicode", unicode.label, StyleTab.FONT, action = SearchAction.Unicode(unicode))
            }
            for (kind in listOf(ArtFontKind.FIGLET, ArtFontKind.TDF)) {
                val group = if (kind == ArtFontKind.FIGLET) "FIGlet" else "TheDraw"
                for (entry in ArtFontCatalog.list(kind)) {
                    add("font:${kind.name.lowercase()}:${entry.name}", group, entry.name, StyleTab.FONT, entry.note, action = SearchAction.Font(entry))
                }
            }
            return out
        }
    }
}

private fun colourKindOf(kind: String): ColourKind = when (kind) {
    "solid" -> ColourKind.SOLID
    "rainbow" -> ColourKind.RAINBOW
    "gradient" -> ColourKind.GRADIENT
    "wordCycle" -> ColourKind.WORD_CYCLE
    else -> ColourKind.NONE
}

private fun artKindOf(kind: String): ArtFontKind? = when (kind) {
    "figlet" -> ArtFontKind.FIGLET
    "tdf" -> ArtFontKind.TDF
    else -> null
}

private fun ColorMode.withBg(bg: Int?): ColorMode = when (this) {
    ColorMode.None -> ColorMode.None
    is ColorMode.Solid -> copy(bg = bg)
    is ColorMode.Rainbow -> copy(bg = bg)
    is ColorMode.Gradient -> copy(bg = bg)
    is ColorMode.WordCycle -> copy(bg = bg)
}

