package com.kevinpostal.fiberirc.ui.management

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import com.kevinpostal.fiberirc.data.media.UploadFile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.ui.actions.ServiceButton
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream

private fun Bitmap.png() = ByteArrayOutputStream().use { out ->
    compress(Bitmap.CompressFormat.PNG, 100, out)
    out.toByteArray().toRequestBody("image/png".toMediaType())
}

@Composable internal fun ImageEditor(
    api: SiteApi, network: String?, title: String, onClose: () -> Unit,
    profile: Boolean = false, saved: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var library by remember { mutableStateOf(emptyList<JsonObject>()) }
    var sourceId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(api) {
        api.getJson("api/me/avatars").onSuccess { json ->
            library = (json as? JsonObject)?.rows("avatars").orEmpty().filter { !profile || it.str("kind") == "user" }
        }.onFailure { error = "Couldn’t load saved images. You can still choose an image." }
    }
    fun load(uri: Uri?, id: String?) {
        if (busy) return
        busy = true; error = ""
        scope.launch {
            try {
                val image = withContext(Dispatchers.IO) {
                    val file = if (uri != null) UploadFile.copyToCache(context, uri, "image") else {
                        val bytes = api.savedImage(requireNotNull(id)).getOrThrow()
                        UploadFile.cacheFile(context, "image").also { it.writeBytes(bytes) }
                    }
                    try { UploadFile.decodeScaled(file, 1600) } finally { file.delete() }
                }
                if (image == null) error = "Cannot read that image." else { bitmap = image; sourceId = id }
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { error = "Image access denied." }
            catch (_: Exception) { error = "Cannot open image. Check the file and its size." }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) load(uri, null) }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (error.isNotEmpty()) Text(error)
            if (busy) Text("Working…")
            ServiceButton("Choose image", !busy) { picker.launch("image/*") }
            val original = bitmap
            if (original != null) {
                val start = remember(original) { library.firstOrNull { it.str("id") == sourceId }?.obj("crop") }
                fun number(key: String, fallback: Float) = (start?.get(key) as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() } ?: fallback
                var rotation by remember(original) { mutableIntStateOf((start?.get("rotation") as? JsonPrimitive)?.intOrNull?.takeIf { it in listOf(0, 90, 180, 270) } ?: 0) }
                var zoom by remember(original) { mutableFloatStateOf(number("zoom", 1f).coerceIn(1f, 4f)) }
                var x by remember(original) { mutableFloatStateOf(number("cx", .5f)) }
                var y by remember(original) { mutableFloatStateOf(number("cy", .5f)) }
                val src = remember(original, rotation) {
                    if (rotation == 0) original else Bitmap.createBitmap(original, 0, 0, original.width, original.height,
                        Matrix().apply { postRotate(rotation.toFloat()) }, true)
                }
                val side = (minOf(src.width, src.height) / zoom).toInt().coerceAtLeast(1)
                val hx = side / (2f * src.width)
                val hy = side / (2f * src.height)
                val left = (src.width * x - side / 2f).toInt().coerceIn(0, src.width - side)
                val top = (src.height * y - side / 2f).toInt().coerceIn(0, src.height - side)
                val preview = remember(src, left, top, side) {
                    Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also {
                        Canvas(it).drawBitmap(src, Rect(left, top, left + side, top + side), Rect(0, 0, 256, 256), Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                }
                Image(preview.asImageBitmap(), "Cropped preview", Modifier.size(180.dp).pointerInput(src, busy) {
                    if (!busy) detectTransformGestures { _, pan, scale, _ ->
                        zoom = (zoom * scale).coerceIn(1f, 4f)
                        val span = minOf(src.width, src.height) / zoom
                        val dx = span / (2f * src.width)
                        val dy = span / (2f * src.height)
                        x = (x.coerceIn(dx, 1f - dx) - pan.x * span / size.width / src.width).coerceIn(dx, 1f - dx)
                        y = (y.coerceIn(dy, 1f - dy) - pan.y * span / size.height / src.height).coerceIn(dy, 1f - dy)
                    }
                })
                ServiceButton("Rotate clockwise", !busy) {
                    val oldX = x; x = 1f - y; y = oldX; rotation = (rotation + 90) % 360
                }
                ServiceButton("Reset crop", !busy) { rotation = 0; zoom = 1f; x = .5f; y = .5f }
                Text("Zoom"); Slider(zoom, { zoom = it }, enabled = !busy, valueRange = 1f..4f)
                if (src.width > side) { Text("Horizontal"); Slider(x.coerceIn(hx, 1f - hx), { x = it }, enabled = !busy, valueRange = hx..(1f - hx)) }
                if (src.height > side) { Text("Vertical"); Slider(y.coerceIn(hy, 1f - hy), { y = it }, enabled = !busy, valueRange = hy..(1f - hy)) }
                ServiceButton("Save image", !busy) {
                    if (busy) return@ServiceButton
                    val crop = fields("rotation" to rotation, "zoom" to zoom, "cx" to (left + side / 2f) / src.width, "cy" to (top + side / 2f) / src.height)
                    busy = true
                    scope.launch {
                        val body = withContext(Dispatchers.Default) {
                            MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("avatar", "avatar.png", preview.png())
                                .addFormDataPart("crop", crop.toString()).apply {
                                    val id = sourceId
                                    if (id == null) addFormDataPart("source", "source.png", original.png()) else addFormDataPart("sourceId", id)
                                }.build()
                        }
                        api.saveImage(network, body, profile).fold(saved) { error = "Cannot save image. Check size and connection." }
                        busy = false
                    }
                }
            }
            if (library.isNotEmpty()) Text("Saved images")
            for (entry in library) {
                val id = entry.str("id")
                if (id.isNotBlank()) {
                    api.iconSource(entry.str("url"))?.let { coil3.compose.AsyncImage(it, "Saved image", Modifier.size(56.dp)) }
                    ServiceButton("Edit or reuse ${entry.str("url").substringAfterLast('/')}", !busy) { load(null, id) }
                }
            }
        }
    }, confirmButton = { ServiceButton("Close", !busy, onClose) })
}
