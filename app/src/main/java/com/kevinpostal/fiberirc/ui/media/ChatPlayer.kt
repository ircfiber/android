package com.kevinpostal.fiberirc.ui.media

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.irc.MediaItem
import com.kevinpostal.fiberirc.data.irc.MediaLinks
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.roundToInt

internal class Playing(val item: MediaItem.YouTube, val row: String, val channel: String, val go: () -> Unit)
internal enum class Placement { Inline, Floating, Mini }
internal class ChatPlayer {
    var current by mutableStateOf<Playing?>(null)
    var placement by mutableStateOf(Placement.Inline)
    var anchor by mutableStateOf<Rect?>(null)
    var composerVisible by mutableStateOf(false)
    val played = linkedSetOf<String>()
    fun start(video: Playing) {
        current = video
        placement = Placement.Inline
        anchor = null
        if (played.size >= 500) played.remove(played.first())
        played.add(video.row)
    }
}

internal val LocalPlayer = staticCompositionLocalOf<ChatPlayer?> { null }

@Composable
internal fun VideoCard(video: Playing, autoplay: Boolean, created: Long, thumbnail: @Composable (() -> Unit) -> Unit) {
    val player = LocalPlayer.current ?: return
    val active = player.current?.row == video.row
    LaunchedEffect(video.row) {
        if (autoplay && player.current == null && video.row !in player.played && System.currentTimeMillis() - created in 0..60_000L) player.start(video)
    }
    if (active && player.placement == Placement.Inline) {
        Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9f).onGloballyPositioned {
            val pos = it.positionInRoot()
            player.anchor = Rect(pos.x, pos.y, pos.x + it.size.width, pos.y + it.size.height)
        })
        DisposableEffect(video.row) {
            onDispose {
                if (player.current?.row == video.row && player.placement == Placement.Inline) player.placement = Placement.Floating
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { player.placement = Placement.Floating }) { Text("Pop out video") }
            TextButton(onClick = { player.placement = Placement.Mini }) { Text("Minimize video") }
            TextButton(onClick = { player.current = null }) { Text("Close video") }
        }
    } else {
        val play: () -> Unit = { if (active) player.placement = Placement.Inline else player.start(video) }
        thumbnail(play)
        TextButton(onClick = play) { Text(if (active) "Bring back here" else "Play video") }
    }
}

@Composable
internal fun PlaybackChip() {
    val player = LocalPlayer.current ?: return
    DisposableEffect(player) {
        player.composerVisible = true
        onDispose { player.composerVisible = false }
    }
    val video = player.current ?: return
    if (player.placement == Placement.Mini) Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { player.placement = Placement.Floating }) { Text("Restore video") }
        TextButton(onClick = video.go) { Text("Go to ${video.channel}") }
        TextButton(onClick = { player.current = null }) { Text("Stop") }
    }
}

/** The same WebView stays mounted when docking or changing chats, preserving playback, pause and volume. */
@Composable
internal fun PlayerOverlay(player: ChatPlayer) {
    val video = player.current ?: return
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("video-dock", 0) }
    val density = LocalDensity.current.density
    val c = LocalFiberIrcColors.current
    var width by remember { mutableFloatStateOf(prefs.getFloat("width", 300f)) }
    var x by remember { mutableFloatStateOf(prefs.getFloat("x", 12f)) }
    var y by remember { mutableFloatStateOf(prefs.getFloat("y", 90f)) }
    fun save() { prefs.edit().putFloat("width", width).putFloat("x", x).putFloat("y", y).apply() }
    fun reset() { width = 300f; x = 12f; y = 90f; save() }
    val floating = player.placement == Placement.Floating
    val mini = player.placement == Placement.Mini
    val anchor = if (player.placement == Placement.Inline) player.anchor else null
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = maxWidth.value
        val maxH = maxHeight.value
        val w = if (mini) minOf(330f, maxW) else if (floating) width.coerceIn(minOf(maxW, 200f), maxW)
            else (anchor?.width ?: 1f) / density
        val h = if (mini) 0f else w * 9 / 16
        val left = anchor?.left ?: if (mini) 0f else x.coerceIn(0f, (maxW - w).coerceAtLeast(0f)) * density
        val top = anchor?.top ?: if (mini) (maxHeight.value - 165f).coerceAtLeast(0f) * density
            else y.coerceIn(0f, (maxHeight.value - h - 96).coerceAtLeast(0f)) * density
        Column(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.width(w.dp).background(c.panel)) {
            if (floating) Row(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures(onDoubleTap = { reset() }) }
                .pointerInput(maxW, maxH) { detectDragGestures(onDragEnd = ::save) { change, delta ->
                    change.consume()
                    x = (x + delta.x / density).coerceIn(0f, (maxW - width).coerceAtLeast(0f))
                    y = (y + delta.y / density).coerceIn(0f, (maxH - width * 9 / 16 - 96).coerceAtLeast(0f))
                } }) {
                Text("Move · ${video.channel}", Modifier.weight(1f).padding(Grid.gutter), color = c.heading, maxLines = 1)
                Text("Resize", Modifier.padding(Grid.gutter).pointerInput(maxW) {
                    detectDragGestures(onDragEnd = ::save) { change, delta ->
                        change.consume(); width = (width + delta.x / density).coerceIn(minOf(200f, maxW), maxW)
                    }
                }.onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown || it.key !in listOf(Key.DirectionLeft, Key.DirectionRight)) false
                    else { width = (width + if (it.key == Key.DirectionLeft) -16 else 16).coerceIn(minOf(200f, maxW), maxW); save(); true }
                }.focusable(), color = c.link)
            }
            key(video.row) {
                val start = remember(video.row) { MediaLinks.youtubeLink(video.item.url)?.second ?: 0 }
                val url = "https://www.youtube.com/embed/${video.item.id}?autoplay=1&mute=1&playsinline=1&start=$start"
                ProviderFrame(url, Modifier.width(w.dp).height(h.dp))
            }
            if (floating || mini && !player.composerVisible) Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (mini) TextButton(onClick = { player.placement = Placement.Floating }) { Text("Restore video") }
                TextButton(onClick = video.go) { Text("Go to ${video.channel}") }
                if (floating) TextButton(onClick = { player.placement = Placement.Mini }) { Text("Minimize") }
                TextButton(onClick = { player.current = null }) { Text(if (mini) "Stop" else "Close") }
                if (floating) TextButton(onClick = ::reset) { Text("Reset") }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderFrame(url: String, modifier: Modifier) {
    key(url) {
        AndroidView(factory = { ctx -> WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.apply {
                javaScriptEnabled = true; mediaPlaybackRequiresUserGesture = false; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    if (request.hasGesture() && request.url.scheme == "https") LinkOpener.openExternally(ctx, request.url.toString())
                    return true
                }
            }
            loadUrl(url, mapOf("Referer" to "https://ircfiber.com/"))
        } }, modifier = modifier, onRelease = { it.destroy() })
    }
}
