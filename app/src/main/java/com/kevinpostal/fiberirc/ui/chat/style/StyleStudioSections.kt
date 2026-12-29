package com.kevinpostal.fiberirc.ui.chat.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.ArtFontEntry
import com.kevinpostal.fiberirc.data.irc.ArtFontKind
import com.kevinpostal.fiberirc.data.irc.ArtWrapMode
import com.kevinpostal.fiberirc.data.irc.CaseMode
import com.kevinpostal.fiberirc.data.irc.ColorMode
import com.kevinpostal.fiberirc.data.irc.ComposeTextEffects
import com.kevinpostal.fiberirc.data.irc.FontMode
import com.kevinpostal.fiberirc.data.irc.FontSortOrder
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.RAINBOW_CLASSIC
import com.kevinpostal.fiberirc.data.irc.RAINBOW_SMOOTH
import com.kevinpostal.fiberirc.data.irc.RainbowPalette
import com.kevinpostal.fiberirc.data.irc.UnicodeStyle
import com.kevinpostal.fiberirc.data.irc.clampArtWrapWidth
import com.kevinpostal.fiberirc.data.irc.composeColorName
import com.kevinpostal.fiberirc.ui.chat.ArtBackground
import com.kevinpostal.fiberirc.ui.components.OutlinedButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// region Shared pieces

@Composable
private fun StudioHeader(title: String) {
    Text(
        title.uppercase(),
        color = LocalFiberIrcColors.current.sectionText,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** A titled card. One that [continues] over the list items below it leaves its bottom corners to the last of them. */
@Composable
private fun StudioCard(title: String, continues: Boolean = false, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = Grid.margin)
            .clip(if (continues) RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp) else Corners.card)
            .background(LocalFiberIrcColors.current.groupedCell)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(Grid.margin),
    ) {
        StudioHeader(title)
        content()
    }
}

@Composable
private fun StudioNote(text: String) {
    Text(text, color = LocalFiberIrcColors.current.textSecondary, style = MaterialTheme.typography.bodySmall)
}

