package com.kevinpostal.fiberirc.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Device-local theme (iOS `DisplaySettings.appearance`), never synced. Names lowercase to the web
 * theme IDs (`site/frontend/src/lib/themes.ts`); [DisplaySettingsStore] persists `name.lowercase()`,
 * so stored values decode back and unknown ones fall back to [SYSTEM].
 */
enum class Appearance { SYSTEM, LIGHT, DARK, GRUVBOX, MONOKAI, DRACULA, MIRC }

/** Shared web palette roles and Android surface treatments, resolved once per explicit theme. */
@Immutable
data class FiberIrcColors(
    val theme: Appearance,
    val rowShape: RoundedCornerShape,
    val inputShape: RoundedCornerShape,
    val selected: Color,
    val onSelected: Color,
    val selectedEdge: Color,
    val focus: Color,
    val mentionMark: Color,
    // Surfaces
    val background: Color,
    val panel: Color,
    val panelAlt: Color,
    val inputArea: Color,
    val inputPill: Color,
    val inputPillBorder: Color,
    val field: Color,
    val hover: Color,
    val border: Color,
    val borderDark: Color,
    val groupedBackground: Color,
    val groupedCell: Color,
    val rowHighlight: Color,
    val selfRow: Color,
    val noticeRow: Color,
    val unreadBar: Color,
    val unreadBarText: Color,
    val seenDividerLine: Color,
    val seenDividerText: Color,
    val drawerBackground: Color,
    val networkRow: Color,
    // Text
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val heading: Color,
    val chatText: Color,
    val logText: Color,
    val logArrow: Color,
    val noticeText: Color,
    val bufferText: Color,
    val bufferUnreadText: Color,
    val bufferInactiveText: Color,
    // Brand / accent / status
    val link: Color,
    val fiber: Color,
    val submitGreen: Color,
    val online: Color,
    val offlineError: Color,
    val eventNick: Color,
    val eventTopic: Color,
    val artBackground: Color,
    val badge: Color,
    val badgeText: Color,
    val accent: Color,
    /** Text and glyphs on an [accent] fill. */
    val onAccent: Color,
    val violet: Color,
    /** Letter on a nick-coloured avatar (nick colours are darkened in light appearance). */
    val avatarText: Color,
    /** Which appearance these tokens resolve: feeds [legible], [nickColor], [prefixColor]. */
    val dark: Boolean,
) {
    val classic: Boolean get() = theme == Appearance.MIRC
    val navBar: Color get() = networkRow
    val offline: Color get() = offlineError
    val error: Color get() = offlineError

    // System materials: UIKit's own fills, separators and glass, the same in every theme.
    /** Floating glass (tab bar, composer, bar buttons) over the blurred content behind it. */
    val glass: Color get() = if (dark) Color(0xB82C2C2E) else Color(0x80FCFCFC)
    /** Glass that has nothing to blur (menus, alerts and sheets live in their own window). */
    val glassSolid: Color get() = if (dark) Color(0xFF2A2A2C) else Color(0xFFF7F7F8)
    val glassEdge: Color get() = if (dark) Color(0x2EFFFFFF) else Color(0x1F000000)
    /** Bar buttons on the opaque navigation bar. */
    val glassButton: Color get() = if (dark) Color(0x24FFFFFF) else Color(0x66FFFFFF)
    /** `tertiarySystemFill`: segmented tracks, quiet capsules. */
    val fill: Color get() = if (dark) Color(0x3D767680) else Color(0x1F767680)
    /** `systemFill`: alert and action-sheet buttons, the off switch. */
    val fillStrong: Color get() = if (dark) Color(0x5C787880) else Color(0x3D787880)
    val separator: Color get() = border
    val sectionText: Color get() = textSecondary
}

