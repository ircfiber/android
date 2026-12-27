package com.kevinpostal.fiberirc.ui.actions

import android.os.SystemClock
import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcLockDecision
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.media.MediaApi
import com.kevinpostal.fiberirc.data.media.UploadFile
import com.kevinpostal.fiberirc.data.media.UploadPayload
import com.kevinpostal.fiberirc.data.media.UploadResult
import com.kevinpostal.fiberirc.data.media.preservedName
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun IrcClient.canPost(buffer: IrcBuffer) = state == IrcState.CONNECTED &&
    buffer.kind != IrcBufferKind.SERVER && this.buffer(buffer.name) === buffer &&
    (buffer.kind != IrcBufferKind.CHANNEL || activeChannel(buffer))

/** The destination never follows the visible chat. Only the first successful post consumes the caption. */
internal class Batch(val client: IrcClient, val buffer: IrcBuffer, draft: String, val messenger: Boolean,
                     val insert: (String) -> Boolean) {
    var caption by mutableStateOf(draft)
    var confirmed = false
    var posted = false
    val entries = mutableStateListOf<Transfer>()
}

internal class Transfer(val batch: Batch, val payload: UploadPayload) {
    var name by mutableStateOf(payload.filename)
    var gif by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var status by mutableStateOf("Waiting")
    var lastProgress by mutableLongStateOf(0L)
    var error by mutableStateOf<String?>(null)
    var remote: UploadResult? = null
    var job: Job? = null
    var withdrawn = false
    var converting = false
    var converted = false
    var ready = false
}

@Stable
class Uploads(private val media: MediaApi, private val scope: CoroutineScope) {
    private val permits = Semaphore(3)
    // Staging starts before confirmation, and a discarded upload may still need server cleanup.
    private var inFlight = 0
    internal val anyRunning: Boolean get() = inFlight != 0
    internal val active = mutableStateListOf<Transfer>()
    internal var showing by mutableStateOf(false)
    internal var notice by mutableStateOf<String?>(null)
    internal var failed by mutableStateOf<Transfer?>(null)

    internal fun stage(client: IrcClient, buffer: IrcBuffer, draft: String, files: List<UploadPayload>,
                       messenger: Boolean, insert: (String) -> Boolean): Batch {
        val batch = Batch(client, buffer, draft, messenger, insert)
        for (file in files) {
            val transfer = Transfer(batch, file)
            batch.entries.add(transfer)
            // A protected conversation requires disclosure before the file leaves the device.
            if (client.lockDecision(buffer.name) == IrcLockDecision.OFF) run(transfer)
        }
        return batch
    }

    internal fun confirm(batch: Batch) {
        batch.confirmed = true
        active.addAll(batch.entries)
        for (entry in batch.entries.toList()) {
            if (entry.error != null) failed = entry else if (entry.job?.isActive != true) run(entry)
        }
    }

    internal fun retry(entry: Transfer) {
        if (failed === entry) failed = null
        if (!entry.withdrawn && entry.job?.isActive != true) run(entry)
    }

    private fun launchTransfer(task: suspend () -> Unit): Job = scope.launch {
        inFlight++
        try {
            task()
        } finally {
            inFlight--
        }
    }

    private suspend fun withdraw(id: String) {
        media.deleteUpload(id).onFailure { notice = "Couldn’t remove the unposted upload: ${it.message}" }
    }

    internal fun discard(entry: Transfer, keepFile: Boolean = false, flush: Boolean = true) {
        if (entry.withdrawn) return
        entry.withdrawn = true
        if (failed === entry) failed = null
        active.remove(entry)
        val batch = entry.batch
        batch.entries.remove(entry)
        if (flush && batch.confirmed) deliver(batch)
        if (batch.confirmed && !batch.posted && batch.entries.isEmpty() && batch.buffer.draft.isEmpty()) {
            batch.buffer.draft = batch.caption
        }
        // Don't abort a POST after its bytes left: wait for the id so the new record can be withdrawn.
        if (entry.converting) entry.job?.cancel()
        launchTransfer {
            entry.job?.join()
            if (!keepFile) entry.payload.file.delete()
            entry.remote?.let { withdraw(it.id) }
        }
    }

