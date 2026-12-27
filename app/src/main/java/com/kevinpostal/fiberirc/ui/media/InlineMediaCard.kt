package com.kevinpostal.fiberirc.ui.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import coil3.compose.AsyncImage
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.data.media.Snippet
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.data.irc.InlineMedia
import com.kevinpostal.fiberirc.data.irc.MediaItem
import com.kevinpostal.fiberirc.data.media.FiberImageLoader
import com.kevinpostal.fiberirc.data.media.MediaApi
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** What tapping an inline preview does (ports `BufferViewController.open(_ item:)`, `BufferViewController.swift:625-634`). */
sealed interface MediaTap {
    /** The full-screen viewer: [url] is the chat's link (shared, opened in the browser), [source] where bytes load from. */
    data class Viewer(val url: String, val source: String) : MediaTap

    /** [com.kevinpostal.fiberirc.data.irc.LinkOpener]: YouTube's watch page, a snippet's or file's page, or an image with Open Images in Browser. */
    data class Link(val url: String) : MediaTap
}

/** An image opens the viewer unless Open Images in Browser is on; everything else opens its link. */
fun mediaTap(item: MediaItem, imagesInBrowser: Boolean, siteBase: String = BuildConfig.API_BASE_URL): MediaTap {
    if (item is MediaItem.Image && !imagesInBrowser) {
        val source = InlineMedia.sourceUrl(item, siteBase)
        if (source != null) return MediaTap.Viewer(item.url, source)
    }
    return MediaTap.Link(item.url)
}

internal val Caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
private val trustedImages = listOf("imgur.com", "media.discordapp.net", "cdn.discordapp.com", "giphy.com", "tenor.com", "pbs.twimg.com")

/**
 * An inline preview under its message (ports `InlineMediaCell`, `ios/UI/Media/InlineMediaCell.swift:112-383`):
 * images and YouTube thumbnails in a box of at most `min(textWidth, 300dp)` × 200dp, aspect-fit, never enlarged,
 * with their caption below; the box reserves 200dp with a spinner until the image is in. A snippet shows its first
 * five lines in monospace; a file its icon and name (no network load). The caller places it at the text column on
 * the parent message's band; [onOpen] gets the tapped item (see [mediaTap]).
 *
 * Images load through Coil's singleton loader, which [FiberImageLoader.install] makes the cookie-carrying one.
 */
@Composable
internal fun InlineMediaCard(
    item: MediaItem,
    textWidth: Dp,
    media: MediaApi,
    onOpen: (MediaItem) -> Unit,
    onClose: () -> Unit,
    onGo: () -> Unit,
    rowKey: String,
    channel: String,
    postedAt: Long,
    autoplay: Boolean,
    inlineText: Boolean,
    modifier: Modifier = Modifier,
    siteBase: String = BuildConfig.API_BASE_URL,
    hideExternal: Boolean = false,
) {
    val player = LocalPlayer.current
    var revealed by remember(item.url) {
        val host = android.net.Uri.parse(item.url).host.orEmpty().lowercase()
        mutableStateOf(trustedImages.any { host == it || host.endsWith(".$it") })
    }
    Column(modifier.width(textWidth).padding(vertical = Grid.unit)) {
        if (!revealed && hideExternal && item is MediaItem.Image && !InlineMedia.isSite(item.url, siteBase)) {
            TextButton(onClick = { revealed = true }) { Text("Reveal image from ${android.net.Uri.parse(item.url).host.orEmpty()}") }
        } else when (item) {
            is MediaItem.File -> if (inlineText && Snippet.isText(item.name, "")) InlineSource(media, item, onOpen)
                else FileRow(item, textWidth, onOpen)
            is MediaItem.Paste -> InlineSource(media, item, onOpen)
            is MediaItem.Image -> ImagePreview(item, textWidth, siteBase, onOpen)
            is MediaItem.Klipy -> {
                var url by remember(item) { mutableStateOf<String?>(null) }
                LaunchedEffect(item) { url = media.library.klipy(item.slug).getOrNull() }
                url?.let { AsyncImage(it, "KLIPY GIF", Modifier.width(textWidth).height(180.dp).clickable { onOpen(item) }) }
            }
            is MediaItem.Post -> ProviderFrame(
                "https://platform.twitter.com/embed/Tweet.html?dnt=true&frame=false&id=${item.id}&origin=https%3A%2F%2Fircfiber.com",
                Modifier.width(textWidth).height(360.dp),
            )
            is MediaItem.YouTube -> VideoCard(Playing(item, rowKey, channel, onGo), autoplay, postedAt) { play ->
                ImagePreview(item, textWidth, siteBase) { play() }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { onOpen(item) }) { Text(when (item) {
                is MediaItem.Post -> "Open post"
                is MediaItem.Klipy -> "Open KLIPY"
                else -> "Open original"
            }) }
            TextButton(onClick = {
                if (player?.current?.row == rowKey) player.current = null
                onClose()
            }) { Text("Close Preview") }
        }
    }
}

