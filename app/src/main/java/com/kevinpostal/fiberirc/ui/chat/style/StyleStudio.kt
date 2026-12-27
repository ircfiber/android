package com.kevinpostal.fiberirc.ui.chat.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.ColorMode
import com.kevinpostal.fiberirc.data.irc.ComposeStyleRecent
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.RAINBOW_CLASSIC
import com.kevinpostal.fiberirc.data.irc.RAINBOW_SMOOTH
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.chat.ArtBackground
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.NavDoneButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.components.glass
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The composer's "Aa" sheet (ports iOS `StyleStudioView`): a draft editor over the stored
 * compose style with Cancel / Reset / Apply, a pinned live hero preview, Recent pills and
 * Text / Colour / Font / Gallery sections under a floating tab bar.
 */
@Composable
fun StyleStudioSheet(deviceSettings: DeviceSettingsStore, sampleText: String, budget: Int = 400, onDismiss: () -> Unit) {
    val settings by deviceSettings.settings.collectAsState()
    val draft = remember(sampleText) {
        ComposeStyleDraft(sampleText, ComposeStyleDraft.seedFor(settings), settings.composeStyleRecents)
    }
    draft.onFinish = { applied ->
        if (applied) deviceSettings.update { draft.computeApply(it) }
        onDismiss()
    }
    PageSheet(onDismiss = draft::requestCancel, canDismiss = { !draft.isDirty }) { StudioBody(draft, budget) }
    if (draft.confirmingDiscard) {
        AlertDialog(
            onDismissRequest = { draft.confirmingDiscard = false },
            title = { Text("Discard your changes?") },
            confirmButton = {
                TextButton(
                    onClick = { draft.confirmingDiscard = false; draft.finish(false) },
                    destructive = true,
                ) { Text("Discard Changes") }
            },
            dismissButton = {
                TextButton(onClick = { draft.confirmingDiscard = false }) { Text("Keep Editing") }
            },
        )
    }
}

