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
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.data.diagnostics.AppLog as Log
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcLockDecision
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
import com.kevinpostal.fiberirc.ui.media.SnippetsScreen
import com.kevinpostal.fiberirc.ui.media.UploadConfirmScreen
import com.kevinpostal.fiberirc.ui.media.UploadsScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An upload to [buffer] under way, or failed while [error] is set. */
@Stable
class Upload internal constructor(
    internal val client: IrcClient,
    internal val buffer: IrcBuffer,
    val payload: UploadPayload,
    internal val message: String,
) {
    var progress by mutableFloatStateOf(0f)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set
}

/**
 * The session's uploads, one per buffer. They run on [scope], so leaving the chat doesn't stop one: its composer shows
 * the progress, or the failure, when it is back. A finished upload's link is sent to its buffer as `"<message> <url>"`.
 */
@Stable
class Uploads(private val media: MediaApi, private val scope: CoroutineScope) {
    private val running = mutableStateMapOf<IrcBuffer, Upload>()

    operator fun get(buffer: IrcBuffer): Upload? = running[buffer]

    /** An upload is on its way. A failed one waiting for Try Again doesn't count, nor one whose screen is gone. */
    val anyRunning: Boolean get() = scope.isActive && running.values.any { it.error == null }

    fun start(client: IrcClient, buffer: IrcBuffer, payload: UploadPayload, message: String) {
        val upload = Upload(client, buffer, payload, message)
        running[buffer] = upload
        send(upload)
    }

    fun retry(upload: Upload) {
        upload.progress = 0f
        upload.error = null
        send(upload)
    }

    fun discard(upload: Upload) {
        running.remove(upload.buffer, upload)
        upload.payload.file.delete()
    }

    private fun send(upload: Upload) {
        val payload = upload.payload
        scope.launch {
            media.upload(payload.file, payload.filename, payload.mime, upload.client.settings.networkId, upload.buffer.name) {
                upload.progress = it.toFloat()
            }.onSuccess { result ->
                upload.client.sendInput(UploadFile.message(upload.message, result.url), upload.buffer)
                discard(upload)
            }.onFailure { error ->
                val text = error.message ?: error.javaClass.simpleName
                Log.e(TAG, "Upload failed: $text")
                upload.error = text
            }
        }
    }
}

/** "Upload failed", offering Try Again. */
@Composable
fun UploadFailedDialog(uploads: Uploads, upload: Upload) {
    val error = upload.error ?: return
    AlertDialog(
        onDismissRequest = { uploads.discard(upload) },
        title = { Text("Upload failed") },
        text = { AlertMessage(error) },
        dismissButton = { TextButton(onClick = { uploads.discard(upload) }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { uploads.retry(upload) }) { Text("Try Again") } },
    )
}

/** Where the upload flow is. */
private sealed interface UploadStep {
    data object Menu : UploadStep

    /** A picker or the camera is up, or a picked file is being read and encoded. */
    data object Picking : UploadStep

    /** The picked file's name and message, before it uploads. */
    data class Confirm(val payload: UploadPayload) : UploadStep

    data object SnippetEditor : UploadStep
    data object Snippets : UploadStep
    data object Uploads : UploadStep
}

/**
 * The composer's upload menu, anchored at the button it is placed beside (ports `UploadActionSheet`,
 * `ios/UI/Actions/UploadActionSheet.swift`; IRCCloud `MainViewController` `:4861-4916`): Take Photo or Video (with a
 * camera), Choose Photo or Video, Choose Document, Start a Text Snippet, Text Snippets, File Uploads, the first nearest
 * the button. A picked file goes through [UploadConfirmScreen] (name and message), then to [uploads]. A file over 50 MB
 * is refused ("File too large (max 50 MB)"). Videos are named `VID_<yyyyMMdd_HHmmss>.<ext>`; GIFs go as they are; other
 * photos (HEIC included) as JPEG at 0.8 with the longest side capped by Settings → Photo Size ([DeviceSettingsStore]
 * `photoMaxDimension`, 0 = original).
 *
 * Shown while the caller's flag is set; [onDismiss] clears it once the whole flow is over.
 */
