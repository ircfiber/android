package com.kevinpostal.fiberirc.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.core.view.WindowCompat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// Design tokens ported from iOS FiberIRC/UI/Theme.swift, the design source for this app. `DARK` and `LIGHT` are its
// two appearances (IRCCloud Midnight / Dawn, verbatim); `GRUVBOX` + `MONOKAI` + `DRACULA` + `MIRC` are the web
// palettes (`site/frontend/src/styles/themes/_palettes.scss`) under iOS's role mapping. The iOS high-contrast
// (`hcDark`/`hcLight`) variants are omitted: Android has no system "Increase Contrast" signal to drive them.

/**
 * Device-local theme (iOS `DisplaySettings.appearance`), never synced. Names lowercase to the web
 * theme IDs (`site/frontend/src/lib/themes.ts`); [DisplaySettingsStore] persists `name.lowercase()`,
 * so stored values decode back and unknown ones fall back to [SYSTEM].
 */
enum class Appearance { SYSTEM, LIGHT, DARK, GRUVBOX, MONOKAI, DRACULA, MIRC }

/** Every dynamic colour token of `Theme.swift`, resolved for one appearance. */
@Immutable
data class FiberIrcColors(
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
    /** Text on a [badge] fill (the web count badge paints `ui-on-accent` on `ui-danger`). */
    val badgeText: Color,
    val accent: Color,
    val accentActive: Color,
    /** Text and glyphs on an [accent] fill. */
    val onAccent: Color,
    val violet: Color,
    /** Letter on a nick-coloured avatar (nick colours are darkened in light appearance). */
    val avatarText: Color,
    /** Which appearance these tokens resolve: feeds [legible], [nickColor], [prefixColor]. */
    val dark: Boolean,
) {
    /** Navigation bar: same values as [networkRow] (IRCCloud Midnight / Dawn bar colour). */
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
    /** The selected segment's thumb. */
    val segmentThumb: Color get() = if (dark) Color(0xFF636366) else Color.White
    /** The selected tab's capsule. */
    val tabSelection: Color get() = if (dark) Color(0xB0000000) else Color(0x14000000)
    val separator: Color get() = if (dark) Color(0x99545458) else Color(0xFFE5E5EA)
    /** Grouped-list section headers and footers (`secondaryLabel`). */
    val sectionText: Color get() = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
}

