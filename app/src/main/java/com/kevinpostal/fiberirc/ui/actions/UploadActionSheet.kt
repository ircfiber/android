package com.kevinpostal.fiberirc.ui.actions

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.media.Snippet
import com.kevinpostal.fiberirc.ui.media.ArtEditor
import com.kevinpostal.fiberirc.ui.media.ArtLibrary
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.media.FileTooLarge
import com.kevinpostal.fiberirc.data.media.MediaApi
import com.kevinpostal.fiberirc.data.media.PhotoLibrary
import com.kevinpostal.fiberirc.data.media.UploadFile
import com.kevinpostal.fiberirc.data.media.UploadPayload
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.MenuSeparator
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.media.SnippetEditorScreen
import com.kevinpostal.fiberirc.ui.media.UploadConfirmScreen
import com.kevinpostal.fiberirc.ui.media.UploadsScreen
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AttachmentInput(val uris: List<Uri> = emptyList(), val data: String? = null, val immediate: Boolean = false) {
    companion object {
        fun from(clip: ClipData?): AttachmentInput? {
            if (clip == null) return null
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri?.takeIf { u -> u.scheme == "content" } }
            if (uris.isNotEmpty()) return AttachmentInput(uris)
            val text = clip.getItemAt(0).text?.toString() ?: return null
            return if (text.startsWith("data:image/")) AttachmentInput(data = text) else null
        }
    }
}
private sealed interface UploadStep {
    data object Menu : UploadStep

    /** A picker or the camera is up, or a picked file is being read and encoded. */
    data object Picking : UploadStep

    data class Confirm(val batch: Batch) : UploadStep
    data class Art(val payload: UploadPayload) : UploadStep
    data object Saves : UploadStep
    data class SnippetEditor(val body: String = "", val name: String = Snippet.DEFAULT_NAME) : UploadStep
    data object Snippets : UploadStep
    data object Uploads : UploadStep
}