@Composable
private fun StudioBody(draft: ComposeStyleDraft, budget: Int) {
    val c = LocalFiberIrcColors.current
    val searching = draft.searchQuery.trim { it.isWhitespace() }.isNotEmpty()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().background(c.groupedBackground)
        .onPreviewKeyEvent { e ->
            when {
                e.type != KeyEventType.KeyDown || draft.confirmingDiscard -> false
                e.key == Key.Escape -> { draft.requestCancel(); true }
                (e.isCtrlPressed || e.isMetaPressed) && (e.key == Key.Enter || e.key == Key.NumPadEnter) -> {
                    draft.finish(true); true
                }
                else -> false
            }
        }.focusRequester(focus).focusable()) {
        NavBar(
            title = "Text Style",
            leading = { NavCloseButton(onClick = draft::requestCancel) },
            trailing = {
                NavButton(
                    icon = Icons.Rounded.Replay,
                    contentDescription = "Reset",
                    onClick = { draft.reset() },
                    enabled = draft.isActive,
                )
                NavDoneButton(onClick = { draft.finish(true) }, label = "Apply")
            },
            below = {
                SearchField(
                    value = draft.searchQuery,
                    onValueChange = { draft.searchQuery = it },
                    placeholder = "Search styles… try ‘rainbow’, ‘bold’, ‘zalgo’",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter),
                )
            },
        )
        HeroPreview(draft, budget)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Grid.margin, end = Grid.margin, bottom = 120.dp),
            ) {
                if (searching) {
                    item(key = "search") { SearchResultsCard(draft) }
                } else {
                    item(key = "recents") { RecentsRow(draft) }
                    when (draft.tab) {
                        StyleTab.TEXT -> textSection(draft)
                        StyleTab.COLOUR -> colourSection(draft)
                        StyleTab.FONT -> fontSection(draft)
                        StyleTab.GALLERY -> gallerySection(draft)
                    }
                }
            }
            if (!searching) {
                StudioTabBar(draft, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

// region Hero preview

@Composable
private fun HeroPreview(draft: ComposeStyleDraft, budget: Int) {
    val c = LocalFiberIrcColors.current
    var preview by remember { mutableStateOf(StylePreview(emptyList(), 0, 0)) }
    LaunchedEffect(draft.style, draft.previewText, budget) {
        preview = withContext(Dispatchers.Default) { previewFor(draft.style, draft.previewText, budget) }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin).padding(top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
    ) {
        Text(
            draft.summary,
            color = if (draft.isActive) c.accent else c.textSecondary,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().testTag("styleSummary"),
        )
        val canvasShape = RoundedCornerShape(16.dp)
        Box(
            Modifier.fillMaxWidth().heightIn(max = 152.dp).clip(canvasShape).background(ArtBackground)
                .border(0.5.dp, c.border, canvasShape)
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
        ) {
            StyleLines(preview.lines, wrapText = !draft.fontIsArt, modifier = Modifier.testTag("stylePreview"))
        }
        val n = preview.lines.size
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Text(
                "${if (n == 1) "1 line" else "$n lines"} · longest ${preview.longest} B",
                color = c.textSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
            )
            if (preview.over > 0) {
                Text(
                    " · ${preview.over} over $budget B · send as snippet",
                    color = Brand.amber,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                )
            }
        }
        OutlinedTextField(
            value = draft.previewText,
            onValueChange = { draft.previewText = it },
            modifier = Modifier.testTag("stylePreviewText"),
            placeholder = { Text("Preview text") },
            leadingIcon = { Icon(Icons.Outlined.TextFields, contentDescription = null) },
            singleLine = true,
        )
    }
}

// endregion

// region Tab bar

private fun tabIcon(tab: StyleTab, selected: Boolean): ImageVector = when (tab) {
    StyleTab.TEXT -> if (selected) Icons.Filled.FormatBold else Icons.Outlined.FormatBold
    StyleTab.COLOUR -> if (selected) Icons.Filled.Palette else Icons.Outlined.Palette
    StyleTab.FONT -> if (selected) Icons.Filled.TextFields else Icons.Outlined.TextFields
    StyleTab.GALLERY -> if (selected) Icons.Filled.GridView else Icons.Outlined.GridView
}

@Composable
private fun StudioTabBar(draft: ComposeStyleDraft, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier.padding(horizontal = Grid.margin).padding(bottom = Grid.gutter)
            .glass(Corners.capsule).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (tab in StyleTab.entries) {
            val selected = draft.tab == tab
            Column(
                Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).clip(Corners.capsule)
                    .background(if (selected) c.accent.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable(role = Role.Tab) { draft.tab = tab }
                    .semantics { this.selected = selected }
                    .testTag("styleStudioTab${tab.title}")
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    tabIcon(tab, selected), contentDescription = null,
                    tint = if (selected) c.accent else c.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    tab.title,
                    color = if (selected) c.accent else c.textSecondary,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

// endregion

// region Recents

@Composable
private fun RecentsRow(draft: ComposeStyleDraft) {
    val c = LocalFiberIrcColors.current
    Column(
        Modifier.fillMaxWidth().padding(top = Grid.margin),
        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
    ) {
        Text(
            "RECENT",
            color = c.sectionText,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        if (draft.recents.isEmpty()) {
            Text(
                "Styles you apply show up here for one-click reuse.",
                color = c.textTertiary,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
            ) {
                for (recent in draft.recents) {
                    RecentPill(draft, recent)
                }
            }
        }
    }
}

@Composable
private fun RecentPill(draft: ComposeStyleDraft, recent: ComposeStyleRecent) {
    val c = LocalFiberIrcColors.current
    val current = recent.label == draft.summary
    val style = recent.style
    Row(
        Modifier.clip(Corners.capsule).background(c.groupedCell)
            .border(if (current) 1.5.dp else 0.5.dp, if (current) c.accent else c.border, Corners.capsule)
            .clickable(role = Role.Button) { draft.loadRecent(recent) }
            .semantics { contentDescription = recent.label }
            .testTag("styleRecent")
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecentSwatch(style.color)
        Text(
            recent.label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (style.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = when {
                    style.underline && style.strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                    style.underline -> TextDecoration.Underline
                    style.strikethrough -> TextDecoration.LineThrough
                    else -> TextDecoration.None
                },
            ),
            maxLines = 1,
        )
    }
}

/** 12 pt dot previewing a recent's colour mode. */
@Composable
private fun RecentSwatch(color: ColorMode) {
    val c = LocalFiberIrcColors.current
    val dot = Modifier.size(12.dp).clip(Corners.capsule)
    when (color) {
        ColorMode.None -> Spacer(dot.border(1.dp, c.textSecondary, Corners.capsule))
        is ColorMode.Solid -> Spacer(dot.background(IrcFormatting.color(color.fg) ?: Color.Transparent))
        is ColorMode.Rainbow -> {
            val pal = if (color.palette.name == "SMOOTH") RAINBOW_SMOOTH else RAINBOW_CLASSIC
            Spacer(dot.background(Brush.linearGradient(pal.map { IrcFormatting.color(it) ?: Color.Transparent })))
        }
        is ColorMode.Gradient -> {
            Spacer(
                dot.background(
                    Brush.linearGradient(
                        listOf(
                            IrcFormatting.color(color.from) ?: Color.Transparent,
                            IrcFormatting.color(color.to) ?: Color.Transparent,
                        ),
                    ),
                ),
            )
        }
        is ColorMode.WordCycle -> {
            if (color.colors.isEmpty()) {
                Spacer(dot.border(1.dp, c.textSecondary, Corners.capsule))
            } else {
                Spacer(dot.background(Brush.linearGradient(color.colors.map { IrcFormatting.color(it) ?: Color.Transparent })))
            }
        }
    }
}

// endregion

// region Search

@Composable
private fun SearchResultsCard(draft: ComposeStyleDraft) {
    val c = LocalFiberIrcColors.current
    val hits = draft.searchHits
    if (hits.isEmpty()) {
        Column(
            Modifier.fillMaxWidth().padding(top = Grid.section),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("No Results", style = MaterialTheme.typography.titleMedium)
            Text(
                "No styles match “${draft.searchQuery}”.",
                color = c.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        return
    }
    Column(
        Modifier.fillMaxWidth().padding(top = Grid.margin).clip(Corners.card).background(c.groupedCell).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
    ) {
        Text(
            "RESULTS",
            color = c.sectionText,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        Column {
            val shown = hits.take(ComposeStyleDraft.SEARCH_SHOWN)
            shown.forEachIndexed { i, hit ->
                if (i > 0) {
                    Separator()
                }
                SearchRow(draft, hit)
            }
        }
        if (hits.size > ComposeStyleDraft.SEARCH_SHOWN) {
            Text(
                "+${hits.size - ComposeStyleDraft.SEARCH_SHOWN} more — keep typing",
                color = c.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SearchRow(draft: ComposeStyleDraft, hit: SearchTarget) {
    val c = LocalFiberIrcColors.current
    val reason = draft.lockReason(hit)
    val locked = reason != null
    Row(
        Modifier.fillMaxWidth().alpha(if (locked) 0.45f else 1f)
            .clickable(role = Role.Button, enabled = !locked) { draft.pick(hit) }
            .semantics { contentDescription = "${hit.group} ${hit.label}" }
            .testTag("styleSearchHit")
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            hit.group,
            color = c.textSecondary,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.width(72.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(hit.label, style = MaterialTheme.typography.bodyLarge)
            if (reason != null) {
                Text(reason, color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.width(Grid.gutter))
        Icon(tabIcon(hit.tab, false), contentDescription = null, tint = c.textTertiary, modifier = Modifier.size(18.dp))
    }
}

// endregion
