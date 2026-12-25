package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.BrowserCommands
import com.kevinpostal.fiberirc.data.voice.VoiceBrowserState
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceVideoSource
import com.kevinpostal.fiberirc.data.voice.browserPagePixels
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.serialization.json.JsonObject
import livekit.org.webrtc.VideoSink

/** The narrowest tile that still has room for the controls; a filmstrip tile only shows the picture. */
private val BROWSER_CONTROLS_MIN_WIDTH = 280.dp

/**
 * What the hidden type field holds while it waits: one zero-width space. A soft keyboard reports Backspace only
 * as a deletion, so the field must never be empty for the page to get the key.
 */
private const val TYPE_REST = "\u200B"

/**
 * The server browser's picture (`VoiceBrowserTileView`): the screen share of the browser's bot, labelled with who
 * started it. Whoever may steer it drives the page by touch (tap, long press for the right button, a one-finger
 * drag to scroll) and gets Back, Forward, Reload, a keyboard and Stop underneath. A new address goes through the
 * room's "Share link". Without a [browser] (a stopped one whose bot is still being removed) it is only the
 * picture: the bot is never named or opened like a person.
 */
@Composable
internal fun VoiceBrowserTile(owner: VoiceRoomOwner, sessionId: String, browser: VoiceBrowserState?, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    val shape = RoundedCornerShape(12.dp)
    val label = browser?.let { stringResource(R.string.voice_browser_tile, it.starterUsername) }.orEmpty()
    val voice by owner.state.collectAsState()
    // The renderer reports no size, so the tile reads the picture's shape from its frames: from the track the bot
    // publishes now, looked up again when the owner reports another one (the bot shares again after a restart).
    val published = voice.videoTracks.firstOrNull { it.sessionId == sessionId && it.source == VoiceVideoSource.SCREEN }?.track
    val track = remember(sessionId, voice.session?.id, published) { owner.videoTrackFor(sessionId, VoiceVideoSource.SCREEN) }
    var picture by remember(track) { mutableStateOf(IntSize.Zero) }
    DisposableEffect(track) {
        val sink = VideoSink { frame ->
            val size = IntSize(frame.rotatedWidth, frame.rotatedHeight)
            if (size != picture) picture = size
        }
        track?.addRenderer(sink)
        onDispose { track?.let { runCatching { it.removeRenderer(sink) } } }
    }
    val sized = picture.width > 0 && picture.height > 0
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clip(shape)
            .background(c.inputArea)
            .testTag("voiceTile.$sessionId.screen")
            .then(if (browser != null) Modifier.semantics { contentDescription = label } else Modifier),
    ) {
        val steering = browser != null && browser.canControl && browser.running && maxWidth >= BROWSER_CONTROLS_MIN_WIDTH
        val send: (JsonObject) -> Unit = owner::queueBrowser
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                // Exactly the picture's shape, so a touch maps straight onto the page and the bars beside it send nothing.
                Box(
                    (if (sized) Modifier.aspectRatio(picture.width.toFloat() / picture.height) else Modifier.fillMaxSize())
                        .then(if (steering && sized) Modifier.browserTouch(send) else Modifier),
                ) {
                    LiveKitVideoRenderer(owner, sessionId, VoiceVideoSource.SCREEN, mirror = false)
                }
                if (!steering && browser != null) BrowserLabel(label, Modifier.align(Alignment.BottomStart).padding(6.dp))
            }
            if (steering) BrowserBar(label, send, onStop = { owner.perform { owner.stopBrowser() } })
        }
    }
}

/** Tap, long press and one-finger drag over the picture, as `click` and `scroll` commands. */
private fun Modifier.browserTouch(send: (JsonObject) -> Unit): Modifier = this
    .pointerInput(Unit) {
        detectTapGestures(
            onTap = { send(BrowserCommands.click(it.x / size.width, it.y / size.height, right = false)) },
            onLongPress = { send(BrowserCommands.click(it.x / size.width, it.y / size.height, right = true)) },
        )
    }
    .pointerInput(Unit) {
        // What a drag leaves over after whole page pixels went out.
        var rest = Offset.Zero
        detectDragGestures(onDragStart = { rest = Offset.Zero }) { change, amount ->
            change.consume()
            // The page moves with the finger: it scrolls by minus the drag.
            val wanted = rest - Offset(browserPagePixels(amount.x, size.width), browserPagePixels(amount.y, size.width))
            val dx = wanted.x.toInt()
            val dy = wanted.y.toInt()
            rest = wanted - Offset(dx.toFloat(), dy.toFloat())
            if (dx != 0 || dy != 0) {
                send(BrowserCommands.scroll(change.position.x / size.width, change.position.y / size.height, dx, dy))
            }
        }
    }

@Composable
private fun BrowserLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(Corners.field).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 4.dp),
    )
}

/** The label, then Back, Forward, Reload, the keyboard and Stop. The keyboard types into a field nobody sees. */
@Composable
private fun BrowserBar(label: String, send: (JsonObject) -> Unit, onStop: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val typeLabel = stringResource(R.string.voice_browser_type)
    val resting = remember { TextFieldValue(TYPE_REST, TextRange(TYPE_REST.length)) }
    var typed by remember { mutableStateOf(resting) }
    Row(Modifier.fillMaxWidth().height(Grid.tapTarget).padding(start = Grid.gutter), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            color = c.textSecondary,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        BasicTextField(
            value = typed,
            onValueChange = { next ->
                val text = next.text.replace(TYPE_REST, "")
                // Every change goes out at once and the field goes back to rest; an emptied field was Backspace.
                if (text.isNotEmpty()) BrowserCommands.text(text)?.let(send)
                else if (next.text.isEmpty()) send(BrowserCommands.key("Backspace"))
                typed = resting
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions { send(BrowserCommands.key("Enter")) },
            modifier = Modifier.size(1.dp).alpha(0f).focusRequester(focus).testTag("voiceBrowserType")
                .semantics { contentDescription = typeLabel },
        )
        BarButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.voice_browser_back), "voiceBrowserBack") { send(BrowserCommands.back) }
        BarButton(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.voice_browser_forward), "voiceBrowserForward") { send(BrowserCommands.forward) }
        BarButton(Icons.Filled.Refresh, stringResource(R.string.voice_browser_reload), "voiceBrowserReload") { send(BrowserCommands.reload) }
        BarButton(Icons.Filled.Keyboard, typeLabel, "voiceBrowserKeyboard") {
            focus.requestFocus()
            keyboard?.show()
        }
        BarButton(Icons.Filled.Close, stringResource(R.string.voice_browser_stop), "voiceBrowserStop", onStop)
    }
}

@Composable
private fun BarButton(icon: ImageVector, description: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(Grid.tapTarget).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = LocalFiberIrcColors.current.link, modifier = Modifier.size(22.dp))
    }
}