@Composable
internal fun UploadActionSheet(
    client: IrcClient,
    buffer: IrcBuffer,
    media: MediaApi,
    uploads: Uploads,
    deviceSettings: DeviceSettingsStore,
    draft: String,
    messenger: Boolean,
    attachment: AttachmentInput?,
    onEmoji: () -> Unit,
    onInsert: (String) -> Boolean,
    onClear: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<UploadStep>(UploadStep.Menu) }
    var notice by remember { mutableStateOf<Pair<String, String?>?>(null) }
    /** The camera's two possible outputs (photo, video), created when it opens. */
    var cameraFiles by remember { mutableStateOf<Pair<File, File>?>(null) }
    val initialDraft = remember { draft }
    fun finish() = onDismiss()
    DisposableEffect(Unit) {
        onDispose {
            when (val current = step) {
                is UploadStep.Confirm -> if (!current.batch.confirmed) current.batch.entries.toList().forEach { uploads.discard(it) }
                is UploadStep.Art -> current.payload.file.delete()
                else -> Unit
            }
            cameraFiles?.let { (photo, video) -> photo.delete(); video.delete() }
        }
    }

    fun show(files: List<UploadPayload>) {
        val immediate = attachment?.immediate == true &&
            client.lockDecision(buffer.name) == com.kevinpostal.fiberirc.data.irc.IrcLockDecision.OFF
        val batch = uploads.stage(client, buffer, if (immediate) "" else initialDraft, files, messenger, onInsert)
        if (immediate) {
            uploads.confirm(batch)
            finish()
        } else step = UploadStep.Confirm(batch)
    }

    fun prepare(count: Int, make: (Int) -> UploadPayload?) {
        step = UploadStep.Picking
        if (count == 0) return finish()
        if (count > 10) {
            notice = "Choose up to 10 files" to null
            return
        }
        scope.launch {
            val files = ArrayList<UploadPayload>(count)
            try {
                attempt {
                    val snippet = withContext(Dispatchers.IO) {
                        repeat(count) { files += make(it) ?: error("Couldn’t read the file") }
                        if (files.any { UploadFile.isTooLarge(it.size) }) throw FileTooLarge()
                        files.singleOrNull()?.takeIf(Snippet::eligible)?.let {
                            val body = it.file.readBytes().decodeToString(throwOnInvalidSequence = true)
                            UploadStep.SnippetEditor(body, it.filename)
                        }
                    }
                    if (snippet != null) step = snippet else {
                        show(files)
                        files.clear()
                    }
                }.onFailure { notice = "Couldn't read the file" to it.message }
            } finally {
                if (files.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) { files.forEach { it.file.delete() } }
            }
        }
    }

    fun attach(input: AttachmentInput) {
        val data = input.data
        if (data == null) prepare(input.uris.size) { UploadFile.documentPayload(context, input.uris[it]) }
        else prepare(1) {
            val header = data.substringBefore(',')
            require(header.matches(Regex("data:image/(png|jpeg|gif|webp);base64"))) { "Unsupported image format" }
            if (data.length > UploadFile.MAX_BYTES * 4 / 3 + 64) throw FileTooLarge()
            val bytes = android.util.Base64.decode(data.substringAfter(','), android.util.Base64.DEFAULT)
            val type = header.substringAfter(':').substringBefore(';')
            val ext = type.substringAfter('/')
            val file = UploadFile.cacheFile(context, ext)
            try {
                file.writeBytes(bytes)
                UploadPayload(file, UploadFile.defaultName(ext = ext), type, UploadFile.decodeScaled(file, 640))
            } catch (e: Exception) { file.delete(); throw e }
        }
    }
    LaunchedEffect(Unit) { attachment?.let(::attach) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        val maxDimension = deviceSettings.settings.value.photoMaxDimension
        prepare(uris.size) { index ->
            val uri = uris[index]
            val mime = context.contentResolver.getType(uri)
            when {
                mime?.startsWith("video/") == true -> UploadFile.videoPayload(context, uri, mime)
                mime == "image/webp" -> UploadFile.documentPayload(context, uri)
                else -> UploadFile.photoPayload(context, uri, mime, maxDimension)
            }
        }
    }

    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        prepare(uris.size) { UploadFile.documentPayload(context, uris[it]) }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val (photo, video) = cameraFiles ?: return@rememberLauncherForActivityResult finish()
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult finish()
        val returned = result.data?.data
        val settings = deviceSettings.settings.value
        prepare(1) {
            when {
                photo.length() > 0 -> {
                    video.delete()
                    if (settings.saveToCameraRoll && !PhotoLibrary.needsPermission(context)) {
                        PhotoLibrary.save(context, UploadFile.defaultName(), "image/jpeg") { photo.inputStream() }
                    }
                    try {
                        UploadFile.cameraPhotoPayload(context, photo, settings.photoMaxDimension)
                    } finally {
                        photo.delete()
                    }
                }
                video.length() > 0 -> {
                    photo.delete()
                    UploadFile.videoPayload(context, Uri.fromFile(video), "video/mp4").also { video.delete() }
                }
                returned != null -> {
                    photo.delete()
                    video.delete()
                    UploadFile.videoPayload(context, returned, context.contentResolver.getType(returned))
                }
                else -> null
            }
        }
    }

    when (val s = step) {
        UploadStep.Menu -> DropdownMenu(expanded = attachment == null, onDismissRequest = ::finish) {
            val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            Item("Pick an emoji", Icons.Outlined.EmojiEmotions) { finish(); onEmoji() }
            Item("File Uploads", Icons.Outlined.CloudUpload) { step = UploadStep.Uploads }
            Item("Text Snippets", Icons.Outlined.Description) { step = UploadStep.Snippets }
            Item("Start a Text Snippet", Icons.Outlined.EditNote) { step = UploadStep.SnippetEditor() }
            Item("IRC Art saves", Icons.Outlined.PhotoLibrary) { step = UploadStep.Saves }
            Item("Transfers (${uploads.active.size})", Icons.Outlined.CloudUpload) {
                uploads.showing = true
                finish()
            }
            Item("Paste files or image", Icons.Outlined.Folder) {
                val input = AttachmentInput.from(context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip)
                if (input == null) notice = "No files or image on the clipboard" to null else attach(input)
            }
            MenuSeparator()
            Item("Choose Document", Icons.Outlined.Folder) {
                step = UploadStep.Picking
                documentPicker.launch(arrayOf("*/*"))
            }
            Item("Choose Photo or Video", Icons.Outlined.PhotoLibrary) {
                step = UploadStep.Picking
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            if (hasCamera) {
                Item("Take Photo or Video", Icons.Outlined.PhotoCamera) {
                    step = UploadStep.Picking
                    val files = UploadFile.cacheFile(context, "jpg") to UploadFile.cacheFile(context, "mp4")
                    cameraFiles = files
                    camera.launch(cameraIntent(context, files.first, files.second))
                }
            }
        }
        UploadStep.Picking -> Unit
        is UploadStep.Confirm -> PageSheet(onDismiss = ::finish) {
            UploadConfirmScreen(s.batch, uploads, ::finish, onSend = {
                onClear(initialDraft)
                uploads.confirm(s.batch)
                finish()
            }, onArt = {
                val entry = s.batch.entries.single()
                uploads.discard(entry, keepFile = true)
                step = UploadStep.Art(entry.payload)
            })
        }
        is UploadStep.Art -> ArtEditor(media, client, buffer, s.payload, null, onBack = { show(listOf(s.payload)) }, onClose = ::finish)
        UploadStep.Saves -> ArtLibrary(media, client, buffer, onInsert, ::finish)
        is UploadStep.SnippetEditor ->
            SnippetEditorScreen(client, buffer, media, s.body, ::finish, onSent = { onClear(initialDraft) }, initialName = s.name)
        UploadStep.Snippets, UploadStep.Uploads -> PageSheet(onDismiss = ::finish) {
            UploadsScreen(media, ::finish, onInsert, initialText = step == UploadStep.Snippets)
        }
    }

    notice?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { notice = null; finish() },
            title = { Text(title) },
            text = message?.let { { AlertMessage(it) } },
            confirmButton = { TextButton(onClick = { notice = null; finish() }) { Text("OK") } },
        )
    }
}

@Composable
private fun Item(title: String, icon: ImageVector, onClick: () -> Unit) =
    DropdownMenuItem(text = { Text(title) }, onClick = onClick, leadingIcon = { Icon(icon, contentDescription = null) })


/**
 * The system camera, photo or video: a chooser over `ACTION_IMAGE_CAPTURE` with `ACTION_VIDEO_CAPTURE` beside it,
 * each writing to its own cache file through the app's FileProvider (no CAMERA permission: the camera app owns it).
 */
private fun cameraIntent(context: Context, photo: File, video: File): Intent {
    val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
    fun capture(action: String, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, authority, file)
        return Intent(action)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("", uri) }
    }
    val photoIntent = capture(MediaStore.ACTION_IMAGE_CAPTURE, photo)
    val videoIntent = capture(MediaStore.ACTION_VIDEO_CAPTURE, video)
    return Intent.createChooser(photoIntent, "Take Photo or Video")
        .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(videoIntent))
}