@Composable
private fun FileRow(item: MediaItem.File, textWidth: Dp, onOpen: (MediaItem) -> Unit) {
    val c = LocalFiberIrcColors.current
    Row(
        Modifier
            .width(textWidth)
            .height(Grid.control)
            .clickable(role = Role.Button) { onOpen(item) }
            .semantics { contentDescription = "File: ${item.name}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Description, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Grid.gutter))
        Text(item.name, color = c.link, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

@Composable
private fun PreviewBox(width: Dp, height: Dp, onClick: () -> Unit, label: String, content: @Composable BoxScope.() -> Unit) {
    val c = LocalFiberIrcColors.current
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .size(width, height)
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun CaptionText(text: String?, width: Dp) {
    if (text == null) return
    Spacer(Modifier.height(Grid.unit))
    Text(
        text,
        style = Caption,
        color = LocalFiberIrcColors.current.link,
        maxLines = 1,
        overflow = TextOverflow.MiddleEllipsis,
        modifier = Modifier.width(width),
    )
}

@Composable
private fun ImagePreview(item: MediaItem, textWidth: Dp, siteBase: String, onOpen: (MediaItem) -> Unit) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val imageWidth = maxOf(1.dp, minOf(textWidth, InlineMedia.MAX_IMAGE_WIDTH.dp))
    val source = remember(item, siteBase) { InlineMedia.sourceUrl(item, siteBase) }
    val isYouTube = item is MediaItem.YouTube
    val caption = InlineMedia.caption(item, null)
    val label = if (isYouTube) "YouTube video" else "Image: ${caption.orEmpty()}"
    if (source == null) {
        PreviewBox(imageWidth, Grid.tapTarget, { onOpen(item) }, label) { Placeholder(isYouTube) }
        CaptionText(caption, textWidth)
        return
    }
    val maxPixel = FiberImageLoader.maxPixel(imageWidth.value, density)
    val request = remember(source, maxPixel) { FiberImageLoader.request(context, source, maxPixel) }
    val painter = rememberAsyncImagePainter(request)
    val state by painter.state.collectAsState()
    when (val s = state) {
        is AsyncImagePainter.State.Success -> {
            val image = s.result.image
            val (w, h) = InlineMedia.imageSize(image.width.toFloat(), image.height.toFloat(), imageWidth.value)
            PreviewBox(w.dp, h.dp, { onOpen(item) }, label) {
                Image(painter, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(w.dp, h.dp))
                if (isYouTube) {
                    Icon(
                        Icons.Filled.PlayCircle,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(44.dp).shadow(4.dp, RoundedCornerShape(50)),
                    )
                }
            }
        }
        is AsyncImagePainter.State.Error ->
            PreviewBox(imageWidth, Grid.tapTarget, { onOpen(item) }, label) { Placeholder(isYouTube) }
        else -> PreviewBox(imageWidth, InlineMedia.MAX_IMAGE_HEIGHT.dp, { onOpen(item) }, label) {
            CircularProgressIndicator(Modifier.size(20.dp), color = c.textTertiary)
        }
    }
    CaptionText(caption, textWidth)
}

@Composable
private fun Placeholder(isYouTube: Boolean) {
    Icon(
        if (isYouTube) Icons.Outlined.SmartDisplay else Icons.Outlined.Image,
        contentDescription = null,
        tint = LocalFiberIrcColors.current.textTertiary,
    )
}

