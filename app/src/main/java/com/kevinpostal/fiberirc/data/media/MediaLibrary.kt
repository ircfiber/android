package com.kevinpostal.fiberirc.data.media

import android.graphics.Bitmap
import android.os.SystemClock
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.SiteJson
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.api.await
import com.kevinpostal.fiberirc.data.api.decodeAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.OutputStream

@Serializable
internal data class LibraryItem(
    val id: String, val name: String, val kind: String, val category: String,
    val mimeType: String = "", val url: String? = null, val thumbUrl: String? = null,
    val size: Long = 0, val local: Boolean = false, val syntax: String? = null,
    val excerpt: String? = null, val lines: Int? = null, val createdAt: Long = 0,
) {
    val paste get() = kind == "paste"
    val text get() = paste || category == "text"
    val convertible get() = local && (category == "video" || mimeType == "image/webp")
    fun link(site: String): String? = if (paste) MediaUrls.pasteUrl(id, site) else url?.let {
        site.toHttpUrl().resolve(it)?.takeIf { u -> u.username.isEmpty() && u.password.isEmpty() }?.toString()
    }
}

internal fun Upload.item(site: String) = LibraryItem(
    id, name, "upload", when {
        Snippet.isText(name, mimeType) -> "text"
        mimeType.startsWith("image/") -> "image"
        mimeType.startsWith("video/") -> "video"
        else -> "other"
    }, mimeType, url, size = size, local = localUpload(site, url) != null, createdAt = createdAt,
)

private val uploadPath = Regex("/uploads/[a-fA-F0-9]{32}(?:\\.[^/\\\\]+)?")
internal fun localUpload(site: String, url: String): String? {
    val base = site.toHttpUrl()
    val parsed = base.resolve(url) ?: return null
    if (parsed.host != base.host || parsed.port != base.port || parsed.scheme != base.scheme ||
        parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || !uploadPath.matches(parsed.encodedPath)) return null
    return base.resolve(parsed.encodedPath)?.toString()
}

internal fun preservedName(original: String, input: String): String {
    val ext = original.substringAfterLast('.', "")
    val name = input.trim().ifBlank { original }
    return if (ext.isEmpty() || name.endsWith(".$ext", true)) name else "$name.$ext"
}

@Serializable
internal data class LibraryPage(val entries: List<LibraryItem>, val total: Int, val counts: Map<String, Int>)

@Serializable
internal data class TextSummary(val editable: Boolean, val excerpt: String, val lines: Int)

@Serializable
internal data class GifProgress(
    val state: String, val percent: Int = 0, val etaMs: Long = 0, val frame: Long = 0, val durationMs: Long = 0,
    val phase: String = "", val error: String? = null, val result: Upload? = null,
) {
    fun status() = buildString {
        append(if (phase == "palette") "Preparing palette" else "Encoding GIF")
        append(if (durationMs > 0) " · $percent%" else " · frame $frame")
        if (etaMs > 0) append(" · ${(etaMs + 999) / 1000}s left")
    }
}

@Serializable
internal data class ArtSave(
    val id: String, val name: String, val art: String, val params: JsonObject,
    val originalUrl: String = "", val originalFilename: String = "", val originalMime: String = "",
    val thumbnailUrl: String = "",
)

@Serializable
internal data class ArtPage(val ircArtSaves: List<ArtSave>, val total: Int)

internal class MediaLibrary(private val api: SiteApi, private val client: OkHttpClient) {
    private val direct by lazy { client.newBuilder().followRedirects(false).build() }
    suspend fun page(type: String, query: String, offset: Int, limit: Int) = api.getJson("api/upload-library",
        mapOf("type" to type, "q" to query, "offset" to "$offset", "limit" to "$limit")).decodeAs(LibraryPage.serializer())
    suspend fun file(id: String) = api.getJson(listOf("api", "uploads", id)).decodeAs(Upload.serializer())
    suspend fun summary(id: String) = api.getJson(listOf("api", "uploads", id, "text-summary")).decodeAs(TextSummary.serializer())
    suspend fun paste(id: String) = api.getJson(listOf("api", "pastebins", id)).decodeAs(Paste.serializer())
    suspend fun owner(userId: String) = userId.isNotBlank() && api.me().getOrNull()?.id == userId
    suspend fun editPaste(id: String, name: String, syntax: String, body: String) =
        api.request("PUT", listOf("api", "pastebins", id), body = buildJsonObject {
            put("name", name); put("syntax", syntax); put("body", body)
        }).decodeAs(Paste.serializer())
    suspend fun rename(id: String, name: String) = api.request("PATCH", listOf("api", "uploads", id),
        body = buildJsonObject { put("filename", name) }).map { Unit }
    suspend fun edit(id: String, name: String, text: String) = api.postJson(listOf("api", "uploads", id, "edit"),
        buildJsonObject { put("filename", name); put("content", text) }).map { Unit }

