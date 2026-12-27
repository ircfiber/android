package com.kevinpostal.fiberirc.ui.media

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinpostal.fiberirc.data.api.SiteJson
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.media.*
import com.kevinpostal.fiberirc.ui.actions.canPost
import com.kevinpostal.fiberirc.ui.chat.ArtCanvas
import com.kevinpostal.fiberirc.ui.components.*
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private val defaults = buildJsonObject {
    put("width", 80); put("pixelMode", "half"); put("renderMode", "ansi"); put("midgardMode", "xterm256")
    put("colorMatching", "oklab"); put("filter", "nearest"); put("ditherMode", "none"); put("viterbiW", 0)
    put("alphaMode", "opaque"); put("background", "#000000")
}

/** Only the packaged engine and the selected bitmap are accessible. No cookies, network, native bridge or navigation. */
@SuppressLint("SetJavaScriptEnabled")
private fun converter(context: Context, source: UploadPayload, ready: () -> Unit) = WebView(context).apply {
    settings.apply {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
    }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun onPageFinished(view: WebView, url: String) = ready()
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse = when (request.url.toString()) {
            "https://art.invalid/converter.js" -> WebResourceResponse("text/javascript", "UTF-8", context.assets.open("art/converter.js"))
            "https://art.invalid/wasm_img2irc_bg.wasm" -> WebResourceResponse("application/wasm", null, context.assets.open("art/wasm_img2irc_bg.wasm"))
            "https://art.invalid/source" -> WebResourceResponse(source.mime, null, runCatching { source.file.inputStream() }.getOrNull())
            else -> WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
        }
    }
    // The synthetic HTTPS requests must reach shouldInterceptRequest even on WebViews
    // that apply blockNetworkLoads before dispatching them to the client.
    val page = """<meta http-equiv="Content-Security-Policy"
        content="default-src 'none'; img-src 'self' blob: data:; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self'">
        <script src="/converter.js"></script>"""
    loadDataWithBaseURL("https://art.invalid/", page, "text/html", "UTF-8", null)
}

private suspend fun WebView.evaluate(code: String): String = suspendCancellableCoroutine { continuation ->
    evaluateJavascript(code) { if (continuation.isActive) continuation.resume(it ?: "null") }
}

