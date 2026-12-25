package com.kevinpostal.fiberirc.ui.voice

import android.annotation.SuppressLint
import android.content.Context
import android.os.Message
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceWatchState
import com.kevinpostal.fiberirc.data.voice.WATCH_TAKE_SCRIPT
import com.kevinpostal.fiberirc.data.voice.WatchPageEvent
import com.kevinpostal.fiberirc.data.voice.watchApplyScript
import com.kevinpostal.fiberirc.data.voice.watchElapsedMs
import com.kevinpostal.fiberirc.data.voice.watchPageEvents
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.delay

/** The smallest player YouTube allows; below it no player is mounted. */
private val WATCH_MIN_WIDTH = 356.dp
private val WATCH_MIN_HEIGHT = 200.dp
/** The web view profile only the player uses. */
private const val WATCH_PROFILE = "voice-watch"
/** How often the page is asked for its events, and how long it may take to report `ready`. */
private const val WATCH_POLL_MS = 250L
private const val WATCH_READY_TIMEOUT_MS = 10_000L

/**
 * The room's synced YouTube video (`VoiceWatchView`): the site's hosted player page in a web view, with the
 * starter's name and who steers it underneath. The page holds the YouTube embed and every sync rule; this tile
 * only hands it the room's state and passes on what it reports. The player exists only while this tile is on
 * screen and large enough, so nothing plays hidden. Nothing of ours lies over the player (YouTube's rules for
 * embeds forbid it): every text and button is in the bar below, and the player keeps 16:9 in what the bar leaves.
 */
@Composable
internal fun VoiceWatchTile(owner: VoiceRoomOwner, room: VoiceRoom, watch: VoiceWatchState, baseUrl: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by owner.state.collectAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var failed by remember(room.id, watch.id) { mutableStateOf(false) }
    var blocked by remember(room.id, watch.id) { mutableStateOf(false) }
    // Joining shows the room from a snapshot that arrived earlier, at a time nobody noted. Until the next one
    // arrives the video's position has no clock to count from, so nothing is handed to the page yet.
    val paired = state.watchArrivedAt != 0L
    val elapsedMs = { if (paired) watchElapsedMs(watch, SystemClock.elapsedRealtime() - state.watchArrivedAt) else 0L }
    val onYoutube = {
        val seconds = (watch.positionMs + elapsedMs()) / 1000
        LinkOpener.openExternally(context, "https://www.youtube.com/watch?v=${watch.videoId}&t=${seconds}s")
        Unit
    }
    // False where the screen leaves the player less than YouTube allows (a phone on its side): then the box stays
    // empty, too small for anything readable, and the bar offers the video on YouTube instead.
    var roomy by remember { mutableStateOf(true) }
    Layout(
        modifier = modifier.fillMaxSize().testTag("voiceWatch"),
        content = {
            // Its size changes with the bar's, which only recomposes this box: the web view inside is kept.
            BoxWithConstraints(Modifier.clip(Corners.field).background(Color.Black), contentAlignment = Alignment.Center) {
                val fits = maxWidth >= WATCH_MIN_WIDTH && maxHeight >= WATCH_MIN_HEIGHT
                SideEffect { roomy = fits }
                if (fits && failed) {
                    WatchUnavailable(onYoutube)
                } else if (fits && lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
                    key(room.id) {
                        WatchPlayer(
                            owner = owner,
                            page = "${baseUrl.trimEnd('/')}/watch-player.html",
                            watch = watch,
                            muted = state.deafened,
                            paired = paired,
                            elapsedMs = elapsedMs,
                            onReport = { playing, positionMs -> owner.perform { owner.reportWatch(watch.videoId, playing, positionMs) } },
                            onBlocked = { blocked = it },
                            onFailed = { failed = true },
                        )
                    }
                }
            }
            WatchBar(watch, blocked = blocked && !failed && roomy, onYoutube = onYoutube.takeIf { !roomy }, onStop = { owner.perform { owner.stopWatch() } })
        },
    ) { (playerBox, barRow), constraints ->
        // The bar first, at its own height; the player gets the largest 16:9 box in what is left, centred above it.
        val bar = barRow.measure(Constraints.fixedWidth(constraints.maxWidth))
        val left = (constraints.maxHeight - bar.height).coerceAtLeast(0)
        val wide = constraints.maxWidth * 9 / 16 <= left
        val player = playerBox.measure(
            if (wide) Constraints.fixed(constraints.maxWidth, constraints.maxWidth * 9 / 16) else Constraints.fixed(left * 16 / 9, left),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            val top = (constraints.maxHeight - player.height - bar.height).coerceAtLeast(0) / 2
            player.place((constraints.maxWidth - player.width) / 2, top)
            bar.place(0, top + player.height)
        }
    }
}