    suspend fun klipy(slug: String): Result<String> = attempt {
        val data = api.getJson("api/embed/klipy", mapOf("slug" to slug)).getOrThrow().jsonObject
        val image = listOf("webp", "gif", "poster").firstNotNullOfOrNull { key ->
            (data[key] as? JsonObject)?.get("url")?.jsonPrimitive?.content
        } ?: error("No preview available")
        MediaUrls.imageProxyUrl(image, api.baseUrl)
    }

    suspend fun convert(id: String, progress: (GifProgress) -> Unit): Result<Upload> = attempt {
        val job = api.request("POST", listOf("api", "uploads", id, "gif")).getOrThrow().jsonObject["jobId"]
            ?.jsonPrimitive?.content ?: error("GIF conversion didn't start")
        val end = SystemClock.elapsedRealtime() + 180_000L
        while (SystemClock.elapsedRealtime() < end) {
            delay(500)
            val status = api.getJson(listOf("api", "uploads", "gif-jobs", job)).decodeAs(GifProgress.serializer()).getOrThrow()
            progress(status)
            when (status.state) {
                "done" -> return@attempt status.result ?: error("The GIF is missing")
                "error" -> error(status.error ?: "GIF conversion failed")
            }
        }
        error("GIF conversion timed out")
    }

    /** Owner downloads use the session jar, never an arbitrary external URL or a redirect. */
    suspend fun download(source: String, output: OutputStream) = withContext(Dispatchers.IO) {
        attempt {
            val url = localUpload(api.baseUrl, source) ?: error("Not a site upload")
            direct.newCall(Request.Builder().url("$url?raw=1").build()).await().use { response ->
                if (!response.isSuccessful) throw MediaLoadError.Status(response.code)
                checkNotNull(response.body).byteStream().copyTo(output)
            }
        }
    }

    suspend fun original(source: String, file: java.io.File): Result<Unit> = withContext(Dispatchers.IO) {
        attempt {
            val base = api.baseUrl.toHttpUrl()
            val url = base.resolve(source) ?: error("Image unavailable")
            require(url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
                url.username.isEmpty() && url.password.isEmpty() && url.encodedPath.startsWith("/uploads/"))
            direct.newCall(Request.Builder().url(url).build()).await().use {
                if (!it.isSuccessful) throw MediaLoadError.Status(it.code)
                val body = checkNotNull(it.body)
                file.outputStream().use { output -> body.byteStream().copyTo(output) }
                Unit
            }
        }
    }

    suspend fun artPage(offset: Int) = api.getJson("api/img2irc-saves", mapOf("offset" to "$offset", "limit" to "12"))
        .decodeAs(ArtPage.serializer())
    suspend fun deleteArt(id: String) = api.deletePath(listOf("api", "img2irc-saves", id))
    suspend fun saveArt(id: String?, name: String, art: String, params: JsonObject, source: UploadPayload?,
                        preview: Bitmap?, network: String, buffer: String): Result<ArtSave> = withContext(Dispatchers.IO) {
        if (id != null && preview == null) return@withContext api.request("PUT", listOf("api", "img2irc-saves", id),
            body = buildJsonObject { put("name", name); put("art", art); put("params", params) }).decodeAs(ArtSave.serializer())
        attempt {
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("name", name).addFormDataPart("art", art).addFormDataPart("params", params.toString())
            if (id == null && source != null) {
                form.addFormDataPart("networkId", network).addFormDataPart("buffer", buffer)
                    .addFormDataPart("original", source.filename, source.file.asRequestBody(source.mime.toMediaTypeOrNull()))
            }
            if (preview != null) {
                val out = ByteArrayOutputStream()
                check(preview.compress(Bitmap.CompressFormat.PNG, 100, out))
                form.addFormDataPart("thumbnail", "thumb.png", out.toByteArray().toRequestBody("image/png".toMediaTypeOrNull()))
            }
            val path = listOfNotNull("api", "img2irc-saves", id)
            val request = Request.Builder().url(api.url(path)).method(if (id == null) "POST" else "PUT", form.build()).build()
            client.newCall(request).await().use {
                val body = it.body?.string().orEmpty()
                if (!it.isSuccessful) throw SiteApiError.failure(it.code, body)
                SiteJson.decodeFromString(ArtSave.serializer(), body)
            }
        }
    }
}
