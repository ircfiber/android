package com.kevinpostal.fiberirc.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.kevinpostal.fiberirc.data.api.SiteApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

// Never use the authenticated site client (device ID, Origin and account cookies) at a third-party host.
private val klipy by lazy { SiteApi(OkHttpClient.Builder().followRedirects(false).build(), "https://api.klipy.com") }
private val slugPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9-]{0,127}")
private data class Gif(val slug: String, val title: String, val preview: String)
private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
private fun gif(value: JsonElement): Gif? {
    val item = value as? JsonObject ?: return null
    val slug = item.field("slug")
    if (!slugPattern.matches(slug)) return null
    val file = item["file"] as? JsonObject ?: return null
    for (size in listOf("sm", "md", "xs", "hd")) {
        val group = file[size] as? JsonObject ?: continue
        for (format in listOf("webp", "gif", "jpg")) {
            val url = (group[format] as? JsonObject)?.field("url")?.toHttpUrlOrNull() ?: continue
            if (url.isHttps && (url.host == "klipy.com" || url.host.endsWith(".klipy.com"))) {
                return Gif(slug, item.field("title").ifBlank { slug }, url.toString())
            }
        }
    }
    return null
}

@Composable
internal fun GifPicker(api: SiteApi, initial: String, close: () -> Unit, insert: (String, suspend () -> Unit) -> Unit) {
    var query by remember { mutableStateOf(initial) }
    val term = query.trim()
    var config by remember { mutableStateOf<JsonObject?>(null) }
    val results = remember(term) { mutableStateListOf<Gif>() }
    var page by remember(term) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember(term) { mutableStateOf(true) }
    var more by remember(term) { mutableStateOf(false) }
    var error by remember(term) { mutableStateOf<String?>(null) }
    var configured by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(term, page, retry) {
        loading = true
        error = null
        if (page == 1 && term != initial) delay(300)
        try {
            if (config == null) {
                val response = api.rawApiRequest("GET", "/klipy/config", null, null, emptyMap()).getOrThrow()
                if (response.code == 503) {
                    configured = false
                    error = "GIF search is not configured on this server."
                    return@LaunchedEffect
                }
                check(response.code == 200)
                val cfg = Json.parseToJsonElement(response.body).jsonObject
                check(cfg.field("appKey").isNotBlank() && cfg.field("customerId").isNotBlank())
                config = cfg
            }
            val cfg = checkNotNull(config)
            val endpoint = listOf("api", "v1", cfg.field("appKey"), "gifs", if (term.isBlank()) "trending" else "search")
            val response = klipy.getJson(endpoint, buildMap {
                put("customer_id", cfg.field("customerId")); put("page", page.toString()); put("per_page", "24")
                if (term.isNotEmpty()) put("q", term)
            }).getOrThrow().jsonObject.getValue("data").jsonObject
            ensureActive()
            results.addAll(response.getValue("data").jsonArray.mapNotNull(::gif))
            more = response["has_next"] == JsonPrimitive(true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Couldn’t load GIFs."
        } finally {
            loading = false
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("GIFs · Powered by KLIPY") }, text = {
        Column(Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false
        }) {
            OutlinedTextField(query, { query = it }, label = { Text("Search GIFs") }, singleLine = true,
                modifier = Modifier.focusRequester(focus))
            LaunchedEffect(Unit) { focus.requestFocus() }
            LazyVerticalGrid(GridCells.Fixed(2), modifier = Modifier.heightIn(max = 320.dp)) {
                items(results) { item ->
                    AsyncImage(model = item.preview, contentDescription = item.title,
                        modifier = Modifier.padding(4.dp).height(104.dp).clickable {
                            val cfg = checkNotNull(config)
                            insert("https://klipy.com/gifs/${item.slug}") {
                                klipy.postJson(listOf("api", "v1", cfg.field("appKey"), "gifs", "share", item.slug), buildJsonObject {
                                    put("customer_id", cfg.field("customerId"))
                                    if (term.isNotBlank()) put("q", term)
                                })
                            }
                        })
                }
            }
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> {
                    Text(error.orEmpty())
                    if (configured) TextButton(onClick = { retry++ }) { Text("Try again") }
                }
                more -> TextButton(onClick = { loading = true; page++ }) { Text("Load more") }
                results.isEmpty() -> Text("No GIFs found")
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Close") } })
}