    /** Wait for this round to settle, preserve picker order, and never repeat the caption on subset retries. */
    private fun deliver(batch: Batch) {
        if (batch.entries.any { !it.ready && it.error == null }) return
        val ready = batch.entries.filter { it.ready }
        if (ready.isEmpty()) return
        val caption = if (batch.posted) "" else batch.caption.replace(Regex("[\\r\\n]+"), " ")
        val message = UploadFile.message(caption, ready.joinToString(" ") { checkNotNull(it.remote).url })
        val client = batch.client
        val buffer = batch.buffer
        if (buffer.kind == IrcBufferKind.SERVER) {
            if (!batch.insert(message)) buffer.draft = UploadFile.message(buffer.draft, message)
        } else if (!client.canPost(buffer) || batch.messenger && client.lockDecision(buffer.name) != IrcLockDecision.OFF) {
            for (entry in ready) {
                entry.ready = false
                entry.error = "Reopen an available chat with ${buffer.name} to post this file."
            }
            if (!showing) failed = ready.first()
            return
        } else client.sendMessage(message, buffer, action = false)
        batch.posted = true
        for (entry in ready) {
            active.remove(entry)
            batch.entries.remove(entry)
            entry.payload.file.delete()
        }
    }

    private fun run(t: Transfer) {
        t.error = null
        t.job = launchTransfer {
            val batch = t.batch
            val payload = t.payload
            val client = batch.client
            fun fail(reason: String) {
                t.error = reason
                if (batch.confirmed && !t.withdrawn && !showing) failed = t
                if (batch.confirmed && !t.withdrawn) deliver(batch)
            }
            if (t.remote == null) permits.withPermit {
                if (t.withdrawn) return@launchTransfer
                if (batch.messenger && (!client.canPost(batch.buffer) || client.lockDecision(batch.buffer.name) != IrcLockDecision.OFF)) {
                    fail("Messenger uploads require an available, unencrypted conversation.")
                    return@launchTransfer
                }
                if (!batch.confirmed && client.lockDecision(batch.buffer.name) != IrcLockDecision.OFF) return@launchTransfer
                t.status = "Uploading"
                t.progress = 0f
                t.lastProgress = SystemClock.elapsedRealtime()
                t.remote = media.upload(payload.file, payload.filename, payload.mime, client.settings.networkId, batch.buffer.name) {
                    if (it >= 1 || it - t.progress >= .005) {
                        t.progress = it.toFloat()
                        t.lastProgress = SystemClock.elapsedRealtime()
                    }
                }.getOrElse { fail(it.message ?: "Upload failed"); return@launchTransfer }
            }
            t.status = "Ready"
            if (t.withdrawn || !batch.confirmed) return@launchTransfer
            var result = checkNotNull(t.remote)
            val name = preservedName(payload.filename, t.name)
            if (!t.converted && name != payload.filename && name != result.name) {
                t.status = "Renaming"
                media.library.rename(result.id, name).getOrElse { fail(it.message ?: "Rename failed"); return@launchTransfer }
                result = result.copy(name = name)
                t.remote = result
            }
            if (t.withdrawn) return@launchTransfer
            if (t.gif) {
                t.converting = true
                t.status = "Encoding GIF"
                val converted = try {
                    media.library.convert(result.id) { t.status = it.status() }
                } finally { t.converting = false }
                if (t.withdrawn) return@launchTransfer
                converted.onSuccess { gif ->
                    t.converted = true
                    val original = result
                    result = UploadResult(gif.id, gif.url, gif.url, gif.name, gif.size)
                    t.remote = result
                    if (original.id != gif.id) withdraw(original.id)
                }.onFailure { notice = "Couldn’t convert ${t.name} to GIF. Using the original: ${it.message}" }
                t.gif = false
            }
            if (t.withdrawn) return@launchTransfer
            t.ready = true
            t.status = "Ready"
            deliver(batch)
        }
    }
}