@Composable
internal fun ArtEditor(media: MediaApi, client: IrcClient, buffer: IrcBuffer, source: UploadPayload?, saved: ArtSave?,
                       onBack: () -> Unit, onClose: () -> Unit, onSaved: (ArtSave) -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("art-glyphs", Context.MODE_PRIVATE) }
    var params by remember {
        val local = prefs.getString("options", null)?.let { SiteJson.parseToJsonElement(it).jsonObject }.orEmpty()
        mutableStateOf(JsonObject(defaults + (saved?.params ?: local)))
    }
    var name by remember { mutableStateOf(saved?.name ?: source?.filename.orEmpty()) }
    var id by remember { mutableStateOf(saved?.id) }
    var art by remember { mutableStateOf(saved?.art.orEmpty()) }
    val budget = client.artLineBudget(buffer.name)
    var longest by remember { mutableIntStateOf(art.lineSequence().maxOf { it.toByteArray().size }) }
    var raw by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(source != null) }
    var saving by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var fit by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    var engine by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun update(options: JsonObject, fitting: Boolean = false) {
        params = options
        fit = fitting
        busy = true
        info = null
        version++
    }
    LaunchedEffect(ready, version) {
        if (!ready || source == null) return@LaunchedEffect
        delay(220)
        val web = checkNotNull(engine)
        attempt {
            withTimeoutOrNull(45_000) {
                check(web.evaluate("typeof window.render === 'function'") == "true") { "Update Android System WebView to convert images." }
                web.evaluate("window.render($params,$budget,$fit); true")
                var result: String
                do { delay(90); result = web.evaluate("window.result") } while (result == "null")
                SiteJson.parseToJsonElement(result).jsonObject
            } ?: error("Conversion timed out. Try a smaller width or lower compression.")
        }.onSuccess { result ->
            val failure = result["error"]?.jsonPrimitive?.content
            if (failure != null) { info = failure; art = "" }
            else {
                art = result.getValue("art").jsonPrimitive.content
                longest = result.getValue("longest").jsonPrimitive.int
                params = result.getValue("params").jsonObject
            }
        }.onFailure { info = it.message; art = "" }
        busy = false
    }
    PageSheet(onDismiss = onBack) {
        val colors = LocalFiberIrcColors.current
        Column(Modifier.fillMaxSize().background(colors.groupedBackground)) {
            NavBar("Image → IRC", leading = { NavBackButton(onBack) }, trailing = { NavCloseButton(onClose, label = "Close") })
            if (source != null) AndroidView(factory = { converter(it, source) { ready = true }.also { view -> engine = view } },
                modifier = Modifier.size(1.dp), onRelease = { it.destroy() })
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(Grid.margin),
                verticalArrangement = Arrangement.spacedBy(Grid.unit)) {
                if (art.isNotEmpty()) ArtPreview(art, raw, params["size"]?.jsonPrimitive?.content ?: "Fit",
                    when (params["font"]?.jsonPrimitive?.content) {
                        "Serif" -> FontFamily.Serif
                        "Sans" -> FontFamily.SansSerif
                        else -> FontFamily.Monospace
                    })
                Text(when {
                    busy -> "Converting…"
                    source == null -> "Original unavailable. You can still rename this save."
                    longest > budget -> "$longest / $budget bytes per line. Fit before saving; sending may split lines."
                    else -> "${art.count { it == '\n' } + 1} lines · $longest / $budget bytes"
                }, color = colors.textSecondary)
                info?.let { Text(it, color = colors.heading) }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                val available = !busy && !saving && art.isNotBlank()
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { raw = !raw }) { Text(if (raw) "Preview" else "Raw codes") }
                    TextButton(onClick = { copyMedia(context, art) }, enabled = available) { Text("Copy") }
                    TextButton(enabled = available && name.isNotBlank() && (longest <= budget || source == null), onClick = {
                        saving = true
                        scope.launch {
                            val thumb = source?.let { withContext(Dispatchers.IO) { UploadFile.decodeScaled(it.file, 120) } }
                            media.library.saveArt(id, name.trim(), art, if (source == null && saved != null) saved.params else params,
                                source, thumb, client.settings.networkId, buffer.name).onSuccess {
                                id = it.id; info = "Saved"; onSaved(it)
                            }.onFailure { info = it.message }
                            saving = false
                        }
                    }) { Text("Save") }
                    TextButton(enabled = available, onClick = {
                        saving = true
                        scope.launch {
                            sendArt(client, buffer, art).onSuccess { onClose() }.onFailure { info = it.message }
                            saving = false
                        }
                    }) { Text("Send to ${buffer.name}") }
                }
                if (source != null && !saving) {
                    Row {
                        TextButton(onClick = { update(params, true) }) { Text("Fit") }
                        TextButton(onClick = { update(defaults); prefs.edit().remove("options").apply() }) { Text("Reset") }
                    }
                    ArtControls(params) { options ->
                        val glyphs = JsonObject(options.filterKeys { it.startsWith("glyph") && it != "glyphAlphabet" || it == "font" })
                        prefs.edit().putString("options", glyphs.toString()).apply()
                        update(options)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtControls(p: JsonObject, update: (JsonObject) -> Unit) {
    val colors = LocalFiberIrcColors.current
    fun set(k: String, v: JsonElement) = update(JsonObject(p + (k to v)))
    @Composable fun choice(label: String, key: String, vararg values: String) {
        Text(label, color = colors.textSecondary)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (v in values) TextButton(onClick = {
                if (key == "midgardMode") update(JsonObject(p + (key to JsonPrimitive(v)) +
                    ("renderMode" to JsonPrimitive(if (v == "truecolor") "ansi24" else "ansi"))))
                else set(key, JsonPrimitive(v))
            }, enabled = p[key]?.jsonPrimitive?.content != v) { Text(v) }
        }
    }
    @Composable fun slider(label: String, key: String, min: Int, max: Int) {
        val n = p[key]?.jsonPrimitive?.intOrNull ?: 0
        Text("$label: $n", color = colors.heading)
        Slider(n.toFloat(), { set(key, JsonPrimitive(it.roundToInt())) }, valueRange = min.toFloat()..max.toFloat())
    }
    @Composable fun toggle(label: String, key: String) {
        val on = p[key]?.jsonPrimitive?.booleanOrNull == true
        TextButton(onClick = { set(key, JsonPrimitive(!on)) }) { Text("$label: ${if (on) "On" else "Off"}") }
    }
    slider("Width", "width", 10, 120)
    choice("Detail", "pixelMode", "auto", "half", "polygon", "quarter", "braille", "full", "smart")
    choice("ANSI palette", "midgardMode", "xterm256", "16", "truecolor")
    choice("Color matching", "colorMatching", "rgb", "lab", "oklab")
    toggle("Normalize", "normalize")
    slider("Compression", "viterbiW", 0, 6)
    choice("Preview font", "font", "Monospace", "Sans", "Serif")
    choice("Font size", "size", "Fit", "Small", "Large")
    var advanced by remember { mutableStateOf(false) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide glyphs and effects" else "Glyphs and effects") }
    if (!advanced) return
    val groups = p["glyphBlocks"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        toggle("Braille", "glyphBraille")
        for (group in listOf("full", "half", "quarter", "eighth", "triangle", "corner", "geometric", "box", "legacy")) {
            TextButton(onClick = {
                val changed = if (group in groups) groups - group else groups + group
                set("glyphBlocks", JsonArray(changed.map { JsonPrimitive(it) }))
            }) { Text("$group: ${if (group in groups) "On" else "Off"}") }
        }
    }
    for (key in listOf("glyphInclude", "glyphExclude", "glyphIncludeRanges", "glyphExcludeRanges")) {
        val ranges = key.endsWith("Ranges")
        val value = if (ranges) p[key]?.jsonArray?.joinToString("\n") { it.jsonPrimitive.content } else p[key]?.jsonPrimitive?.content
        OutlinedTextField(value.orEmpty(), { text ->
            set(key, if (ranges) JsonArray(text.lines().map { JsonPrimitive(it) }) else JsonPrimitive(text))
        }, Modifier.fillMaxWidth(), label = { Text(key.removePrefix("glyph").replace("Ranges", " ranges (2580-259F)")) })
    }
    for (key in listOf("brightness", "contrast", "saturation")) slider(key, key, -100, 100)
    slider("Hue", "hue", 0, 360)
    val gamma = p["gamma"]?.jsonPrimitive?.floatOrNull ?: 0f
    Text("Gamma: $gamma", color = colors.heading)
    Slider(gamma, { set("gamma", JsonPrimitive((it * 10).roundToInt() / 10f)) }, valueRange = 0f..4f)
    slider("Blur", "blur", 0, 10); slider("Pixelize", "pixelize", 0, 16)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        toggle("Flip horizontal", "flipH"); toggle("Flip vertical", "flipV")
        toggle("Grayscale", "grayscale"); toggle("Invert", "invert"); toggle("Sepia", "sepia")
    }
    Row { for (angle in listOf(0, 90, 180, 270)) TextButton(onClick = { set("rotate", JsonPrimitive(angle)) }) { Text("$angle°") } }
    choice("Sampling", "filter", "nearest", "linear")
    choice("Dither", "ditherMode", "none", "bayer4", "bayer8", "floyd", "atkinson", "sierra", "stucki", "jarvis")
}

@Composable
internal fun ArtPreview(art: String, raw: Boolean = false, size: String = "Fit", font: FontFamily = FontFamily.Monospace) {
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 320.dp).background(Color.Black)) {
        if (raw) {
            Text(art.replace("\u0003", "␃").replace("\u0004", "␄").replace("\u001b", "␛").replace("\u000f", "␏"),
                Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState()), color = Color.White, fontFamily = FontFamily.Monospace)
        } else {
            val rows = remember(art) { art.lines().map { ArtRow.build(IrcFormatting.parse(it), Color.White, Color.Black) } }
            val cols = rows.maxOf { it.columns }.coerceAtLeast(1)
            val cw = when (size) { "Small" -> 5.dp; "Large" -> 10.dp; else -> minOf(9.dp, maxWidth / cols) }
            Column(Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())) {
                for (row in rows) ArtCanvas(row, cw, cw * 2, cols, font = font)
            }
        }
    }
}

internal suspend fun sendArt(client: IrcClient, buffer: IrcBuffer, art: String): Result<Unit> = attempt {
    for (line in art.lineSequence().filter { it.isNotBlank() }) {
        check(client.canPost(buffer)) { "Rejoin ${buffer.name} before sending art." }
        client.sendMessage(line, buffer, action = false)
        yield()
    }
}
