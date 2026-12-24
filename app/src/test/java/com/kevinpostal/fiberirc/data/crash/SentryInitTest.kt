package com.kevinpostal.fiberirc.data.crash

import io.sentry.Breadcrumb
import io.sentry.JsonSerializer
import io.sentry.SentryEvent
import io.sentry.SentryOptions
import io.sentry.protocol.DebugImage
import io.sentry.protocol.DebugMeta
import io.sentry.protocol.Device
import io.sentry.protocol.Mechanism
import io.sentry.protocol.Message
import io.sentry.protocol.OperatingSystem
import io.sentry.protocol.Request
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace
import io.sentry.protocol.User
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentryInitTest {
    private fun frame(owner: String, call: String, ours: Boolean) = SentryStackFrame().apply {
        module = owner
        function = call
        filename = "/home/zoe/Chat.kt"
        lineno = 42
        isInApp = ours
        vars = mapOf("draft" to "secret")
    }

    private fun thrown(name: String, vararg frames: SentryStackFrame) = SentryException().apply {
        type = name
        value = "secret"
        mechanism = Mechanism().apply {
            type = "UncaughtExceptionHandler"
            isHandled = false
            data = mapOf("a" to "secret")
        }
        stacktrace = SentryStackTrace(frames.toList()).apply { registers = mapOf("x0" to "0x736563726574") }
    }

    /** A crash as the SDK hands it over, with everything it can know filled in. */
    private fun crash(vararg thrown: SentryException) = SentryEvent().apply {
        release = "com.kevinpostal.fiberirc@1.3.1+8"
        serverName = "secret"
        user = User().apply { id = "installation" }
        setTag("a", "secret")
        setExtra("a", "secret")
        message = Message().apply { formatted = "secret" }
        breadcrumbs = listOf(Breadcrumb("secret"))
        request = Request().apply { url = "https://ircfiber.com/secret" }
        contexts.setOperatingSystem(OperatingSystem().apply { name = "Android"; version = "16"; kernelVersion = "secret" })
        contexts.setDevice(Device().apply { model = "Pixel 9"; name = "Zoe's phone"; id = "installation"; locale = "secret" })
        exceptions = thrown.toList()
    }

    private fun json(event: SentryEvent) =
        StringWriter().also { JsonSerializer(SentryOptions()).serialize(SentryInit.report(event), it) }.toString()

    @Test
    fun `a crash keeps only what failed and where`() {
        val native = SentryStackFrame().apply {
            `package` = "/data/app/zoe/lib/arm64/liblivekit.so"
            imageAddr = "0x7000000000"
            instructionAddr = "0x7000001234"
        }
        val event = crash(thrown("IllegalStateException", frame("java.lang.Thread", "run", false), native))
        event.debugMeta = DebugMeta().apply {
            images = listOf("0x7000000000" to "/data/app/zoe/lib/arm64/liblivekit.so", "0x100" to "/system/lib64/secret.so")
                .map { (at, file) -> DebugImage().apply { type = "elf"; debugId = "id$at"; codeFile = file; imageAddr = at } }
        }
        val sent = json(event)
        for (kept in listOf("com.kevinpostal.fiberirc@1.3.1+8", "\"16\"", "Pixel 9", "IllegalStateException", "Chat.kt", "liblivekit.so", "+0x1234", "id0x7000000000"))
            assertTrue("$kept not in $sent", kept in sent)
        for (secret in listOf("secret", "zoe", "Zoe", "installation", "0x736563726574"))
            assertFalse("$secret in $sent", secret in sent)
    }

    @Test
    fun `crashes are told apart by where the app failed`() {
        val thread = frame("java.lang.Thread", "run", false)
        fun place(call: String) = SentryInit.report(
            // As a coroutine leaves it: a note without frames, the cause, then what Android wrapped around it.
            crash(thrown("DiagnosticCoroutineContextException"), thrown("NullPointerException", thread, frame("fiberirc.Chat", call, true), thread), thrown("RuntimeException", thread)),
        ).fingerprints

        assertEquals(listOf("RuntimeException", "fiberirc.Chat.send"), place("send"))
        assertNotEquals(place("send"), place("open"))
    }
}
