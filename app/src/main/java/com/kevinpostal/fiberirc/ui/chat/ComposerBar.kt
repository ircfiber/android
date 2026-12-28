package com.kevinpostal.fiberirc.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.data.irc.ComposeStyle
import com.kevinpostal.fiberirc.data.irc.ComposeStylePipeline
import com.kevinpostal.fiberirc.ui.components.LinearProgressIndicator
import com.kevinpostal.fiberirc.ui.components.buttonShape
import com.kevinpostal.fiberirc.ui.components.classicBevel
import com.kevinpostal.fiberirc.ui.components.glass
import com.kevinpostal.fiberirc.ui.components.inputFrame
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The send pipeline's pure part (`BufferViewController.send` + `IRCClient.sendInput`'s line split): the field's plain
 * text, `ComposeStylePipeline` applied when a style is active (never for a command — `/join` must never come out
 * FIGlet'd), `:emoji:` codes converted, then one line per non-empty newline-separated segment.
 */
object ComposerSend {
    /** Swift `Character.isNewline` separators (`split(whereSeparator: \.isNewline)`), CRLF as one. */
    private val newline = Regex("\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]")

    fun isMultiline(text: String): Boolean = newline.containsMatchIn(text)

    fun hasCommandLine(text: String): Boolean = newline.splitToSequence(text).any(::isCommand)

    /** A slash command (`//text` is text with its first `/` dropped by the client). */
    fun isCommand(plain: String): Boolean = plain.startsWith("/") && !plain.startsWith("//")

    fun styleable(plain: String) = !isCommand(plain) || plain.startsWith("/me ", ignoreCase = true)

    /** The text to send for [plain], or "" when nothing should be sent. */
    fun outgoingText(plain: String, style: ComposeStyle, convertEmoji: Boolean): String {
        if (plain.isEmpty()) return ""
        var text = when {
            !style.isActive() -> plain
            plain.startsWith("/me ", ignoreCase = true) -> {
                val body = ComposeStylePipeline.render(plain.drop(4), style, wrapLongLines = false)
                return lines(body).joinToString("\n") { "/me $it" }
            }
            !isCommand(plain) -> {
                val literal = if ("//" in plain) lines(plain).joinToString("\n") { it.removePrefix("/") } else plain
                val rendered = ComposeStylePipeline.render(literal, style, wrapLongLines = false)
                // A banner row beginning with a slash must never be parsed as a command.
                if ('/' in rendered) lines(rendered).joinToString("\n") { if (it.startsWith('/')) "/$it" else it }
                else rendered
            }
            else -> plain
        }
        if (text.isEmpty()) return ""
        if (convertEmoji && !text.startsWith("/")) text = EmojiCodes.replaceColons(text)
        return text
    }

    /** `IRCClient.sendInput`'s split: one entry per non-empty line. */
    fun lines(text: String): List<String> = text.split(newline).filter { it.isNotEmpty() }

    /** [outgoingText] split into [lines]. */
    fun outgoingLines(plain: String, style: ComposeStyle, convertEmoji: Boolean): List<String> =
        lines(outgoingText(plain, style, convertEmoji))
}

/** Double-tap reply (`ComposerView.insertReply`): `"nick: "` into an empty field, else `" nick"` at its end. */
fun insertReply(value: TextFieldValue, nick: String): TextFieldValue {
    val text = if (value.text.isEmpty()) "$nick: " else value.text + " " + nick
    return TextFieldValue(text, TextRange(text.length))
}

/** Mention (`ComposerView.insertMention`): `"nick: "` into an empty field, else `"nick "` in place of the selection. */
fun insertMention(value: TextFieldValue, nick: String): TextFieldValue {
    if (value.text.isEmpty()) return TextFieldValue("$nick: ", TextRange(nick.length + 2))
    val start = value.selection.min
    val insertion = "$nick "
    return TextFieldValue(value.text.replaceRange(start, value.selection.max, insertion), TextRange(start + insertion.length))
}

/** [value] with a newline in place of its selection (Shift+Return). */
fun insertNewline(value: TextFieldValue): TextFieldValue {
    val start = value.selection.min
    val text = value.text.replaceRange(start, value.selection.max, "\n")
    return TextFieldValue(text, TextRange(start + 1))
}

/**
 * Whether [new] is [old] with exactly a `"\n"` typed over its selection: a soft keyboard's Return, which sends
 * (`shouldChangeTextIn` with replacement text `"\n"`). Pasted text keeps its newlines.
 */
fun isReturnInsertion(old: TextFieldValue, new: TextFieldValue): Boolean {
    val start = old.selection.min
    if (new.text.length != old.text.length - old.selection.length + 1) return false
    return new.selection == TextRange(start + 1) &&
        new.text == old.text.replaceRange(start, old.selection.max, "\n")
}

/**
 * Hardware Ctrl/⌘+B/I/U: [style] with bold/italic/underline flipped for the whole message (Style Studio styles the
 * entire outgoing message, so there's no selection to apply it to). Null for any other key.
 */
fun composeStyleShortcut(key: Key, style: ComposeStyle): ComposeStyle? = when (key) {
    Key.B -> style.copy(bold = !style.bold)
    Key.I -> style.copy(italic = !style.italic)
    Key.U -> style.copy(underline = !style.underline)
    else -> null
}

/** The message a thread's composer answers: its author and a one-line excerpt (iOS `ReplyBar`). */
data class ReplyTarget(val nick: String, val excerpt: String)

/**
 * iOS's composer (`ComposerView.swift`): one floating glass capsule holding the upload button, a divider, a growing
 * message field (one control tall, up to five lines, then it scrolls), the encryption lock, the "Aa" style button, the
 * gear, which stays while typing, and Send once there is text. The completion chips, the "is typing" chip, a thread's
 * "Replying to" bar and the encryption line stack above it. The field is plain text; whole-message styling is [style],
 * applied at send time. Words the system spell checker flags get a wavy underline, and its suggestions join the text
 * toolbar ([ComposerSpelling]).
 *
 * Sending (Return, the keyboard's Send action, hardware Enter, or the Send button) with text in the field:
 * [interceptSend] gets both the plain and rendered text (`/paste`, the snippet offer, `/list` — return true to take over; the
 * screen then clears the field itself); otherwise the field is cleared, [onSend] is called once per outgoing line
 * (see [ComposerSend]), then [afterSend] with the plain text and whether [style] was applied (so the screen can apply
 * "Clear Formatting After Sending", scroll to bottom, donate the shortcut). Shift+Enter inserts a newline.
 *
 * Hardware Tab calls [onTabCycle] when there's a word to complete; a tapped chip calls [onPickSuggestion] (default:
 * the chip's text over its range). Ctrl/⌘+B/I/U call [onStyleChange] with the toggled style. Wire completion
 * through [ComposerCompletion]. The bar draws no system-bar/IME insets; the screen pads for them.
 */
@Composable
fun ComposerBar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onSend: (String) -> Unit,
    style: ComposeStyle,
    suggestions: List<CompletionSuggestion>,
    onTabCycle: () -> Unit,
    onGearClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    selectedSuggestion: Int? = null,
    onPickSuggestion: (CompletionSuggestion) -> Unit = { onValueChange(applyCompletion(value, it.replaceRange, it.insertText)) },
    showSuggestions: Boolean = true,
    privateInput: Boolean = false,
    onInputFocusChange: (Boolean) -> Unit = {},
    onStyleChange: ((ComposeStyle) -> Unit)? = null,
    onStyleClick: (() -> Unit)? = null,
    onUploadClick: (() -> Unit)? = null,
    /** Anchored at the upload button. */
    uploadMenu: @Composable () -> Unit = {},
    /** Anchored at the gear. */
    gearMenu: @Composable () -> Unit = {},
    /** Shown in place of the text: an upload's progress. */
    fieldOverlay: (@Composable () -> Unit)? = null,
    typingText: String = "",
    replyTarget: ReplyTarget? = null,
    onCancelReply: (() -> Unit)? = null,
    onJumpToReply: (() -> Unit)? = null,
    onReverseTab: (() -> Unit)? = null,
    onEscape: () -> Boolean = { false },
    onHistory: (backwards: Boolean, edit: Boolean) -> Boolean = { _, _ -> false },
    convertEmoji: Boolean = true,
    autoCapitalization: Boolean = true,
    chatFontScale: Double = 1.0,
    interceptSend: (plain: String, rendered: String) -> Boolean = { _, _ -> false },
    afterSend: (plain: String, wasStyled: Boolean) -> Unit = { _, _ -> },
    /** The buffer's encryption lock control, after the field (encrypted networks only). */
    lockControl: (@Composable () -> Unit)? = null,
    /** The encryption state line above the capsule (encrypting buffers only). */
    encryptionBanner: (@Composable () -> Unit)? = null,
) {
    val c = LocalFiberIrcColors.current
    val hasText = value.text.isNotEmpty()

    fun send() {
        val plain = value.text
        if (plain.isBlank() || value.composition != null) return
        val text = ComposerSend.outgoingText(plain, style, convertEmoji)
        if (text.isEmpty()) return
        if (interceptSend(plain, text)) return
        onValueChange(TextFieldValue())
        ComposerSend.lines(text).forEach(onSend)
        afterSend(plain, ComposerSend.styleable(plain) && style.isActive())
    }

    // Theme.chatFont: 15pt body, scaled by the device's chat text size and rounded.
    val fontSize = (15 * chatFontScale).roundToInt().sp
    val lineHeight = (15 * chatFontScale * 1.2).roundToInt().sp
    val textStyle = TextStyle(color = c.heading, fontSize = fontSize, lineHeight = lineHeight)
    val inset = with(LocalDensity.current) {
        max(Grid.unit.value, floor((Grid.tapTarget.toPx() - lineHeight.toPx()) / 2 / density)).dp
    }
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val fieldScroll = rememberScrollState()
    val caretInView = remember { BringIntoViewRequester() }
    // System spelling providers receive the full text, not just words that end up underlined.
    val privateText = privateInput || ComposerSend.hasCommandLine(value.text)
    val spelling = rememberComposerSpellChecker(if (privateText) "" else value.text, enabled = fieldOverlay == null && !privateText)
    val misspelled = ComposerSpelling.current(spelling.checked, value.text, spelling.misses)
    val underlined = ComposerSpelling.visible(misspelled, value, focused)
    val maxFieldHeight = with(LocalDensity.current) { lineHeight.toDp() } * 5
    LaunchedEffect(value.selection, layout, focused) {
        val l = layout ?: return@LaunchedEffect
        if (focused) caretInView.bringIntoView(l.getCursorRect(value.selection.end.coerceIn(0, l.layoutInput.text.length)))
    }

    Column(modifier.fillMaxWidth().background(c.inputArea).padding(bottom = Grid.gutter)) {
        com.kevinpostal.fiberirc.ui.media.PlaybackChip()
        if (showSuggestions && suggestions.isNotEmpty()) {
            CompletionStrip(suggestions, selectedSuggestion, onPickSuggestion, TextStyle(fontSize = 15.sp))
        }
        if (typingText.isNotEmpty()) TypingChip(typingText, Modifier.padding(start = Grid.section, end = Grid.section, top = Grid.unit))
        replyTarget?.let { ReplyBar(it, Modifier.padding(start = Grid.section, end = Grid.section, top = Grid.unit), onCancelReply, onJumpToReply) }
        encryptionBanner?.invoke()
        Row(
            Modifier
                .padding(start = Grid.margin, end = Grid.margin, top = Grid.gutter)
                .fillMaxWidth()
                .inputFrame(c, focused, overGlass = true)
                .testTag("composerBar")
                .padding(start = if (onUploadClick != null) Grid.unit else Grid.margin, end = Grid.unit),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (onUploadClick != null) {
                Box {
                    ControlButton("Upload", "uploadButton", onUploadClick) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = c.heading, modifier = Modifier.size(26.dp))
                    }
                    uploadMenu()
                }
                Box(Modifier.height(Grid.tapTarget).padding(end = Grid.gutter), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(1.dp, 20.dp).background(c.textTertiary.copy(alpha = 0.4f)))
                }
            }
            Box(Modifier.weight(1f).heightIn(min = Grid.tapTarget).padding(end = Grid.unit), contentAlignment = Alignment.CenterStart) {
                BasicTextField(
                    value = value,
                    onValueChange = { new -> if (isReturnInsertion(value, new)) send() else onValueChange(new) },
                    enabled = fieldOverlay == null,
                    textStyle = textStyle,
                    cursorBrush = SolidColor(c.focus),
                    minLines = 1,
                    keyboardOptions = KeyboardOptions(
                        capitalization = if (autoCapitalization) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
                        keyboardType = if (privateInput) KeyboardType.Password else KeyboardType.Text,
                        autoCorrectEnabled = !privateText,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    onTextLayout = { layout = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (fieldOverlay == null) 1f else 0f)
                        .padding(vertical = inset)
                        .heightIn(max = maxFieldHeight)
                        .verticalScroll(fieldScroll)
                        // Inside the scroll, whose focus group never counts as focused itself.
                        .onFocusChanged {
                            focused = it.isFocused
                            onInputFocusChange(it.isFocused)
                        }
                        .bringIntoViewRequester(caretInView)
                        .drawWithContent {
                            drawContent()
                            layout?.takeIf { it.layoutInput.text.text == value.text }?.let { drawMisspellings(it, underlined, c.error) }
                        }
                        .appendTextContextMenuComponents {
                            // The checker's state is read here, so an answer arriving while the toolbar is up refreshes it.
                            val miss = ComposerSpelling.at(ComposerSpelling.current(spelling.checked, value.text, spelling.misses), value.selection)
                                ?: return@appendTextContextMenuComponents
                            if (miss.suggestions.isEmpty()) return@appendTextContextMenuComponents
                            separator()
                            miss.suggestions.take(3).forEach { s ->
                                item(key = SpellingSuggestion(s), label = s) {
                                    onValueChange(ComposerSpelling.replace(value, miss, s))
                                    close()
                                }
                            }
                        }
                        .testTag("messageInput")
                        .semantics { contentDescription = placeholder }
                        .onPreviewKeyEvent { e ->
                            when (e.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    if (e.type == KeyEventType.KeyDown) {
                                        if (e.isShiftPressed) onValueChange(insertNewline(value)) else send()
                                    }
                                    true
                                }
                                Key.Escape -> e.type == KeyEventType.KeyDown && value.composition == null && onEscape()
                                Key.DirectionUp, Key.DirectionDown -> e.type == KeyEventType.KeyDown && value.composition == null &&
                                    !e.isAltPressed && !e.isShiftPressed && onHistory(e.key == Key.DirectionUp, e.isCtrlPressed || e.isMetaPressed)
                                Key.Tab -> {
                                    if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed || value.composition != null ||
                                        !value.selection.collapsed) return@onPreviewKeyEvent false
                                    val cycle = if (e.isShiftPressed) onReverseTab ?: return@onPreviewKeyEvent false else onTabCycle
                                    if (e.type == KeyEventType.KeyDown) cycle()
                                    true
                                }
                                else -> {
                                    if (onStyleChange == null || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    if (!(e.isCtrlPressed || e.isMetaPressed) || e.isAltPressed || e.isShiftPressed) {
                                        return@onPreviewKeyEvent false
                                    }
                                    val toggled = composeStyleShortcut(e.key, style) ?: return@onPreviewKeyEvent false
                                    onStyleChange(toggled)
                                    true
                                }
                            }
                        },
                    decorationBox = { inner ->
                        Box {
                            if (!hasText) {
                                Text(
                                    placeholder,
                                    style = textStyle.copy(color = c.textTertiary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                fieldOverlay?.invoke()
            }
            lockControl?.invoke()
            if (onStyleClick != null) {
                ControlButton("Text style", "composerStyleButton", onStyleClick) {
                    val active = style.isActive()
                    Box(
                        if (active) Modifier.size(32.dp).background(c.accent, c.buttonShape) else Modifier,
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Aa", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (active) c.onAccent else c.heading)
                    }
                }
            }
            Box {
                ControlButton("Menu", "bufferGearButton", onGearClick) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, tint = c.heading, modifier = Modifier.size(24.dp))
                }
                gearMenu()
            }
            AnimatedVisibility(
                hasText,
                enter = expandHorizontally(tween(150)) + fadeIn(tween(150)),
                exit = shrinkHorizontally(tween(150)) + fadeOut(tween(150)),
            ) {
                ControlButton("Send", "sendButton", ::send) {
                    Box(Modifier.size(32.dp).background(c.accent, c.buttonShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** A button of the capsule: `Grid.control` wide and as tall as one line of it. */
@Composable
internal fun ControlButton(label: String, tag: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    val c = LocalFiberIrcColors.current
    Box(
        Modifier
            .size(Grid.control, Grid.tapTarget)
            .clip(c.buttonShape)
            .classicBevel(c)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The "is typing" chip above the capsule (iOS `TypingChip`): three dots bouncing 0.15 s apart, then the typers. */
@Composable
private fun TypingChip(text: String, modifier: Modifier) {
    val c = LocalFiberIrcColors.current
    val cycle = rememberInfiniteTransition(label = "typing")
    val clock by cycle.animateFloat(0f, 1f, infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "typing")
    Row(
        modifier.height(22.dp).glass(CircleShape, elevation = 4.dp).padding(horizontal = Grid.gutter),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(16.dp, 10.dp).drawBehind {
                val radius = 2.dp.toPx()
                for (i in 0..2) {
                    val rise = typingRise((clock - i * 0.125f + 1f) % 1f)
                    drawCircle(
                        c.textSecondary,
                        radius,
                        Offset(radius + i * 6.dp.toPx(), size.height / 2 + 1.dp.toPx() - rise * 3.dp.toPx()),
                        alpha = 0.35f + 0.65f * rise,
                    )
                }
            },
        )
        Text(
            text,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            color = c.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.testTag("typingLabel"),
        )
    }
}

/** How far a dot has risen at [phase] of its cycle: up over the first 0.3, down by 0.6, then still (web `typing-bounce`). */
private fun typingRise(phase: Float): Float = when {
    phase < 0.3f -> phase / 0.3f
    phase < 0.6f -> (0.6f - phase) / 0.3f
    else -> 0f
}

/** "Replying to nick: excerpt" above a thread's composer (iOS `ReplyBar`). Every send there answers it, so it has no ✕. */
@Composable
private fun ReplyBar(target: ReplyTarget, modifier: Modifier, cancel: (() -> Unit)?, jump: (() -> Unit)?) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier.height(28.dp).glass(RoundedCornerShape(12.dp), elevation = 4.dp).padding(end = Grid.margin).testTag("replyBar"),
        horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(2.dp, 20.dp).background(c.link))
        Text(
            buildAnnotatedString {
                append("Replying to ")
                withStyle(SpanStyle(color = c.heading, fontWeight = FontWeight.SemiBold)) { append(target.nick) }
                append(": ")
                append(target.excerpt)
            },
            modifier = Modifier.weight(1f).then(if (jump != null) Modifier.clickable(onClick = jump) else Modifier),
            style = MaterialTheme.typography.labelMedium,
            color = c.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (cancel != null) Text("Cancel reply", Modifier.clickable(onClick = cancel), color = c.link)
    }
}

/** An upload in place of the composer's text: "Uploading <name>…" over a bar (iOS `UploadProgressView`). */
@Composable
fun UploadProgressField(filename: String, progress: () -> Float) {
    val c = LocalFiberIrcColors.current
    Column(
        Modifier.fillMaxWidth().testTag("uploadProgress").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Grid.unit),
    ) {
        Text(
            "Uploading $filename…",
            style = MaterialTheme.typography.labelMedium,
            color = c.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
        LinearProgressIndicator(Modifier.fillMaxWidth(), progress)
    }
}

/**
 * IRCCloud's `NickCompletionView` (`CompletionStrip.swift`): a 36dp horizontal strip of chips above the composer. A
 * tap picks a chip; the hardware-Tab selection is the accent chip, scrolled into view.
 */
@Composable
private fun CompletionStrip(
    suggestions: List<CompletionSuggestion>,
    selected: Int?,
    onPick: (CompletionSuggestion) -> Unit,
    font: TextStyle,
) {
    val c = LocalFiberIrcColors.current
    val state = rememberLazyListState()
    LaunchedEffect(suggestions) { state.scrollToItem(0) }
    LaunchedEffect(selected) { selected?.let { if (it in suggestions.indices) state.scrollToItem(it) } }
    LazyRow(
        state = state,
        modifier = Modifier.fillMaxWidth().height(Grid.control).testTag("completionStrip"),
        contentPadding = PaddingValues(horizontal = Grid.margin),
        horizontalArrangement = Arrangement.spacedBy(Grid.unit),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(suggestions) { index, s ->
            val isSelected = index == selected
            Box(
                Modifier
                    .height(Grid.control - Grid.gutter)
                    .clip(if (c.classic) c.buttonShape else RoundedCornerShape(6.dp))
                    .background(if (isSelected) c.accent else c.inputPill)
                    .classicBevel(c)
                    .clickable(role = Role.Button) { onPick(s) }
                    .padding(horizontal = Grid.margin),
                contentAlignment = Alignment.Center,
            ) {
                Text(s.label, style = font, color = if (isSelected) c.onAccent else c.heading, maxLines = 1)
            }
        }
    }
}