private fun hex(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

val FiberIrcDarkColors = FiberIrcColors(
    background = hex(0x000000),
    panel = hex(0x1a1d21),
    panelAlt = hex(0x1b2432),
    inputArea = hex(0x2a2d33),
    inputPill = hex(0x1e2126),
    inputPillBorder = hex(0x1e2126),
    field = hex(0x0d1117),
    hover = hex(0x1a1a1a),
    border = hex(0x2c2f35),
    borderDark = hex(0x1a1c20),
    groupedBackground = hex(0x000000),
    groupedCell = hex(0x1b2432),
    rowHighlight = hex(0x2b2b2b),
    selfRow = hex(0x1f1f1f),
    noticeRow = hex(0x262626),
    unreadBar = hex(0x595959),
    unreadBarText = hex(0xcccccc),
    seenDividerLine = hex(0x4d4d4d),
    seenDividerText = hex(0xd2d8e0),
    drawerBackground = hex(0x000000),
    networkRow = hex(0x262626),
    textPrimary = hex(0xd1d5db),
    textSecondary = hex(0x8b949e),
    textTertiary = hex(0x6e7681),
    heading = hex(0xecf2f8),
    chatText = hex(0xcccccc),
    logText = hex(0x737373),
    logArrow = hex(0xb3b3b3),
    noticeText = hex(0xbfbfbf),
    bufferText = hex(0xd9d9d9),
    bufferUnreadText = hex(0xf2f2f2),
    bufferInactiveText = hex(0x999999),
    link = hex(0x58a6ff),
    fiber = hex(0x67e8f9),
    submitGreen = hex(0x238636),
    online = hex(0x3fb950),
    offlineError = hex(0xf85149),
    eventNick = hex(0xf59e0b),
    eventTopic = hex(0x67e8f9),
    artBackground = hex(0x000000),
    badge = hex(0xe51c18),
    badgeText = Color.White,
    accent = hex(0x1e72ff),
    accentActive = hex(0x1158cc),
    onAccent = Color.White,
    violet = hex(0x8b6ef8),
    avatarText = Color(red = 0f, green = 0f, blue = 0f, alpha = 0.85f),
    dark = true,
)

/** iOS's light appearance (IRCCloud Dawn), `Theme.dyn` light values verbatim. */
val FiberIrcLightColors = FiberIrcColors(
    background = hex(0xffffff),
    panel = hex(0xf6f8fa),
    panelAlt = hex(0xeef1f5),
    inputArea = hex(0xf6f8fa),
    inputPill = hex(0xffffff),
    inputPillBorder = hex(0xd0d7de),
    field = hex(0xffffff),
    hover = hex(0xf3f4f6),
    border = hex(0xd0d7de),
    borderDark = hex(0xe5e8eb),
    groupedBackground = hex(0xf2f2f7),
    groupedCell = hex(0xffffff),
    rowHighlight = hex(0xddf4ff),
    selfRow = hex(0xe2edff),
    noticeRow = hex(0xd9e7ff),
    unreadBar = hex(0xd9e8ff),
    unreadBarText = hex(0x002179),
    seenDividerLine = hex(0xd0d7de),
    seenDividerText = hex(0x57606a),
    drawerBackground = hex(0xd9e7ff),
    networkRow = hex(0xf2f7fc),
    textPrimary = hex(0x1f2328),
    textSecondary = hex(0x59636e),
    textTertiary = hex(0x6e7781),
    heading = hex(0x1f2328),
    chatText = hex(0x24292f),
    logText = hex(0x6e7781),
    logArrow = hex(0x57606a),
    noticeText = hex(0x57606a),
    bufferText = hex(0x1d40ff),
    bufferUnreadText = hex(0x1d40ff),
    bufferInactiveText = hex(0x436291),
    link = hex(0x0969da),
    fiber = hex(0x0891b2),
    submitGreen = hex(0x1f883d),
    online = hex(0x1a7f37),
    offlineError = hex(0xb91c1e),
    eventNick = hex(0xa36907),
    eventTopic = hex(0x07809e),
    artBackground = hex(0x000000),
    badge = hex(0xe51c18),
    badgeText = Color.White,
    accent = hex(0x1e5fd1),
    accentActive = hex(0x1158cc),
    onAccent = Color.White,
    violet = hex(0x8b6ef8),
    avatarText = Color(red = 1f, green = 1f, blue = 1f, alpha = 0.92f),
    dark = false,
)

/** Linear 8-bit mix of two opaque colours (Sass `color.mix($a, $b, $weight)`). */
internal fun mix(a: Color, b: Color, weight: Double): Color {
    val w = weight.coerceIn(0.0, 1.0)
    fun ch(f: (Color) -> Float) = ((f(a) * w + f(b) * (1 - w)) * 255).roundToInt().coerceIn(0, 255)
    return Color(red = ch { it.red }, green = ch { it.green }, blue = ch { it.blue }, alpha = 255)
}

/**
 * Builds a [FiberIrcColors] from one web `$palettes` entry
 * (`site/frontend/src/styles/themes/_palettes.scss`) with the roles iOS `Theme.themed` gives it. Chat row tints
 * follow the web (`--row-status-bg: ui-raised`, `--row-highlight-bg`: 12% accent over chat): iOS keeps its Midnight
 * greys there, which disappear against these canvases. ANSI art keeps a black canvas in every theme.
 */
private fun paletteColors(
    canvas: Int, chrome: Int, chat: Int, surface: Int, raised: Int, hover: Int,
    border: Int, controlBorder: Int, text: Int, muted: Int, accent: Int, onAccent: Int,
    link: Int, success: Int, warning: Int, danger: Int, violet: Int, dark: Boolean,
): FiberIrcColors {
    val accentColor = hex(accent)
    return FiberIrcColors(
        background = hex(chat),
        panel = hex(surface),
        panelAlt = hex(surface),
        inputArea = hex(surface),
        inputPill = hex(surface),
        inputPillBorder = hex(controlBorder),
        field = hex(surface),
        hover = hex(hover),
        border = hex(border),
        borderDark = hex(border),
        groupedBackground = hex(canvas),
        groupedCell = hex(surface),
        rowHighlight = mix(accentColor, hex(chat), 0.12),
        selfRow = hex(chat),
        noticeRow = hex(raised),
        unreadBar = accentColor,
        unreadBarText = hex(onAccent),
        seenDividerLine = hex(border),
        seenDividerText = hex(muted),
        drawerBackground = hex(chrome),
        networkRow = hex(chrome),
        textPrimary = hex(text),
        textSecondary = hex(muted),
        textTertiary = hex(muted),
        heading = hex(text),
        chatText = hex(text),
        logText = hex(muted),
        logArrow = hex(muted),
        noticeText = hex(muted),
        bufferText = hex(text),
        bufferUnreadText = hex(text),
        bufferInactiveText = hex(muted),
        link = hex(link),
        fiber = accentColor,
        submitGreen = hex(success),
        online = hex(success),
        offlineError = hex(danger),
        eventNick = hex(warning),
        eventTopic = hex(link),
        artBackground = hex(0x000000),
        badge = hex(0xe51c18),
        badgeText = Color.White,
        accent = accentColor,
        accentActive = scaleBrightness(accentColor, 0.8),
        onAccent = hex(onAccent),
        violet = hex(violet),
        avatarText = if (dark) Color(red = 0f, green = 0f, blue = 0f, alpha = 0.85f)
        else Color(red = 1f, green = 1f, blue = 1f, alpha = 0.92f),
        dark = dark,
    )
}

/** Web `gruvbox` palette, exact values (dark scheme). */
val FiberIrcGruvboxColors: FiberIrcColors = paletteColors(
    canvas = 0x1d2021, chrome = 0x1d2021, chat = 0x282828,
    surface = 0x32302f, raised = 0x3c3836, hover = 0x423c38,
    border = 0x665c54, controlBorder = 0xbdae93,
    text = 0xebdbb2, muted = 0xbdae93, accent = 0xfabd2f, onAccent = 0x282828,
    link = 0xa8c4b5, success = 0xb8bb26, warning = 0xfabd2f,
    danger = 0xff8a75, violet = 0xe6a3b7, dark = true,
)

/** Web `monokai` palette, exact values (dark scheme). */
val FiberIrcMonokaiColors: FiberIrcColors = paletteColors(
    canvas = 0x1e1f1c, chrome = 0x1e1f1c, chat = 0x272822,
    surface = 0x2d2e27, raised = 0x3e3d32, hover = 0x3e3d32,
    border = 0x5c5b50, controlBorder = 0xc0c0b5,
    text = 0xf8f8f2, muted = 0xc0c0b5, accent = 0xa6e22e, onAccent = 0x272822,
    link = 0x66d9ef, success = 0xa6e22e, warning = 0xe6db74,
    danger = 0xff80ab, violet = 0xc3a1ff, dark = true,
)

/** Web `dracula` palette, exact values (dark scheme). */
val FiberIrcDraculaColors: FiberIrcColors = paletteColors(
    canvas = 0x21222c, chrome = 0x21222c, chat = 0x282a36,
    surface = 0x282a36, raised = 0x343746, hover = 0x343746,
    border = 0x44475a, controlBorder = 0xb5bccf,
    text = 0xf8f8f2, muted = 0xb5bccf, accent = 0xbd93f9, onAccent = 0x282a36,
    link = 0x8be9fd, success = 0x50fa7b, warning = 0xf1fa8c,
    danger = 0xff8080, violet = 0xbd93f9, dark = true,
)

/** Web `mirc` palette, exact values (light scheme). */
val FiberIrcMircColors: FiberIrcColors = paletteColors(
    canvas = 0xc0c0c0, chrome = 0xc0c0c0, chat = 0xffffff,
    surface = 0xffffff, raised = 0xc0c0c0, hover = 0xdfdfdf,
    border = 0x808080, controlBorder = 0x606060,
    text = 0x000000, muted = 0x404040, accent = 0x000080, onAccent = 0xffffff,
    link = 0x0000a0, success = 0x005800, warning = 0x663300,
    danger = 0xa00000, violet = 0x800080, dark = false,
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
    val raised = c.glassSolid
    return (if (c.dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent, onPrimary = c.onAccent,
        primaryContainer = c.accent, onPrimaryContainer = c.onAccent, inversePrimary = c.accent,
        secondary = c.link, onSecondary = c.onAccent,
        secondaryContainer = c.hover, onSecondaryContainer = c.textPrimary,
        tertiary = c.fiber, onTertiary = c.onAccent,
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
