package com.kevinpostal.fiberirc.ui.media

import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinpostal.fiberirc.data.irc.MediaItem
import com.kevinpostal.fiberirc.data.media.*
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid

private val tokens = Regex("""//.*|#.*|<!--.*?-->|</?[\w:-]+|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b(?:class|package|import|from|as|def|function|fun|val|var|let|const|if|else|when|while|for|in|try|catch|throw|return|public|private|new|true|false|null|select|where|insert|update|delete|create|table|async|await|\d+(?:\.\d+)?)\b""", RegexOption.IGNORE_CASE)
private fun highlight(line: String): AnnotatedString = buildAnnotatedString {
    var start = 0
    for (match in tokens.findAll(line)) {
        append(line.substring(start, match.range.first))
        val color = when (match.value.first()) {
            '/', '#' -> 0xffa6a3aa
            '\'', '"' -> 0xffb0d487
            in '0'..'9' -> 0xffef957c
            else -> 0xffe8ba8e
        }
        withStyle(SpanStyle(color = Color(color))) { append(match.value) }
        start = match.range.last + 1
    }
    append(line.substring(start))
}

@Composable
internal fun SourcePane(text: String, syntax: String, html: Boolean, preview: Boolean, setPreview: (Boolean) -> Unit, inline: Boolean = false) {
    var raw by remember { mutableStateOf(false) }
    var numbers by remember { mutableStateOf(true) }
    val lines = remember(text) { text.lines() }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (html) TextButton(onClick = { setPreview(!preview) }) { Text(if (preview) "Source" else "HTML Preview") }
        if (!html || !preview) {
            TextButton(onClick = { raw = !raw }) { Text(if (raw) "Source" else "Raw") }
            TextButton(onClick = { numbers = !numbers }, enabled = !raw) { Text(if (numbers) "Hide line numbers" else "Line numbers") }
        }
    }
    val height = if (inline) 192.dp else 360.dp
    if (html && preview) {
        key(text) {
            AndroidView(factory = { context -> WebView(context).apply {
                settings.apply {
                    javaScriptEnabled = false; blockNetworkLoads = true; allowFileAccess = false; allowContentAccess = false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                }
                val policy = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'; frame-src 'none'"
                loadDataWithBaseURL(null, "<meta http-equiv=\"Content-Security-Policy\" content=\"$policy\">$text", "text/html", "UTF-8", null)
            } }, modifier = Modifier.fillMaxWidth().height(height), onRelease = { it.destroy() })
        }
    } else {
        val scroll = rememberScrollState()
        SelectionContainer {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = height).background(Color(0xff141414)).padding(Grid.unit)) {
                items(lines.size) { index ->
                    val line = lines[index]
                    val styled = remember(line, raw, syntax) {
                        if (raw || syntax == "text" || line.length > 4096) AnnotatedString(line) else highlight(line)
                    }
                    Row {
                        if (numbers && !raw) Text("${index + 1} ", color = Color.LightGray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(styled, Modifier.horizontalScroll(scroll), color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
internal fun InlineSource(media: MediaApi, item: MediaItem, open: (MediaItem) -> Unit) {
    var reload by remember { mutableIntStateOf(0) }
    var entry by remember(item) { mutableStateOf<LibraryItem?>(null) }
    var text by remember(item) { mutableStateOf<String?>(null) }
    var label by remember(item) { mutableStateOf((item as? MediaItem.File)?.name ?: "View snippet") }
    var syntax by remember(item) { mutableStateOf("text") }
    var edit by remember { mutableStateOf(false) }
    var html by remember { mutableStateOf(false) }
    LaunchedEffect(media, item, reload) {
        if (item is MediaItem.Paste) {
            val paste = media.library.paste(item.id).getOrNull() ?: return@LaunchedEffect
            text = paste.body.take(12_000).lineSequence().take(60).joinToString("\n")
            syntax = paste.syntax.ifBlank { Snippet.syntax(paste.name) }
            label = paste.name.ifBlank { "View snippet" }
            if (media.library.owner(paste.userId)) entry = LibraryItem(item.id, paste.name, "paste", "text")
        } else if (item is MediaItem.File) {
            syntax = Snippet.syntax(item.name)
            text = media.textHead(item.url).getOrNull()?.lineSequence()?.take(60)?.joinToString("\n")
            val owner = media.uploads(0, 100).getOrNull()?.items?.firstOrNull { it.url == item.url }
            if (owner != null) {
                entry = owner.item(media.siteBase)
                syntax = Snippet.syntax(owner.name)
                label = owner.name
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { open(item) }) { Text(label) }
        if (entry != null) TextButton(onClick = { edit = true }) { Text("Edit") }
    }
    text?.let { SourcePane(it, syntax, syntax == "html", html, { html = it }, inline = true) }
    if (edit) entry?.let { UploadPreviewScreen(media, it, { edit = false }, changed = { reload++ }, startEdit = true) }
}
