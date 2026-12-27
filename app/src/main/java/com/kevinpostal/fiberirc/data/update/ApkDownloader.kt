package com.kevinpostal.fiberirc.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** The package and version code an APK file declares. */
data class ApkIdentity(val packageName: String, val versionCode: Long)

/** The downloaded bytes are not the release: wrong size, digest, package or version. The file is gone. */
class ApkRejectedException(message: String) : IOException(message)

/**
 * Downloads a release's APK into [directory] (under `cacheDir`, which Android may empty at any time). An
 * interrupted download leaves its bytes in `<code>.apk.part` and the next one continues after them with a Range
 * request. Only a file with the release's size and SHA-256 that [identify] reads as this package at that version
 * code is renamed to `<code>.apk`; everything else here is unverified.
 *
 * [client] is the plain update client; the whole-call timeout it carries for metadata is lifted, since an APK takes
 * longer than any fixed deadline on a slow network. Connect and read timeouts stay.
 */
class ApkDownloader(
    client: OkHttpClient,
    private val directory: File,
    private val identify: (File) -> ApkIdentity?,
) {
    private val client = client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build()

    /** The verified download of [versionCode], when it is still here. */
    fun ready(versionCode: Int, file: ApkFile): File? =
        verified(versionCode).takeIf { it.isFile && it.length() == file.size }

    /** How much of [versionCode] an interrupted download left behind. */
    fun partial(versionCode: Int): Long = part(versionCode).length()

    /** Deletes every download except those of [keep]: older versions, and all of them once one is installed. */
    fun discard(keep: Int? = null) {
        val kept = keep?.let { setOf(verified(it).name, part(it).name) }.orEmpty()
        directory.listFiles()?.forEach { if (it.name !in kept) it.delete() }
    }

    /**
     * The verified APK of [versionCode], fetching what is missing from [url]. [progress] gets the bytes on disk, from
     * a network thread. Throws [ApkRejectedException] for a wrong file and [IOException] for an interrupted
     * transfer, whose bytes are kept.
     */
    suspend fun download(url: String, versionCode: Int, file: ApkFile, progress: (Long) -> Unit): File =
        withContext(Dispatchers.IO) {
            ready(versionCode, file)?.let { return@withContext it }
            directory.mkdirs()
            discard(keep = versionCode)
            val part = part(versionCode)
            if (part.length() > file.size) part.delete()
            val have = part.length()
            if (have < file.size) {
                val request = Request.Builder().url(url).get().apply {
                    if (have > 0) header("Range", "bytes=$have-")
                }.build()
                client.newCall(request).awaitInto(part, have, file.size, progress)
            }
            if (sha256(part) != file.sha256) reject(part, "the download's SHA-256 is not the release's")
            val identity = identify(part)
            if (identity == null || identity.packageName != ApkReleaseClient.APPLICATION_ID ||
                identity.versionCode != versionCode.toLong()
            ) {
                reject(part, "the download is not ${ApkReleaseClient.APPLICATION_ID} at version code $versionCode")
            }
            val verified = verified(versionCode)
            verified.delete()
            if (!part.renameTo(verified)) throw IOException("the verified download could not be kept")
            verified
        }

    private fun verified(versionCode: Int) = File(directory, "$versionCode.apk")

    private fun part(versionCode: Int) = File(directory, "$versionCode.apk.part")

    private fun reject(part: File, why: String): Nothing {
        part.delete()
        throw ApkRejectedException(why)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512 * 1024L
    }

    /**
     * Writes the response into [part] on OkHttp's callback thread, so cancelling the coroutine cancels the transfer
     * mid-body. A 206 that continues at [have] is appended; a 200 replaces what was there; a server that can no
     * longer satisfy the range (416) costs the partial file.
     */
    private suspend fun Call.awaitInto(part: File, have: Long, size: Long, progress: (Long) -> Unit) {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { cancel() } }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val written = runCatching { response.use { write(it, part, have, size, progress) } }
                    if (cont.isActive) cont.resumeWith(written)
                }
            })
        }
    }

    private fun write(response: Response, part: File, have: Long, size: Long, progress: (Long) -> Unit) {
        val resumed = response.code == 206 && have > 0 &&
            response.header("Content-Range")?.startsWith("bytes $have-") == true
        if (!resumed && response.code != 200) {
            if (response.code == 416) part.delete()
            throw IOException("HTTP ${response.code} from ${response.request.url.redact()}")
        }
        val body = response.body ?: throw IOException("empty response body")
        var total = if (resumed) have else 0L
        var reported = total
        FileOutputStream(part, resumed).use { out ->
            val buffer = ByteArray(BUFFER_BYTES)
            val input = body.byteStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > size) {
                    out.close()
                    reject(part, "the download is larger than the release's $size bytes")
                }
                out.write(buffer, 0, read)
                if (total - reported >= PROGRESS_STEP_BYTES) {
                    reported = total
                    progress(total)
                }
            }
        }
        if (total < size) throw IOException("the download ended after $total of $size bytes")
        progress(total)
    }
}