/** Toggle tile: accent fill + white when on, field fill + hairline when off. */
@Composable
private fun StudioTile(
    on: Boolean,
    onClick: () -> Unit,
    label: String,
    testTag: String,
    minHeight: Dp = 52.dp,
    content: @Composable () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.fillMaxWidth().height(minHeight).clip(shape)
            .background(if (on) c.accent else c.field)
            .then(if (!on) Modifier.border(0.5.dp, c.border, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label; this.selected = on }
            .testTag(testTag)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun StudioSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    id: String,
    enabled: Boolean = true,
) {
    Box(Modifier.alpha(if (enabled) 1f else 0.4f)) {
        SegmentedControl(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = { if (enabled) onSelect(it) },
            modifier = Modifier.testTag(id),
        )
    }
}

/** The 99 mIRC colours (code 99 has none), optionally preceded by "no colour". */
@Composable
private fun SwatchGrid(
    allowsNone: Boolean,
    selected: List<Int>,
    ordered: Boolean,
    onPick: (Int) -> Unit,
    enabled: Boolean = true,
) {
    val c = LocalFiberIrcColors.current
    FlowRow(
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.4f),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (allowsNone) {
            val on = selected.contains(-1)
            Box(
                Modifier.size(34.dp).border(
                    (if (on) 2.5.dp else 1.dp),
                    if (on) c.accent else c.border,
                    RoundedCornerShape(10.dp),
                ).clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { if (enabled) onPick(-1) }
                    .semantics { contentDescription = "No colour"; this.selected = on }
                    .testTag("styleSwatchNone"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Block, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(18.dp))
            }
        }
        for (code in 0..98) {
            val order = selected.indexOf(code)
            val on = order >= 0
            val fill = IrcFormatting.color(code) ?: Color.Transparent
            Box(
                Modifier.size(34.dp)
                    .border(if (on) 2.5.dp else 0.dp, c.accent, RoundedCornerShape(10.dp))
                    .padding(if (on) 2.dp else 0.dp)
                    .clip(RoundedCornerShape(8.dp)).background(fill)
                    .border(if (on) 2.dp else 0.5.dp, if (on) Color.White else c.border, RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) { if (enabled) onPick(code) }
                    .semantics { contentDescription = composeColorName(code); this.selected = on }
                    .testTag("styleSwatch$code"),
                contentAlignment = Alignment.Center,
            ) {
                if (on && ordered) {
                    Text(
                        "${order + 1}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }
}

/** Horizontal colour ramp (rainbow palette / gradient ends). */
@Composable
private fun StudioRamp(codes: List<Int>) {
    val colors = codes.map { IrcFormatting.color(it) ?: Color.Transparent }
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(Corners.capsule)
            .background(Brush.linearGradient(colors)),
    )
}

/** "4 rows", "1 row", or "?" when the font's height is unknown. */
private fun ArtFontEntry.rowsLabel(): String = if (rows <= 0) "?" else if (rows == 1) "1 row" else "$rows rows"

// endregion

// region Text

fun LazyListScope.textSection(draft: ComposeStyleDraft) {
    item(key = "attrs") {
        StudioCard(title = "Attributes") {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                for (row in StyleAttribute.entries.chunked(3)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                        for (attr in row) {
                            val on = when (attr) {
                                StyleAttribute.BOLD -> draft.style.bold
                                StyleAttribute.ITALIC -> draft.style.italic
                                StyleAttribute.UNDERLINE -> draft.style.underline
                                StyleAttribute.STRIKETHROUGH -> draft.style.strikethrough
                                StyleAttribute.MONOSPACE -> draft.style.monospace
                                StyleAttribute.REVERSE -> draft.style.reverse
                            }
                            Box(Modifier.weight(1f)) {
                                StudioTile(on, { draft.toggle(attr) }, attr.label, "styleChip$attr") {
                                    AttributeLabel(attr, on)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    item(key = "case") {
        val modes = listOf(CaseMode.NONE, CaseMode.UPPER, CaseMode.LOWER, CaseMode.MOCKING)
        val labels = listOf("Off", "UPPER", "lower", "mOcKiNg")
        StudioCard(title = "Case") {
            StudioSegmented(labels, modes.indexOf(draft.style.caseMode), { draft.setCase(modes[it]) }, "styleCaseSeg")
        }
    }
    item(key = "zalgo") {
        StudioCard(title = "Zalgo") {
            StudioSegmented(
                listOf("Off", "1", "2", "3"), draft.style.zalgo.coerceIn(0, 3), { draft.setZalgo(it) },
                "styleZalgoSeg", enabled = !draft.fontIsArt,
            )
            if (draft.fontIsArt) {
                StudioNote("Art fonts draw their own glyphs — combining marks would break the rows.")
            }
        }
    }
}

@Composable
private fun AttributeLabel(attr: StyleAttribute, on: Boolean) {
    val c = LocalFiberIrcColors.current
    val style = MaterialTheme.typography.bodyLarge
    when (attr) {
        StyleAttribute.BOLD -> Text("Bold", style = style.copy(fontWeight = FontWeight.Bold))
        StyleAttribute.ITALIC -> Text("Italic", style = style.copy(fontStyle = FontStyle.Italic))
        StyleAttribute.UNDERLINE -> Text("Underline", style = style.copy(textDecoration = TextDecoration.Underline))
        StyleAttribute.STRIKETHROUGH -> Text("Strike", style = style.copy(textDecoration = TextDecoration.LineThrough))
        StyleAttribute.MONOSPACE -> Text("Mono", style = style.copy(fontFamily = FontFamily.Monospace))
        StyleAttribute.REVERSE -> {
            Box(
                Modifier.background(if (on) Color.White else c.textPrimary, Corners.capsule)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Reverse", color = if (on) c.accent else c.field, style = style)
            }
        }
    }
}

// endregion

// region Colour

fun LazyListScope.colourSection(draft: ComposeStyleDraft) {
    item(key = "colour") {
        StudioCard(title = "Colour") {
            StudioSegmented(
                ColourKind.entries.map { it.label },
                ColourKind.entries.indexOf(draft.colourKind),
                { draft.setColourKind(ColourKind.entries[it]) },
                "styleColourModeSeg", enabled = !draft.colorLocked,
            )
            if (draft.colorLocked) {
                StudioNote("TheDraw fonts carry their own colours.")
            }
            val color = draft.style.color
            if (color is ColorMode.Rainbow) {
                val palettes = listOf(RainbowPalette.CLASSIC, RainbowPalette.SMOOTH)
                StudioSegmented(
                    listOf("Classic 7", "Smooth 12"), palettes.indexOf(color.palette),
                    { draft.setPalette(palettes[it]) }, "stylePaletteSeg",
                )
                StudioRamp(if (color.palette == RainbowPalette.CLASSIC) RAINBOW_CLASSIC else RAINBOW_SMOOTH)
            } else if (color is ColorMode.Gradient) {
                StudioRamp(listOf(color.from, color.to))
            }
            if (draft.colourTargets.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
                ) {
                    for (target in draft.colourTargets) {
                        ColourChip(draft, target)
                    }
                }
                if (draft.colourTarget == ColourTarget.WORDS) {
                    StudioNote("Tap to add or remove (1–8)")
                }
                SwatchGrid(
                    allowsNone = draft.colourTarget == ColourTarget.BACKGROUND,
                    selected = draft.selectedCodes(draft.colourTarget),
                    ordered = draft.colourTarget == ColourTarget.WORDS,
                    onPick = { draft.pickSwatch(it) },
                    enabled = !draft.colorLocked,
                )
            }
        }
    }
}

@Composable
private fun ColourChip(draft: ComposeStyleDraft, target: ColourTarget) {
    val c = LocalFiberIrcColors.current
    val codes = draft.selectedCodes(target)
    val selected = draft.colourTarget == target
    val label = if (target == ColourTarget.WORDS) "${target.label} ${codes.size}/8" else target.label
    Row(
        Modifier.clip(Corners.capsule)
            .background(if (selected) c.accent.copy(alpha = 0.15f) else c.field)
            .border(if (selected) 1.dp else 0.5.dp, if (selected) c.accent else c.border, Corners.capsule)
            .clickable(role = Role.Button) { draft.colourTarget = target }
            .semantics { contentDescription = label; this.selected = selected }
            .testTag("styleColourTarget${target.label}")
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val code = codes.firstOrNull()
        val fill = if (code != null && code >= 0) IrcFormatting.color(code) else null
        if (fill != null) {
            Box(
                Modifier.size(14.dp).clip(Corners.capsule).background(fill)
                    .border(0.5.dp, c.border, Corners.capsule),
            )
        } else {
            Icon(Icons.Outlined.Block, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(14.dp))
        }
        Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
    }
}

// endregion

// region Font

fun LazyListScope.fontSection(draft: ComposeStyleDraft) {
    item(key = "family") {
        StudioCard(title = "Family") {
            StudioSegmented(
                ArtFamily.entries.map { it.label },
                ArtFamily.entries.indexOf(draft.fontFamily),
                { draft.setFontFamily(ArtFamily.entries[it]) },
                "styleFamilySeg",
            )
            if (draft.fontFamily == ArtFamily.NONE) {
                StudioNote("Messages send in the reader's own font.")
            }
        }
    }
    if (draft.fontFamily == ArtFamily.UNICODE) {
        item(key = "unicode") {
            StudioCard(title = "Style") {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                    for (row in UnicodeStyle.entries.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                            for (s in row) {
                                Box(Modifier.weight(1f)) {
                                    val on = draft.style.font == FontMode.Unicode(s)
                                    StudioTile(on, { draft.setUnicode(s) }, s.label, "styleUnicode${s.rawValue}", 64.dp) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                ComposeTextEffects.applyUnicodeStyle("Sample", s),
                                                style = MaterialTheme.typography.titleLarge,
                                                maxLines = 1,
                                            )
                                            Text(
                                                s.label,
                                                color = LocalFiberIrcColors.current.textSecondary,
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
    if (draft.fontFamily == ArtFamily.FIGLET || draft.fontFamily == ArtFamily.TDF) {
        val tdf = draft.fontFamily == ArtFamily.TDF
        item(key = "width") {
            StudioCard(title = "Width") {
                val modes = listOf(ArtWrapMode.OFF, ArtWrapMode.WORD)
                StudioSegmented(
                    listOf("Off", "Wrap words"), modes.indexOf(draft.style.artWrap.mode),
                    { draft.setWrapMode(modes[it]) }, "styleWrapModeSeg",
                )
                if (draft.style.artWrap.mode == ArtWrapMode.WORD) {
                    val width = clampArtWrapWidth(draft.style.artWrap.width)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            value = width.toFloat(),
                            onValueChange = { draft.setWrapWidth(it.roundToInt()) },
                            modifier = Modifier.weight(1f).testTag("styleWrapWidth"),
                            valueRange = 20f..400f,
                            steps = 379,
                        )
                        Spacer(Modifier.width(Grid.margin))
                        Text(
                            "$width cols",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.width(64.dp),
                        )
                    }
                    StudioNote("Long banners fold between words — no glyph is ever cut mid-character.")
                }
            }
        }
        val entries = draft.fontEntries
        val rows = entries.size
        item(key = "pickHead") {
            // The card continues over the font rows below, which are lazy: TheDraw alone has over a thousand.
            StudioCard(title = "Pick", continues = rows > 0) {
                SearchField(
                    value = draft.fontFilter,
                    onValueChange = { draft.fontFilter = it },
                    placeholder = if (tdf) "Filter by name or file" else "Filter by name",
                    modifier = Modifier.testTag("styleFontFilter"),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(120.dp)) {
                        val sorts = listOf(FontSortOrder.ROWS, FontSortOrder.NAME)
                        StudioSegmented(
                            listOf("Rows", "Name"), sorts.indexOf(draft.fontSort),
                            { draft.fontSort = sorts[it] }, "styleFontSortSeg",
                        )
                    }
                    Spacer(Modifier.width(Grid.gutter))
                    Text(
                        "${entries.size} of ${draft.fontTotal}",
                        color = LocalFiberIrcColors.current.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        draft.galleryKind = if (tdf) ArtFontKind.TDF else ArtFontKind.FIGLET
                        draft.galleryFilter = draft.fontFilter
                        draft.tab = StyleTab.GALLERY
                    }, compact = true, modifier = Modifier.testTag("stylePreviewAll")) {
                        Text("Preview all")
                        Spacer(Modifier.width(2.dp))
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                if (rows == 0) StudioNote("No font matches “${draft.fontFilter}”.")
            }
        }
        itemsIndexed(entries, key = { _, e -> "pick:${e.kind}:${e.name}" }) { i, entry ->
            val last = i == rows - 1
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(if (last) RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp) else RectangleShape)
                    .background(LocalFiberIrcColors.current.groupedCell)
                    .padding(horizontal = 14.dp),
            ) {
                if (i > 0) Separator()
                FontRow(draft, entry)
            }
        }
    }
}

@Composable
private fun FontRow(draft: ComposeStyleDraft, entry: ArtFontEntry) {
    val c = LocalFiberIrcColors.current
    val selected = draft.isSelected(entry)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { draft.pickFont(entry) }
            .semantics { contentDescription = entry.name; this.selected = selected }
            .testTag("styleFontRow")
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
            if (entry.note.isNotEmpty()) {
                Text(entry.note, color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.width(Grid.gutter))
        Text(entry.rowsLabel(), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(Grid.gutter))
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
        }
    }
}

// endregion

// region Gallery

fun LazyListScope.gallerySection(draft: ComposeStyleDraft) {
    item(key = "galleryHead") {
        StudioCard(title = "Gallery") {
            val kinds = listOf(ArtFontKind.FIGLET, ArtFontKind.TDF)
            StudioSegmented(
                listOf("FIGlet", "TheDraw"), kinds.indexOf(draft.galleryKind),
                { draft.galleryKind = kinds[it] }, "styleGalleryKindSeg",
            )
            OutlinedTextField(
                value = draft.gallerySample,
                onValueChange = { draft.gallerySample = it },
                modifier = Modifier.testTag("styleGallerySample"),
                placeholder = { Text("Sample") },
                leadingIcon = { Icon(Icons.Outlined.TextFields, contentDescription = null) },
                singleLine = true,
            )
            SearchField(
                value = draft.galleryFilter,
                onValueChange = { draft.galleryFilter = it },
                placeholder = "Filter by name or file",
                modifier = Modifier.testTag("styleGalleryFilter"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(140.dp)) {
                    val sorts = listOf(FontSortOrder.ROWS, FontSortOrder.NAME)
                    StudioSegmented(
                        listOf("Rows", "Name"), sorts.indexOf(draft.gallerySort),
                        { draft.gallerySort = sorts[it] }, "styleGallerySortSeg",
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "${draft.galleryEntries.size} of ${draft.galleryTotal}",
                    color = LocalFiberIrcColors.current.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    val entries = draft.galleryEntries
    if (entries.isEmpty()) {
        item(key = "galleryEmpty") {
            Box(Modifier.padding(top = Grid.margin)) { StudioNote("No font matches “${draft.galleryFilter}”.") }
        }
    } else {
        items(entries, key = { "${it.kind}:${it.name}" }) { entry ->
            GalleryCard(draft, entry)
        }
    }
}

@Composable
private fun GalleryCard(draft: ComposeStyleDraft, entry: ArtFontEntry) {
    val c = LocalFiberIrcColors.current
    val selected = draft.isSelected(entry)
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().padding(top = Grid.margin).clip(shape).background(c.groupedCell)
            .then(if (selected) Modifier.border(2.dp, c.accent, shape) else Modifier)
            .clickable(role = Role.Button) { draft.pickFont(entry) }
            .semantics { contentDescription = entry.name; this.selected = selected }
            .testTag("styleGalleryCard")
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            if (entry.note.isNotEmpty()) {
                Spacer(Modifier.width(Grid.gutter))
                Text(
                    entry.note, color = c.textSecondary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, modifier = Modifier.weight(1f, fill = false),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(entry.rowsLabel(), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
            if (selected) {
                Spacer(Modifier.width(Grid.gutter))
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
        }
        var art by remember(entry.kind, entry.name, draft.gallerySample) { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(entry.kind, entry.name, draft.gallerySample) {
            art = withContext(Dispatchers.Default) { draft.galleryLines(entry) }
        }
        // StyleLines needs the card's bounded width to fit block art and scroll wide text itself.
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ArtBackground).padding(8.dp),
        ) {
            StyleLines(art, wrapText = false, modifier = Modifier.testTag("styleGalleryArt"))
        }
    }
}

// endregion