/**
 * The bar under the player: the label, then who steers the video (dimmed) or, while the device waits for a tap,
 * the hint to tap, then `Watch on YouTube` where the player has no room ([onYoutube]) and `Stop video` for
 * whoever controls it. Where one row is too narrow for all of it the texts take the first row and the buttons
 * the second, so no text is cut short while a full row can hold it.
 */
@Composable
private fun WatchBar(watch: VoiceWatchState, blocked: Boolean, onYoutube: (() -> Unit)?, onStop: () -> Unit) {
    val c = LocalFiberIrcColors.current
    Layout(
        modifier = Modifier.padding(horizontal = Grid.gutter),
        content = {
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.voice_watch_tile, watch.starterUsername),
                    color = c.textPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val note = when {
                    blocked -> stringResource(R.string.voice_watch_blocked)
                    !watch.canControl -> stringResource(R.string.voice_watch_following, watch.starterUsername)
                    else -> null
                }
                if (note != null) {
                    Text(
                        note,
                        color = c.textSecondary,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(if (blocked) "voiceWatchBlocked" else "voiceWatchFollowing"),
                    )
                }
            }
            if (onYoutube != null || watch.canControl) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onYoutube != null) {
                        TextButton(onClick = onYoutube, modifier = Modifier.testTag("voiceWatchOnYoutube")) {
                            Text(stringResource(R.string.voice_watch_on_youtube))
                        }
                    }
                    if (watch.canControl) {
                        TextButton(onClick = onStop, modifier = Modifier.testTag("voiceWatchStop")) {
                            Text(stringResource(R.string.voice_watch_stop))
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val gap = Grid.gutter.roundToPx()
        val button = measurables.getOrNull(1)?.measure(Constraints(maxWidth = constraints.maxWidth))
        val oneRow = button == null ||
            measurables[0].maxIntrinsicWidth(Constraints.Infinity) + gap + button.width <= constraints.maxWidth
        val beside = if (oneRow && button != null) gap + button.width else 0
        val texts = measurables[0].measure(Constraints.fixedWidth((constraints.maxWidth - beside).coerceAtLeast(0)))
        val first = maxOf(Grid.tapTarget.roundToPx(), texts.height, if (oneRow) button?.height ?: 0 else 0)
        layout(constraints.maxWidth, if (oneRow || button == null) first else first + button.height) {
            texts.place(0, (first - texts.height) / 2)
            button?.place(constraints.maxWidth - button.width, if (oneRow) (first - button.height) / 2 else first)
        }
    }
}

/** What stands in for the player when YouTube cannot play the video here, or the device has no web view. */
@Composable
private fun WatchUnavailable(onWatch: () -> Unit) {
    Column(Modifier.padding(Grid.margin), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(R.string.voice_watch_unavailable),
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("voiceWatchUnavailable"),
        )
        TextButton(onClick = onWatch, modifier = Modifier.testTag("voiceWatchOnYoutube")) {
            Text(stringResource(R.string.voice_watch_on_youtube))
        }
    }
}

/**
 * The web view on [page]. It asks the page for its events every 250 ms and calls `apply` once the page is ready
 * and [paired] (the snapshot holding [watch] has a known arrival time), and again whenever the video, its
 * controller or the deafen state changes. [onFailed] covers a device without a web view, a page that never gets
 * ready, a lost renderer, and YouTube refusing the video.
 */