private fun hex(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

/** Linear 8-bit mix of two opaque colours (Sass `color.mix($a, $b, $weight)`). */
internal fun mix(a: Color, b: Color, weight: Double): Color {
    val w = weight.coerceIn(0.0, 1.0)
    fun ch(f: (Color) -> Float) = ((f(a) * w + f(b) * (1 - w)) * 255).roundToInt().coerceIn(0, 255)
    return Color(red = ch { it.red }, green = ch { it.green }, blue = ch { it.blue }, alpha = 255)
}

private fun paletteColors(
    theme: Appearance, chrome: Int, chat: Int, surface: Int, raised: Int, border: Int,
    text: Int, muted: Int, link: Int, accent: Int, onAccent: Int,
    mention: Int, mentionMark: Int, focus: Int, rowRadius: Int, inputRadius: Int,
    success: Int, warning: Int, danger: Int, violet: Int,
    selected: Int = accent, onSelected: Int = onAccent, selectedEdge: Int? = null,
    fiber: Int = accent, submitGreen: Int = success, eventTopic: Int = link,
): FiberIrcColors {
    val dark = theme != Appearance.LIGHT && theme != Appearance.MIRC
    val accentColor = hex(accent)
    return FiberIrcColors(
        theme = theme,
        rowShape = RoundedCornerShape(rowRadius.dp),
        inputShape = RoundedCornerShape(inputRadius.dp),
        selected = hex(selected),
        onSelected = hex(onSelected),
        selectedEdge = selectedEdge?.let(::hex) ?: Color.Transparent,
        focus = hex(focus),
        mentionMark = hex(mentionMark),
        background = hex(chat),
        panel = hex(surface),
        panelAlt = hex(surface),
        inputArea = hex(if (theme == Appearance.MIRC) chrome else surface),
        inputPill = hex(raised),
        inputPillBorder = hex(muted),
        field = hex(raised),
        hover = mix(hex(text), hex(surface), 0.08),
        border = hex(border),
        borderDark = hex(border),
        groupedBackground = hex(chrome),
        groupedCell = hex(surface),
        rowHighlight = hex(mention),
        selfRow = hex(chat),
        noticeRow = hex(raised),
        unreadBar = accentColor,
        unreadBarText = hex(onAccent),
        seenDividerLine = hex(link),
        seenDividerText = hex(link),
        drawerBackground = hex(surface),
        networkRow = hex(chrome),
        textPrimary = hex(text),
        textSecondary = hex(muted),
        textTertiary = hex(muted),
        heading = hex(text),
        chatText = hex(text),
        logText = hex(muted),
        logArrow = hex(muted),
        noticeText = hex(muted),
        bufferText = hex(muted),
        bufferUnreadText = hex(text),
        bufferInactiveText = hex(muted),
        link = hex(link),
        fiber = hex(fiber),
        submitGreen = hex(submitGreen),
        online = hex(success),
        offlineError = hex(danger),
        eventNick = hex(warning),
        eventTopic = hex(eventTopic),
        artBackground = hex(0x000000),
        badge = hex(if (dark) 0xff9c98 else 0xb51d34),
        badgeText = if (dark) hex(0x351017) else Color.White,
        accent = accentColor,
        onAccent = hex(onAccent),
        violet = hex(violet),
        avatarText = if (dark) Color(red = 0f, green = 0f, blue = 0f, alpha = 0.85f)
        else Color(red = 1f, green = 1f, blue = 1f, alpha = 0.92f),
        dark = dark,
    )
}

val FiberIrcDarkColors = paletteColors(
    theme = Appearance.DARK, chrome = 0x0a1424, chat = 0x000000,
    surface = 0x101f33, raised = 0x192e49, border = 0x314764,
    text = 0xe2ecfa, muted = 0xaec1da, link = 0x80ccff, accent = 0x1c60d8, onAccent = 0xffffff,
    selectedEdge = 0x9ddfff, mention = 0x0e2944, mentionMark = 0x62ceff,
    focus = 0x80ccff, rowRadius = 5, inputRadius = 18,
    success = 0x3fb950, warning = 0xf59e0b, danger = 0xf85149, violet = 0x8b6ef8,
    fiber = 0x67e8f9, submitGreen = 0x238636, eventTopic = 0x67e8f9,
)

val FiberIrcLightColors = paletteColors(
    theme = Appearance.LIGHT, chrome = 0xdce5ff, chat = 0xffffff,
    surface = 0xeff3ff, raised = 0xffffff, border = 0xb0c0e5,
    text = 0x18233e, muted = 0x465572, link = 0x184db0, accent = 0x4147c5, onAccent = 0xffffff,
    mention = 0xe7eaff, mentionMark = 0x5140bf,
    focus = 0x4147c5, rowRadius = 10, inputRadius = 18,
    success = 0x1a7f37, warning = 0xa36907, danger = 0xb91c1e, violet = 0x8b6ef8,
    fiber = 0x0891b2, submitGreen = 0x1f883d, eventTopic = 0x07809e,
)

val FiberIrcGruvboxColors = paletteColors(
    theme = Appearance.GRUVBOX, chrome = 0x211b17, chat = 0x282828,
    surface = 0x342a22, raised = 0x42342a, border = 0x705740,
    text = 0xf5e6bd, muted = 0xd0bfa0, link = 0x95debf, accent = 0xffc451, onAccent = 0x30200e,
    selected = 0x554021, onSelected = 0xffdb8a, selectedEdge = 0xffc451,
    mention = 0x443321, mentionMark = 0xffab64, focus = 0xffc451, rowRadius = 4, inputRadius = 7,
    success = 0xb8bb26, warning = 0xfabd2f, danger = 0xff8a75, violet = 0xe6a3b7,
)

val FiberIrcMonokaiColors = paletteColors(
    theme = Appearance.MONOKAI, chrome = 0x131a16, chat = 0x272822,
    surface = 0x202b22, raised = 0x30392a, border = 0x4f6546,
    text = 0xf5f8e9, muted = 0xc1cbb0, link = 0x69e6fa, accent = 0xb2f441, onAccent = 0x1b280a,
    selected = 0x344526, onSelected = 0xcdfc76, selectedEdge = 0xb2f441,
    mention = 0x402938, mentionMark = 0xff83b5, focus = 0x69e6fa, rowRadius = 2, inputRadius = 4,
    success = 0xa6e22e, warning = 0xe6db74, danger = 0xff80ab, violet = 0xc3a1ff,
)

val FiberIrcDraculaColors = paletteColors(
    theme = Appearance.DRACULA, chrome = 0x20172f, chat = 0x282a36,
    surface = 0x302440, raised = 0x403153, border = 0x59476f,
    text = 0xf6f1ff, muted = 0xc9bcdc, link = 0x8feaff, accent = 0xc7a0ff, onAccent = 0x26163e,
    selected = 0x4b3866, onSelected = 0xead7ff,
    mention = 0x422d49, mentionMark = 0xff96d4, focus = 0xc7a0ff, rowRadius = 22, inputRadius = 24,
    success = 0x50fa7b, warning = 0xf1fa8c, danger = 0xff8080, violet = 0xbd93f9,
)

val FiberIrcMircColors = paletteColors(
    theme = Appearance.MIRC, chrome = 0xc0c0c0, chat = 0xffffff,
    surface = 0xededed, raised = 0xffffff, border = 0x777777,
    text = 0x000000, muted = 0x363636, link = 0x0000b0, accent = 0x000080, onAccent = 0xffffff,
    mention = 0xd9f3ee, mentionMark = 0x006458,
    focus = 0x000080, rowRadius = 0, inputRadius = 0,
    success = 0x005800, warning = 0x663300, danger = 0xa00000, violet = 0x800080,
)

fun fiberIrcColors(dark: Boolean): FiberIrcColors = if (dark) FiberIrcDarkColors else FiberIrcLightColors

/**
 * Tokens for [appearance] (`SYSTEM` follows [systemDark]); every other variant is fixed, matching the
 * web `color-scheme` per theme (gruvbox/monokai/dracula are dark, mirc is light).
 */
fun fiberIrcColors(appearance: Appearance, systemDark: Boolean): FiberIrcColors = when (appearance) {
    Appearance.SYSTEM -> fiberIrcColors(systemDark)
    Appearance.LIGHT -> FiberIrcLightColors
    Appearance.DARK -> FiberIrcDarkColors
    Appearance.GRUVBOX -> FiberIrcGruvboxColors
    Appearance.MONOKAI -> FiberIrcMonokaiColors
    Appearance.DRACULA -> FiberIrcDraculaColors
    Appearance.MIRC -> FiberIrcMircColors
}

/** Static brand colours, identical in both appearances. */
object Brand {
    val brandCyan = hex(0x67e8f9) // logo tile
    val fiberHi = hex(0xa5f3fc)
    val fiberDeep = hex(0x0e7490)
    val amber = hex(0xf59e0b) // Highlight Words tile
    val teal = hex(0x2dd4bf) // Blocked Users tile
    val switchGreen = hex(0x34c759) // Untinted system switches
}

val LocalFiberIrcColors = staticCompositionLocalOf { FiberIrcDarkColors }

/** True when [appearance] resolves to dark (SYSTEM follows the OS). */
@Composable
@ReadOnlyComposable
fun isDarkAppearance(appearance: Appearance): Boolean = when (appearance) {
    Appearance.SYSTEM -> isSystemInDarkTheme()
    Appearance.LIGHT, Appearance.MIRC -> false
    Appearance.DARK, Appearance.GRUVBOX, Appearance.MONOKAI, Appearance.DRACULA -> true
}

/**
 * Device text-size preset (web `TEXT_SIZE_PRESET_RATIO` in `stores/preferences.svelte.ts`): multiplies
 * the base size on top of the system font size, exactly like the web preset.
 */
enum class TextSizePreset(val ratio: Float) {
    S(0.875f), M(1f), L(1.125f), XL(1.25f), XXL(1.5f);

    companion object {
        fun decode(raw: String?): TextSizePreset =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: M
    }
}

/** Web `isChatScalePct`: an integer 80–140 in steps of 5. */
fun isChatScalePct(value: Int): Boolean = value in 80..140 && value % 5 == 0

/** Log/chat text size: the web `root.style.fontSize` preset times the `chatScalePct` multiplier. */
fun chatTextSp(baseSp: Float, preset: TextSizePreset, chatScalePct: Int): Float =
    baseSp * preset.ratio * chatScalePct / 100

/**
 * The Material3 scheme over the same tokens. Every role is set: a role left out keeps Material's baseline purple, which
 * then shows in whichever component reads it (navigation bars, chips, fields, dialogs).
 */
private fun materialScheme(c: FiberIrcColors): ColorScheme {
    val raised = c.field
    return (if (c.dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent, onPrimary = c.onAccent,
        primaryContainer = c.accent, onPrimaryContainer = c.onAccent, inversePrimary = c.accent,
        secondary = c.link, onSecondary = c.background,
        secondaryContainer = c.hover, onSecondaryContainer = c.textPrimary,
        tertiary = c.accent, onTertiary = c.onAccent,
        tertiaryContainer = c.hover, onTertiaryContainer = c.textPrimary,
        background = c.background, onBackground = c.textPrimary,
        surface = c.groupedCell, onSurface = c.textPrimary,
        surfaceVariant = c.panel, onSurfaceVariant = c.textSecondary, surfaceTint = Color.Transparent,
        surfaceDim = c.groupedBackground, surfaceBright = c.groupedCell,
        surfaceContainerLowest = c.groupedCell, surfaceContainerLow = raised, surfaceContainer = raised,
        surfaceContainerHigh = raised, surfaceContainerHighest = c.field,
        inverseSurface = c.inputArea, inverseOnSurface = c.textPrimary,
        outline = c.border, outlineVariant = c.separator,
        error = c.offlineError, onError = Color.White, errorContainer = c.offlineError, onErrorContainer = Color.White,
        scrim = Color.Black,
    )
}

/**
 * Provides [LocalFiberIrcColors] for [appearance] plus a Material3 scheme, type scale and shapes built from the same
 * tokens, and keeps the system bars' icons readable on the theme (which may differ from the system's own light/dark).
 */
@Composable
fun FiberIrcTheme(appearance: Appearance = Appearance.SYSTEM, content: @Composable () -> Unit) {
    val colors = fiberIrcColors(appearance, isSystemInDarkTheme())
    val scheme = remember(colors) { materialScheme(colors) }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !colors.dark
                isAppearanceLightNavigationBars = !colors.dark
            }
        }
    }
    CompositionLocalProvider(LocalFiberIrcColors provides colors) {
        MaterialTheme(colorScheme = scheme, shapes = FiberIrcShapes, typography = FiberIrcTypography, content = content)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Text colour for a `*status` connection-log NOTICE tagged with an engine phase. `null` for an untagged
 * notice or any other tag (e.g. `"motd"`): the caller falls back to `noticeText`/`logText`.
 */
fun serverLogColor(tag: String?, c: FiberIrcColors): Color? = when (tag) {
    "connecting", "registering", "sasl_start" -> c.eventTopic
    "welcome", "sasl_done" -> c.online
    "warn", "retry" -> c.eventNick
    "error", "disabled", "sasl_fail", "fail" -> c.offlineError
    else -> null
}

// MARK: Contrast

/** Exact 8-bit sRGB components as Doubles (UIKit `getRed` on a hex colour), not the Float accessors. */
private fun Color.rgb(): DoubleArray {
    val argb = toArgb()
    return doubleArrayOf(((argb shr 16) and 0xff) / 255.0, ((argb shr 8) and 0xff) / 255.0, (argb and 0xff) / 255.0)
}

private fun luminance(c: Color): Double = c.rgb().let { luminance(it[0], it[1], it[2]) }

/** WCAG 2.x contrast ratio (1…21) of two colours (alpha ignored). */
fun contrastRatio(a: Color, b: Color): Double = contrastRatio(luminance(a), luminance(b))

private fun contrastRatio(la: Double, lb: Double): Double = (max(la, lb) + 0.05) / (min(la, lb) + 0.05)

private fun luminance(r: Double, g: Double, b: Double): Double {
    fun lin(v: Double) = if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
}

/** UIKit `getHue(_:saturation:brightness:alpha:)`: HSB components in 0…1. */
internal fun rgbToHsb(r: Double, g: Double, b: Double): DoubleArray {
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val d = mx - mn
    val s = if (mx == 0.0) 0.0 else d / mx
    var h = when {
        d == 0.0 -> 0.0
        mx == r -> ((g - b) / d) / 6.0
        mx == g -> ((b - r) / d + 2.0) / 6.0
        else -> ((r - g) / d + 4.0) / 6.0
    }
    if (h < 0) h += 1.0
    return doubleArrayOf(h, s, mx)
}

/** UIKit `UIColor(hue:saturation:brightness:alpha:)`: RGB components in 0…1. */
internal fun hsbToRgb(h: Double, s: Double, v: Double): DoubleArray {
    if (s == 0.0) return doubleArrayOf(v, v, v)
    val hh = (h - floor(h)) * 6.0
    val i = floor(hh).toInt() % 6
    val f = hh - floor(hh)
    val p = v * (1 - s)
    val q = v * (1 - s * f)
    val t = v * (1 - s * (1 - f))
    return when (i) {
        0 -> doubleArrayOf(v, t, p)
        1 -> doubleArrayOf(q, v, p)
        2 -> doubleArrayOf(p, v, t)
        3 -> doubleArrayOf(p, q, v)
        4 -> doubleArrayOf(t, p, v)
        else -> doubleArrayOf(v, p, q)
    }
}

private fun rgbColor(rgb: DoubleArray, alpha: Float, quantise: (Double) -> Int = { it.roundToInt() }): Color = Color(
    red = quantise(rgb[0] * 255),
    green = quantise(rgb[1] * 255),
    blue = quantise(rgb[2] * 255),
    alpha = (alpha * 255).roundToInt(),
)

private val legibleCache = ConcurrentHashMap<Int, Color>()

/**
 * A colour tuned for the black canvas (mIRC, nick, prefix colours) made readable in both appearances:
 * dark returns [c] unchanged (web parity); light keeps the hue, raises saturation to ≥0.6 (when ≥0.15)
 * and darkens brightness in 0.02 steps until it reaches 4.5:1 on white. Port of `Theme.legible`.
 */
fun legible(c: Color, dark: Boolean): Color {
    if (dark) return c
    val key = c.toArgb() and 0xffffff
    return legibleCache.getOrPut(key) { lightVariant(c) }
}

private fun lightVariant(c: Color): Color {
    val hsb = c.rgb().let { rgbToHsb(it[0], it[1], it[2]) }
    val h = hsb[0]
    var s = hsb[1]
    var b = hsb[2]
    if (s >= 0.15) s = max(s, 0.6)
    var v = hsbToRgb(h, s, b)
    while (contrastRatio(luminance(v[0], v[1], v[2]), 1.0) < 4.5 && b > 0) {
        b = max(0.0, b - 0.02)
        v = hsbToRgb(h, s, b)
    }
    // iOS keeps the exact CGFloat colour; Compose stores 8 bits per channel. Rounding can tip a colour that
    // just reached 4.5:1 back under it (e.g. green 128.4999… → 129), so round down (darker) in that case.
    val rounded = rgbColor(v, c.alpha)
    return if (contrastRatio(rounded, Color.White) >= 4.5 || b <= 0) rounded
    else rgbColor(v, c.alpha) { floor(it).toInt() }
}

/** [c] at the given HSB brightness factor, same hue/saturation/alpha. */
internal fun scaleBrightness(c: Color, factor: Double): Color {
    val hsb = c.rgb().let { rgbToHsb(it[0], it[1], it[2]) }
    return rgbColor(hsbToRgb(hsb[0], hsb[1], hsb[2] * factor), c.alpha)
}

// MARK: Members

// Member prefix colours (web MemberList.svelte:169-174), raw; [prefixColor] applies [legible].
private val prefixPalette: Map<Char, Color> = mapOf(
    '!' to hex(0xff5f52), '*' to hex(0xff5f52), '~' to hex(0xf2bd2b), '&' to hex(0xb083f0),
    '@' to hex(0xf2585b), '%' to hex(0xe08a2e), '+' to hex(0x3fd12a),
)

/** Colour for a member's highest prefix (first char of [prefixes]); no/unknown prefix → `chatText`. */
fun prefixColor(prefixes: String, c: FiberIrcColors): Color =
    prefixes.firstOrNull()?.let { prefixPalette[it] }?.let { legible(it, c.dark) } ?: c.chatText

/**
 * Member-list rank band by highest prefix (iOS `Theme.memberCategory`). [title] is the group header text.
 * Colours: IRCCloud's member group bands (`UsersTableView.m`), Midnight (dark) / Dawn (light).
 */
enum class MemberCategory(
    val title: String,
    private val bgDark: Int,
    private val bgLight: Int,
    private val headingDark: Int,
    private val headingLight: Int,
) {
    OPERS("Opers", 0x43260f, 0xffffd1, 0xfdbeb4, 0xe02305),
    OWNERS("Owners", 0x3f3722, 0xffffd1, 0xffebb4, 0xe7aa00),
    ADMINS("Admins", 0x281c31, 0xedccff, 0xc872ff, 0x6500a5),
    OPS("Ops", 0x451c1c, 0xfef2f2, 0xf4a9aa, 0xba1719),
    HALFOPS("Halfops", 0x372e20, 0xfffaf2, 0xffbf82, 0xb55900),
    VOICED("Voiced", 0x27331f, 0xf4ffed, 0x99ff7e, 0x25b100),
    MEMBERS("Members", 0x1b2432, 0xd9e7ff, 0x88b2dd, 0x666666),
    ;

    /** Group header band. */
    fun background(dark: Boolean): Color = hex(if (dark) bgDark else bgLight)

    /** Group header title and count colour; the light heading goes through [legible]. */
    fun heading(dark: Boolean): Color = if (dark) hex(headingDark) else legible(hex(headingLight), dark = false)

    companion object {
        fun of(prefixes: String): MemberCategory = when (prefixes.firstOrNull()) {
            '!', '*' -> OPERS
            '~' -> OWNERS
            '&' -> ADMINS
            '@' -> OPS
            '%' -> HALFOPS
            '+' -> VOICED
            else -> MEMBERS
        }
    }
}
