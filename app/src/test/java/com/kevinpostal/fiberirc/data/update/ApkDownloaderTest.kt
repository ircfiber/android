package com.kevinpostal.fiberirc.data.update

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class ApkDownloaderTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var server: MockWebServer
    private lateinit var directory: File
    private var identity: ApkIdentity? = ApkIdentity(ApkReleaseClient.APPLICATION_ID, CODE.toLong())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        directory = File(folder.root, "updates")
    }

    @After
    fun tearDown() = server.shutdown()

    private fun downloader() = ApkDownloader(ApkReleaseClient.plainHttpClient(), directory) { identity }

    private suspend fun download(file: ApkFile = FILE, progress: (Long) -> Unit = {}) =
        downloader().download(server.url("/app.apk").toString(), CODE, file, progress)

    private fun body(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))

    @Test
    fun aCompleteDownloadIsVerifiedAndKept() = runTest {
        server.enqueue(body(APK))

        val apk = download()

        assertArrayEquals(APK, apk.readBytes())
        assertEquals(apk, downloader().ready(CODE, FILE))
        assertNull(server.takeRequest().getHeader("Range"))
        assertEquals("nothing is fetched twice", apk, download())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun anInterruptedDownloadContinuesAfterTheBytesItHas() = runTest {
        val cut = APK.size / 3
        // The connection drops after a third of the body.
        server.enqueue(
            MockResponse().setBody(Buffer().write(APK, 0, cut)).setHeader("Content-Length", APK.size)
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )
        try {
            download()
            fail("an interrupted transfer must not count as downloaded")
        } catch (e: ApkRejectedException) {
            throw AssertionError("an interruption is not a rejection", e)
        } catch (e: IOException) {
            // expected
        }
        assertNull(downloader().ready(CODE, FILE))
        assertEquals(cut.toLong(), downloader().partial(CODE))

        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $cut-${APK.size - 1}/${APK.size}")
                .setBody(Buffer().write(APK, cut, APK.size - cut)),
        )
        val reported = ArrayList<Long>()
        val apk = download { reported += it }

        server.takeRequest()
        assertEquals("bytes=$cut-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(APK, apk.readBytes())
        assertEquals(APK.size.toLong(), reported.last())
    }

    @Test
    fun aServerThatIgnoresTheRangeStartsOver() = runTest {
        directory.mkdirs()
        File(directory, "$CODE.apk.part").writeBytes(ByteArray(100) { 7 })
        server.enqueue(body(APK))

        assertArrayEquals(APK, download().readBytes())
    }

    @Test
    fun aWrongDigestIsRejectedAndDeleted() = runTest {
        server.enqueue(body(APK.copyOf().also { it[10] = (it[10] + 1).toByte() }))

        rejected { download() }

        assertNull(downloader().ready(CODE, FILE))
        assertEquals("the next attempt starts from nothing", 0L, downloader().partial(CODE))
    }

    @Test
    fun moreBytesThanTheReleaseHasAreRejected() = runTest {
        server.enqueue(body(APK + APK))

        rejected { download() }
        assertEquals(0L, downloader().partial(CODE))
    }

    @Test
    fun anotherPackageOrVersionIsRejected() = runTest {
        for (wrong in listOf(ApkIdentity("com.example.other", CODE.toLong()), ApkIdentity(ApkReleaseClient.APPLICATION_ID, CODE - 1L), null)) {
            identity = wrong
            server.enqueue(body(APK))
            rejected { download() }
            assertNull(downloader().ready(CODE, FILE))
        }
    }

    @Test
    fun olderDownloadsAreRemoved() = runTest {
        directory.mkdirs()
        val old = File(directory, "${CODE - 1}.apk").apply { writeBytes(APK) }
        val oldPart = File(directory, "${CODE - 2}.apk.part").apply { writeBytes(APK) }
        server.enqueue(body(APK))

        val apk = download()

        assertFalse(old.exists())
        assertFalse(oldPart.exists())
        downloader().discard(null)
        assertFalse("an installed version leaves nothing behind", apk.exists())
    }

    private suspend fun rejected(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: ApkRejectedException) {
            return
        }
        fail("expected the download to be rejected")
    }

    private companion object {
        const val CODE = 12
        val APK = ByteArray(300_000) { (it * 31).toByte() }
        val FILE = ApkFile(
            APK.size.toLong(),
            MessageDigest.getInstance("SHA-256").digest(APK).joinToString("") { "%02x".format(it) },
        )
    }
}