@Composable
private fun WatchPlayer(
    owner: VoiceRoomOwner,
    page: String,
    watch: VoiceWatchState,
    muted: Boolean,
    paired: Boolean,
    elapsedMs: () -> Long,
    onReport: (playing: Boolean, positionMs: Long) -> Unit,
    onBlocked: (Boolean) -> Unit,
    onFailed: () -> Unit,
) {
    val context = LocalContext.current
    val report by rememberUpdatedState(onReport)
    val block by rememberUpdatedState(onBlocked)
    val fail by rememberUpdatedState(onFailed)
    val web = remember { runCatching { watchWebView(context, page) { fail() } }.getOrNull() }
    if (web == null) {
        LaunchedEffect(Unit) { fail() }
        return
    }
    // Per session: a new one closes the old room, which also lowers the flag.
    val session = owner.state.collectAsState().value.session?.id
    DisposableEffect(owner, session) {
        owner.watchPlayerMounted = true
        onDispose { owner.watchPlayerMounted = false }
    }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(web) {
        val loaded = SystemClock.elapsedRealtime()
        while (true) {
            delay(WATCH_POLL_MS)
            web.evaluateJavascript(WATCH_TAKE_SCRIPT) { answer ->
                for (event in watchPageEvents(answer)) when (event) {
                    WatchPageEvent.Ready -> ready = true
                    is WatchPageEvent.Report -> report(event.playing, event.positionMs)
                    is WatchPageEvent.Blocked -> block(event.blocked)
                    is WatchPageEvent.Error -> fail()
                }
            }
            if (!ready && SystemClock.elapsedRealtime() - loaded >= WATCH_READY_TIMEOUT_MS) {
                fail()
                break
            }
        }
    }
    LaunchedEffect(ready, paired, watch.id, watch.seq, watch.canControl, muted) {
        if (ready && paired) web.evaluateJavascript(watchApplyScript(watch, elapsedMs(), muted), null)
    }
    AndroidView(
        factory = { web },
        modifier = Modifier.fillMaxSize(),
        onRelease = {
            it.stopLoading()
            it.destroy()
            emptyWatchStore()
        },
    )
}

/**
 * A web view that stays on [page]: any other main-frame address is cancelled (a tapped http(s) link opens in the
 * system browser instead), new windows and permission requests are refused, and it reads no files. Media may
 * start without a tap, because the room's video starts when someone else shares it. Its store is the player's
 * own and is emptied before and after use ([emptyWatchStore]).
 */
@SuppressLint("SetJavaScriptEnabled")
private fun watchWebView(context: Context, page: String, onGone: () -> Unit): WebView = WebView(context).apply {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        emptyWatchStore()
        // Before anything else touches the view: a profile cannot be changed once the view was used.
        WebViewCompat.setProfile(this, WATCH_PROFILE)
    }
    // A web view lays its page out zero pixels tall while its own layout params say "wrap content", whatever size it
    // is given, and the page fills its height: without this the player is there, plays and cannot be seen.
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    setBackgroundColor(android.graphics.Color.BLACK)
    settings.javaScriptEnabled = true
    settings.mediaPlaybackRequiresUserGesture = false
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setSupportMultipleWindows(true)
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            if (url == page) return false
            if (request.hasGesture() && (request.url.scheme == "http" || request.url.scheme == "https")) {
                LinkOpener.openExternally(view.context, url)
            }
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }
    }
    webChromeClient = object : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean = false

        override fun onPermissionRequest(request: PermissionRequest) {
            request.deny()
        }
    }
    loadUrl(page)
}

/**
 * Android has no web view that keeps nothing, so the player gets a profile of its own whose cookies and storage
 * are deleted when a player is made (the app may have been killed with one open) and again when it is released:
 * what YouTube stores does not outlive the video. An installed web view too old for profiles puts the player in
 * the app's default store, shared with the app's other web views; that one is not emptied, so YouTube's cookies
 * stay there until the app's data is cleared.
 */
private fun emptyWatchStore() {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
    val profile = ProfileStore.getInstance().getOrCreateProfile(WATCH_PROFILE)
    profile.cookieManager.removeAllCookies(null)
    profile.cookieManager.flush()
    profile.webStorage.deleteAllData()
}
