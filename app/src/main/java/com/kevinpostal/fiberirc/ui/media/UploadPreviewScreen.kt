package com.kevinpostal.fiberirc.ui.media

import android.content.Intent
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.media.*
import com.kevinpostal.fiberirc.ui.components.*
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream

internal data class MediaRoute(val id: String, val paste: Boolean, val preview: Boolean) {
    companion object {
        fun parse(text: String, site: String): MediaRoute? {
            val url = text.toHttpUrlOrNull() ?: return null
            val base = site.toHttpUrlOrNull() ?: return null
            if (url.scheme != base.scheme || url.host != base.host || url.port != base.port || url.encodedPath != "/" ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            val paste = url.queryParameter("/pastebin")
            val id = paste ?: url.queryParameter("/view") ?: return null
            if (!id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) return null
            return MediaRoute(id, paste != null, url.queryParameter("preview") == "1")
        }
    }
}

@Composable
internal fun LinkedViewer(media: MediaApi, route: MediaRoute, close: () -> Unit) {
    var item by remember(route) { mutableStateOf(if (route.paste) LibraryItem(route.id, "Text Snippet", "paste", "text") else null) }
    var error by remember(route) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(route, retry) {
        error = null
        if (!route.paste) media.library.file(route.id).onSuccess { item = it.item(media.siteBase) }
            .onFailure { error = "File unavailable: ${it.message}" }
    }
    val entry = item
    if (entry != null) UploadPreviewScreen(media, entry, close, preview = route.preview)
    else PageSheet(onDismiss = close) {
        Column(Modifier.fillMaxSize().background(LocalFiberIrcColors.current.groupedBackground)) {
            NavBar("File", leading = { NavCloseButton(close, label = "Close") })
            Text(error ?: "Loading…", Modifier.padding(Grid.margin))
            if (error != null) TextButton(onClick = { retry++ }) { Text("Retry") }
        }
    }
}

internal data class Source(val text: String, val syntax: String, val name: String, val editable: Boolean, val owner: Boolean)

internal suspend fun MediaApi.source(item: LibraryItem): Result<Source> = withContext(Dispatchers.IO) {
    attempt {
        if (item.paste) {
            val paste = library.paste(item.id).getOrThrow()
            val owner = library.owner(paste.userId)
            Source(paste.body, paste.syntax.ifBlank { Snippet.syntax(paste.name) }, paste.name.ifBlank { Snippet.DEFAULT_NAME }, owner, owner)
        } else {
            val summary = library.summary(item.id).getOrThrow()
            val body = if (summary.editable) {
                val output = ByteArrayOutputStream()
                library.download(checkNotNull(item.url), output).getOrThrow()
                output.toByteArray().decodeToString(throwOnInvalidSequence = true)
            } else summary.excerpt
            Source(body, Snippet.syntax(item.name), item.name, summary.editable, true)
        }
    }
}

@Composable
internal fun UploadPreviewScreen(media: MediaApi, initial: LibraryItem, onClose: () -> Unit,
                                changed: () -> Unit = {}, insert: ((String) -> Boolean)? = null,
                                preview: Boolean = false, startEdit: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalFiberIrcColors.current
    var current by remember(initial) { mutableStateOf(initial) }
    var reload by remember { mutableIntStateOf(0) }
    var source by remember(current.id) { mutableStateOf<Source?>(null) }
    val link = current.link(media.siteBase)
    val local = if (current.local) link?.let { localUpload(media.siteBase, it) } else null
    val isText = current.paste || current.text && local != null
    var name by remember(current.id) { mutableStateOf(current.name) }
    var syntax by remember(current.id) { mutableStateOf("") }
    var body by remember(current.id) { mutableStateOf("") }
    var editing by remember(current.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var conversion by remember { mutableStateOf<Job?>(null) }
    var showHtml by androidx.compose.runtime.saveable.rememberSaveable(current.id) { mutableStateOf(preview) }
    val owner = if (current.paste) source?.owner == true else local != null
    val html = syntax == "html" || Snippet.syntax(name) == "html"
    fun reset() {
        editing = false
        name = source?.name ?: current.name
        syntax = source?.syntax.orEmpty()
        body = source?.text.orEmpty()
    }
    fun cancel() {
        if (busy) return
        if (!editing) onClose() else if (name != (source?.name ?: current.name) || body != source?.text.orEmpty() || syntax != source?.syntax.orEmpty()) {
            discard = true
        } else reset()
    }
    LaunchedEffect(current.id, reload) {
        error = null
        if (isText) media.source(current).onSuccess {
            source = it; reset(); editing = startEdit && it.editable
        }.onFailure { error = it.message ?: "Source unavailable" }
    }
    val download = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(current.mimeType.ifBlank { "text/plain" })) { uri ->
        if (uri != null) scope.launch {
            withContext(Dispatchers.IO) {
                attempt { checkNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                    if (local != null) media.library.download(local, out).getOrThrow() else out.write(checkNotNull(source).text.toByteArray())
                } }
            }.onFailure { error = "Couldn't download: ${it.message}" }
        }
    }
    PageSheet(onDismiss = ::cancel) {
        Column(Modifier.fillMaxSize().background(colors.groupedBackground)) {
            NavBar(name, leading = { NavCloseButton(::cancel, label = if (editing) "Cancel" else "Close") })
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(Grid.margin), verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                error?.let { Text(it, color = colors.offlineError) }
                if (editing) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    if (current.paste) OutlinedTextField(syntax, { syntax = it }, Modifier.fillMaxWidth(), label = { Text("Language") }, singleLine = true)
                    if (source?.editable == true) OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(),
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace), minLines = 8, maxLines = 18)
                    Row {
                        TextButton(onClick = ::cancel) { Text("Cancel") }
                        if (isText) TextButton(onClick = { copyMedia(context, body) }) { Text("Copy code") }
                        Button(enabled = !busy, onClick = {
                            if (name.isBlank()) { error = "Enter a name."; return@Button }
                            val next = if (current.paste) name.trim() else preservedName(current.name, name)
                            busy = true
                            scope.launch {
                                val result = when {
                                    current.paste -> media.library.editPaste(current.id, next, syntax, body).map { Unit }
                                    source?.editable == true -> media.library.edit(current.id, next, body)
                                    else -> media.library.rename(current.id, next)
                                }
                                result.onSuccess {
                                    val lang = if (current.paste) syntax else Snippet.syntax(next)
                                    current = current.copy(name = next, syntax = lang)
                                    source = source?.copy(name = next, syntax = lang, text = body)
                                    media.invalidateText(if (current.paste) MediaUrls.pasteRawUrl(current.id, media.siteBase) else local.orEmpty())
                                    reset(); error = null; changed()
                                }.onFailure { error = it.message }
                                busy = false
                            }
                        }) { Text("Save") }
                    }
                } else {
                    when {
                        isText && source == null -> if (error != null) TextButton(onClick = { reload++ }) { Text("Retry") } else Text("Loading source…")
                        isText -> {
                            if (source?.editable == false && !current.paste) Text("Excerpt only · download for the full file")
                            SourcePane(body, syntax, html, showHtml, { showHtml = it })
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(onClick = { copyMedia(context, body) }) { Text("Copy code") }
                                if (html && current.paste && link != null) TextButton(onClick = { copyMedia(context, "$link&preview=1") }) { Text("Copy preview link") }
                            }
                        }
                        local != null && current.category == "image" -> AsyncImage(local, "Open image", Modifier.fillMaxWidth().height(260.dp)
                            .clickable { zoom = true }, onError = { error = "Preview unavailable. Open the original instead." })
                        local != null && current.category == "video" -> AndroidView(factory = { ctx -> VideoView(ctx).apply {
                            setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                            setOnErrorListener { _, _, _ -> error = "Playback unavailable. Open the original instead."; true }
                            setVideoURI(Uri.parse(local)); setOnPreparedListener { seekTo(1) }
                        } }, modifier = Modifier.fillMaxWidth().height(240.dp), onRelease = { it.stopPlayback() })
                        else -> Text("No preview available. Open the original file.")
                    }
                    if (link != null) {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { copyMedia(context, if (showHtml && html && current.paste) "$link&preview=1" else link) }) { Text("Copy link") }
                            if (insert != null && (current.paste || local != null)) TextButton(onClick = {
                                if (!insert(link)) copyMedia(context, link, "Chat changed. Copied the link instead.")
                            }) { Text("Insert") }
                            TextButton(onClick = { LinkOpener.openInCustomTab(context, link) }) { Text("Open") }
                            if (local != null || source != null) TextButton(onClick = { download.launch(name) }) { Text("Download") }
                            TextButton(onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, link), null)) }, modifier = Modifier.testTag("uploadPreviewShare")) { Text("Share") }
                        }
                    }
                    if (owner) Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (!isText || source != null) TextButton(onClick = { editing = true }) { Text(if (source?.editable == true) "Edit snippet" else "Rename") }
                        if (current.convertible && conversion == null) TextButton(onClick = {
                            conversion = scope.launch {
                                progress = "Starting conversion…"
                                media.library.convert(current.id) { progress = it.status() }.onSuccess {
                                    current = it.item(media.siteBase); changed()
                                }.onFailure { error = it.message }
                                conversion = null; progress = null
                            }
                        }) { Text("Convert to GIF") }
                        TextButton(onClick = { deleting = true }, destructive = true, modifier = Modifier.testTag("uploadPreviewDelete")) { Text("Delete") }
                    }
                    progress?.let { Text(it); TextButton(onClick = { conversion?.cancel(); conversion = null; progress = null }) { Text("Cancel") } }
                }
            }
        }
    }
    if (deleting) ConfirmMediaDelete(name, { deleting = false }) {
        deleting = false; busy = true
        scope.launch {
            val result = if (current.paste) media.deletePastebin(current.id) else media.deleteUpload(current.id)
            result.onSuccess { changed(); onClose() }.onFailure { error = it.message }
            busy = false
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Discard edits?") },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep editing") } },
        confirmButton = { TextButton(onClick = { discard = false; reset() }, destructive = true) { Text("Discard") } })
    if (zoom && local != null) ImageViewerScreen(link ?: local, local, media, onClose = { zoom = false })
}