@Composable
fun UploadActionSheet(
    client: IrcClient,
    buffer: IrcBuffer,
    media: MediaApi,
    uploads: Uploads,
    deviceSettings: DeviceSettingsStore,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<UploadStep>(UploadStep.Menu) }
    var notice by remember { mutableStateOf<Pair<String, String?>?>(null) }
    /** The camera's two possible outputs (photo, video), created when it opens. */
    var cameraFiles by remember { mutableStateOf<Pair<File, File>?>(null) }
    /** The cache copy being shown; deleted when the flow ends without an upload. */
    var pending by remember { mutableStateOf<File?>(null) }

    fun finish() {
        pending?.delete()
        pending = null
        cameraFiles?.let { (p, v) -> p.delete(); v.delete() }
        onDismiss()
    }

    DisposableEffect(Unit) { onDispose { pending?.delete() } }

    /** Reads and encodes off the main thread; nothing picked ends here; a file over 50 MB is refused. */
    fun prepare(make: () -> UploadPayload?) {
        step = UploadStep.Picking
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(make) }
            result.fold(
                { payload ->
                    when {
                        payload == null -> finish()
                        UploadFile.isTooLarge(payload.size) -> {
                            payload.file.delete()
                            notice = "File too large (max 50 MB)" to null
                        }
                        else -> {
                            pending = payload.file
                            step = UploadStep.Confirm(payload)
                        }
                    }
                },
                { error ->
                    notice = if (error is FileTooLarge) {
                        "File too large (max 50 MB)" to null
                    } else {
                        "Couldn't read the file" to (error.message ?: error.javaClass.simpleName)
                    }
                },
            )
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult finish()
        val mime = context.contentResolver.getType(uri)
        val maxDimension = deviceSettings.settings.value.photoMaxDimension
        prepare {
            if (mime?.startsWith("video/") == true) {
                UploadFile.videoPayload(context, uri, mime)
            } else {
                UploadFile.photoPayload(context, uri, mime, maxDimension)
            }
        }
    }

    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult finish()
        prepare { UploadFile.documentPayload(context, uri) }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val (photo, video) = cameraFiles ?: return@rememberLauncherForActivityResult finish()
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult finish()
        val returned = result.data?.data
        val settings = deviceSettings.settings.value
        prepare {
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
        UploadStep.Menu -> DropdownMenu(expanded = true, onDismissRequest = ::finish) {
            val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            Item("File Uploads", Icons.Outlined.CloudUpload) { step = UploadStep.Uploads }
            Item("Text Snippets", Icons.Outlined.Description) { step = UploadStep.Snippets }
            Item("Start a Text Snippet", Icons.Outlined.EditNote) { step = UploadStep.SnippetEditor }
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
            UploadConfirmScreen(
                payload = s.payload,
                encrypted = client.lockDecision(buffer.name) != IrcLockDecision.OFF,
                onCancel = ::finish,
                onSend = { filename, message ->
                    // The upload owns the file now.
                    pending = null
                    uploads.start(
                        client, buffer,
                        s.payload.copy(filename = filename, mime = UploadFile.mimeType(filename, s.payload.mime)),
                        message,
                    )
                    finish()
                },
            )
        }
        UploadStep.SnippetEditor ->
            SnippetEditorScreen(client = client, buffer = buffer, media = media, initialBody = "", onDismiss = ::finish)
        UploadStep.Snippets -> PageSheet(onDismiss = ::finish) {
            SnippetsScreen(media = media, openLinksInApp = deviceSettings.settings.value.openLinksInApp, onBack = ::finish)
        }
        UploadStep.Uploads -> PageSheet(onDismiss = ::finish) { UploadsScreen(media = media, onBack = ::finish) }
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

private const val TAG = "FiberIRC.ui"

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
