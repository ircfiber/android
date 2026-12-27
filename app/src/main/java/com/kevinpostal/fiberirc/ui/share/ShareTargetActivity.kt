package com.kevinpostal.fiberirc.ui.share

import android.content.Context
import android.content.Intent
import android.content.LocusId
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.lifecycleScope
import com.kevinpostal.fiberirc.FiberIrcApp
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.api.CookieJarStore
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.e2ee.E2eeDraftContinuation
import com.kevinpostal.fiberirc.data.e2ee.E2eeExternalAccount
import com.kevinpostal.fiberirc.data.e2ee.E2eeExternalGate
import com.kevinpostal.fiberirc.data.e2ee.E2eeExternalSend
import com.kevinpostal.fiberirc.data.diagnostics.AppLog as Log
import com.kevinpostal.fiberirc.data.media.FileTooLarge
import com.kevinpostal.fiberirc.data.media.MediaApi
import com.kevinpostal.fiberirc.data.media.UploadFile
import com.kevinpostal.fiberirc.data.prefs.DeviceIdentity
import com.kevinpostal.fiberirc.data.prefs.ShareTarget
import com.kevinpostal.fiberirc.data.prefs.ShareTargetsStore
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.foldedContains
import com.kevinpostal.fiberirc.ui.theme.FiberIrcTheme
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A shared file, copied into the cache dir (the sender's grant on the Uri ends with this activity). */
internal data class SharedFile(val file: File, val name: String, val mime: String, val thumbnail: Bitmap?)

/** The pure parts of the share form (ports `ShareFormViewController`'s rules, `ShareViewController.swift:178-246`). */
internal object ShareForm {
    /**
     * The conversation Direct Share picked: `"<networkId>:<buffer>"` (the conversation shortcut id / LocusId,
     * buffer lower-cased), split at the first colon, buffer compared case-insensitively (`preselected`).
     */
    fun preselected(targets: List<ShareTarget>, conversationId: String?): ShareTarget? {
        val id = conversationId ?: return null
        val colon = id.indexOf(':')
        if (colon < 0) return null
        val network = id.substring(0, colon)
        val buffer = id.substring(colon + 1)
        return targets.firstOrNull { it.networkId == network && it.buffer.equals(buffer, ignoreCase = true) }
    }

    /** The shared texts and links, trimmed, empties and repeats dropped, joined by a space. */
    fun messageText(parts: List<String>): String =
        parts.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ")

    /** Buffer or network name contains the (whitespace-trimmed) query, case- and diacritic-insensitively. */
    fun filter(targets: List<ShareTarget>, query: String): List<ShareTarget> {
        val q = query.trim()
        if (q.isEmpty()) return targets
        return targets.filter { foldedContains(it.buffer, q) || foldedContains(it.networkName, q) }
    }

    /** Post: a target, something to send (a file or non-blank text), and nothing loading or sending. */
    fun canPost(selected: ShareTarget?, hasFile: Boolean, message: String, loading: Boolean, sending: Boolean): Boolean =
        selected != null && (hasFile || message.isNotBlank()) && !loading && !sending
}

/**
 * IRC Fiber in the system share sheet (ports `FiberIRCShare/ShareViewController.swift`): shared text, a link, or one
 * photo, video or file goes to a channel or conversation. The file is uploaded to ircfiber.com (POST /api/upload) and
 * its link sent after the message (POST /api/networks/<id>/messages) — only for a target [E2eeExternalSend.check]
 * finds positively unencrypted. Any other target gets a sealed pending draft (the upload's link plus the text) that
 * this sheet hands to the main app ([E2eeDraftContinuation]) for an explicit, encrypted Send. The buffers are the
 * ones the app published ([ShareTargetsStore], pinned and recent first); a conversation the share sheet's Direct
 * Share row picked ([ShortcutManagerCompat.EXTRA_SHORTCUT_ID] / [Intent.EXTRA_LOCUS_ID]) is preselected, else the
 * first target.
 *
 * `ACTION_SEND` and `ACTION_SEND_MULTIPLE` accept text and up to ten attachments.
 * Same process as the app, so it uses the app's [Deps] graph: the shared cookie jar
 * (one in-memory [CookieJarStore]), this install's [DeviceIdentity], [SiteApi], [MediaApi] and the published
 * [ShareTargetsStore] targets.
 */
class ShareTargetActivity : ComponentActivity() {
    private lateinit var share: ShareSheetController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val deps = (application as FiberIrcApp).deps
        share = ShareSheetController(
            this,
            deps.media,
            E2eeExternalSend(this, deps.api),
            deps.shareTargets.targets,
            lifecycleScope,
            continueInApp = { draftId ->
                // A foreground activity may start the app: the draft opens in its buffer for an explicit Send.
                startActivity(E2eeDraftContinuation.intent(this, draftId))
                setResult(RESULT_OK)
                finish()
            },
        ) { sent ->
            setResult(if (sent) RESULT_OK else RESULT_CANCELED)
            finish()
        }
        share.load(intent)
        val appearance = deps.displaySettings.appearance
        setContent {
            val look by appearance.collectAsState()
            FiberIrcTheme(look) { ShareSheet(share) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        share.dispose()
    }
}

/**
 * The share form's state, input and Post, owned by [ShareTargetActivity] (its [scope] is the activity's lifecycle
 * scope) but independent of it, so [ShareSheet] runs over any [E2eeExternalSend]/[MediaApi]/targets wiring. [finish]
 * ends the sheet: `true` once the message is posted, `false` on Cancel. [continueInApp] ends it with a sealed pending
 * draft the app must show for an explicit Send (an encrypted, pending or unknown target).
 */
internal class ShareSheetController(
    private val context: Context,
    private val media: MediaApi,
    private val external: E2eeExternalSend,
    val targets: StateFlow<List<ShareTarget>>,
    private val scope: CoroutineScope,
    private val continueInApp: (draftId: String) -> Unit,
    private val finish: (sent: Boolean) -> Unit,
) {
    var selected by mutableStateOf<ShareTarget?>(null)
    var message by mutableStateOf("")
    var query by mutableStateOf("")
    var files by mutableStateOf<List<SharedFile>>(emptyList())
        private set
    fun remove(file: SharedFile) {
        if (sending) return
        files = files - file
        file.file.delete()
    }
    var fileError by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var sending by mutableStateOf(false)
        private set
    var sendError by mutableStateOf<String?>(null)

    /** Asking before uploading a file for a target that may be encrypted: only its link would be encrypted. */
    var uploadDisclosure by mutableStateOf(false)
        private set
    private var uploadDisclosed = false

    private val copied = java.util.concurrent.ConcurrentLinkedQueue<File>()
    @Volatile private var destroyed = false

    /** Preselects the Direct Share conversation (else the first target) and reads [intent]'s shared item. */
    fun load(intent: Intent) {
        val current = targets.value
        selected = ShareForm.preselected(current, conversationId(intent)) ?: current.firstOrNull()
        loadInput(intent)
    }

    /** The sheet is gone: drop the cached copy of the shared file. */
    fun dispose() {
        destroyed = true
        copied.forEach { it.delete() }
    }

    // region Input

    /** The Direct Share conversation: the shortcut id, else (API 29+) the LocusId. */
    private fun conversationId(intent: Intent): String? {
        intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.let { return it }
        if (Build.VERSION.SDK_INT >= 29) {
            return IntentCompat.getParcelableExtra(intent, Intent.EXTRA_LOCUS_ID, LocusId::class.java)?.id
        }
        return null
    }

    /** Keep attachment order and copy while temporary URI grants are still valid. */
    private fun loadInput(intent: Intent) {
        val multiple = intent.action == Intent.ACTION_SEND_MULTIPLE
        val texts: List<String> = if (multiple) {
            intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.map { it.toString() }
                ?: listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT))
        } else {
            listOfNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
        }
        message = ShareForm.messageText(texts)
        val streams = if (multiple) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        val uris = streams.ifEmpty {
            intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
        }
        if (uris.isEmpty() || uris.size > 10 || uris.any { it.scheme != "content" }) {
            if (uris.isNotEmpty()) fileError = "Share up to 10 files from a document or photo provider."
            loading = false
            return
        }
        scope.launch {
            try {
                files = withContext(Dispatchers.IO) { uris.map(::copy) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileTooLarge) {
                fileError = e.message
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read the shared file: ${e.javaClass.simpleName}")
                fileError = "Couldn't read the shared file"
            } finally {
                loading = false
            }
        }
    }

    /** [uri]'s bytes in the cache dir, its name kept; images get a thumbnail. */
    private fun copy(uri: Uri): SharedFile {
        val resolver = context.contentResolver
        val (displayName, size) = UploadFile.describe(resolver, uri)
        if (size != null && UploadFile.isTooLarge(size)) throw FileTooLarge()
        val name = displayName?.takeIf { it.isNotBlank() } ?: "file"
        val mime = resolver.getType(uri) ?: UploadFile.mimeType(name, "application/octet-stream")
        val ext = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it != name } ?: "bin"
        val out = UploadFile.copyToCache(context, uri, ext)
        copied.add(out)
        if (destroyed) out.delete()
        val thumbnail = if (mime.startsWith("image/")) runCatching { UploadFile.decodeScaled(out, 288) }.getOrNull() else null
        return SharedFile(out, name, mime, thumbnail)
    }

    // endregion

    // region Send

    private sealed interface Outcome {
        data object Posted : Outcome
        data class Saved(val draftId: String) : Outcome
        data object NeedsUploadDisclosure : Outcome
    }

    fun send() {
        val target = selected ?: return
        if (sending) return
        sending = true
        val text = message.trim()
        val shared = files
        scope.launch {
            val result = post(target, text, shared)
            result.onSuccess { outcome ->
                when (outcome) {
                    Outcome.Posted -> {
                        shared.forEach { it.file.delete() }
                        finish(true)
                    }
                    is Outcome.Saved -> {
                        shared.forEach { it.file.delete() }
                        continueInApp(outcome.draftId)
                    }
                    Outcome.NeedsUploadDisclosure -> {
                        sending = false
                        uploadDisclosure = true
                    }
                }
            }.onFailure {
                sending = false
                sendError = it.message ?: "Something went wrong."
            }
        }
    }

    /** The user accepted that the file itself is uploaded without end-to-end encryption: upload and continue. */
    fun confirmUploadDisclosure() {
        uploadDisclosure = false
        uploadDisclosed = true
        send()
    }

    fun dismissUploadDisclosure() {
        uploadDisclosure = false
    }

    /**
     * Checks the target first. Positively unencrypted: upload (if any) then POST /api/networks/<id>/messages
     * `{"target","text"}`. Otherwise (after the upload disclosure, for a file): upload, then seal the text and link
     * as a pending draft — nothing is posted.
     */
    private suspend fun post(target: ShareTarget, message: String, shared: List<SharedFile>): Result<Outcome> {
        val gate = external.check(target.networkId, target.buffer)
        var draftAccount: E2eeExternalAccount? = null
        if (gate is E2eeExternalGate.ContinueInApp) {
            Log.i(TAG, "share continues in the app (${gate.reason})")
            draftAccount = gate.account ?: return Result.failure(IllegalStateException("Open IRC Fiber and sign in first."))
            if (shared.isNotEmpty() && !uploadDisclosed) return Result.success(Outcome.NeedsUploadDisclosure)
        }
        var text = message
        val ids = ArrayList<String>()
        for (file in shared) {
            val upload = media.upload(file.file, file.name, file.mime, target.networkId, target.buffer)
                .getOrElse { error ->
                    ids.forEach { media.deleteUpload(it) }
                    return Result.failure(error)
                }
            ids += upload.id
            text = UploadFile.message(text, upload.url)
        }
        if (gate is E2eeExternalGate.Plaintext) {
            return external.postPlaintext(gate, text, replyTo = null).map { Outcome.Posted }
        }
        return try {
            Result.success(Outcome.Saved(external.saveDraft(checkNotNull(draftAccount), target.networkId, target.buffer, text, null).id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the share draft: ${e.javaClass.simpleName}")
            Result.failure(IllegalStateException("Couldn't save the message securely."))
        }
    }

    fun cancel() = finish(false)

    // endregion

    private companion object {
        const val TAG = "FiberIRC.share"
    }
}

/** The sheet over the sending app: Cancel / Post, the message (and file preview), then the searchable targets. */
@Composable
internal fun ShareSheet(share: ShareSheetController) {
    val colors = LocalFiberIrcColors.current
    val targets by share.targets.collectAsState()
    val query = share.query
    val rows = remember(targets, query) { ShareForm.filter(targets, query) }
    val sending = share.sending
    val canPost = share.fileError == null && ShareForm.canPost(share.selected, share.files.isNotEmpty(), share.message, share.loading, sending)

    Column(Modifier.fillMaxSize().background(colors.groupedBackground).navigationBarsPadding()) {
        NavBar(
            title = "IRC Fiber",
            leading = { NavTextButton("Cancel", share::cancel, enabled = !sending) },
            trailing = {
                if (sending) {
                    Box(Modifier.size(64.dp, 40.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp))
                    }
                } else {
                    NavTextButton("Post", share::send, enabled = canPost, prominent = true)
                }
            },
            below = {
                SearchField(
                    value = query,
                    onValueChange = { share.query = it },
                    placeholder = "Search channels and conversations",
                    modifier = Modifier.padding(start = Grid.margin, end = Grid.margin, bottom = Grid.gutter),
                )
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(Grid.margin),
            horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
        ) {
            OutlinedTextField(
                value = share.message,
                onValueChange = { share.message = it },
                modifier = Modifier.weight(1f).testTag("shareMessage"),
                placeholder = { Text("Message") },
                minLines = 3,
                maxLines = 5,
                enabled = !sending,
            )
            val file = share.files.firstOrNull()
            val thumbnail = file?.thumbnail
            when {
                share.loading -> Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
                thumbnail != null -> Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = file.name,
                    modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        if (share.files.isNotEmpty()) {
            androidx.compose.foundation.lazy.LazyRow {
                items(share.files.size) { index ->
                    val file = share.files[index]
                    TextButton(onClick = { share.remove(file) }, enabled = !sending) { Text("Remove ${file.name}") }
                }
            }
        }
        share.fileError?.let {
            Text(
                it,
                Modifier.padding(horizontal = Grid.margin).padding(bottom = Grid.gutter),
                color = colors.offlineError,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (targets.isEmpty()) {
            Text(
                "Open IRC Fiber and sign in first.",
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                textAlign = TextAlign.Center,
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().testTag("shareTargets")) {
                items(rows, key = { "${it.networkId}:${it.buffer}" }) { target ->
                    TargetRow(target, target == share.selected, enabled = !sending) { share.selected = target }
                    Separator()
                }
            }
        }
    }
    share.sendError?.let { error ->
        AlertDialog(
            onDismissRequest = { share.sendError = null },
            title = { Text("Couldn't send") },
            text = { AlertMessage(error) },
            confirmButton = { TextButton(onClick = { share.sendError = null }) { Text("OK") } },
        )
    }
    if (share.uploadDisclosure) {
        AlertDialog(
            onDismissRequest = share::dismissUploadDisclosure,
            title = { Text("The file isn't end-to-end encrypted") },
            text = {
                AlertMessage(
                    "This conversation may be end-to-end encrypted. Only your message and the file's link will be " +
                        "encrypted — the file itself is uploaded to ircfiber.com without end-to-end encryption. " +
                        "IRC Fiber then opens so you can send it.",
                )
            },
            confirmButton = { TextButton(onClick = share::confirmUploadDisclosure) { Text("Upload") } },
            dismissButton = { TextButton(onClick = share::dismissUploadDisclosure) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TargetRow(target: ShareTarget, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalFiberIrcColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(target.buffer, color = colors.textPrimary, style = MaterialTheme.typography.bodyLarge)
            Text(target.networkName, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        if (checked) Icon(Icons.Default.Check, contentDescription = "Selected", tint = colors.accent)
    }
}
