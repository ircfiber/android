package com.kevinpostal.fiberirc.data.crash

import android.content.Context
import com.kevinpostal.fiberirc.BuildConfig
import io.sentry.SentryEvent
import io.sentry.android.core.SentryAndroid
import io.sentry.protocol.DebugImage
import io.sentry.protocol.DebugMeta
import io.sentry.protocol.Device
import io.sentry.protocol.Mechanism
import io.sentry.protocol.OperatingSystem
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace

/**
 * Crash reports to Bugsink, through the gateway's reverse proxy (ircfiber-infra api/rest.d sentryIngestProxy): what
 * failed, where, and on which versions. Release builds only; a blank `BuildConfig.SENTRY_DSN` leaves the SDK inert.
 * Call once from `FiberIrcApp.onCreate`.
 */
object SentryInit {
    fun start(context: Context) {
        if (BuildConfig.SENTRY_DSN.isBlank()) return
        SentryAndroid.init(context) { options ->
            options.dsn = BuildConfig.SENTRY_DSN
            options.environment = "production"
            // Crashes only: no usage, timings or trail of actions.
            options.isEnableAutoSessionTracking = false
            options.enableAllAutoBreadcrumbs(false)
            options.maxBreadcrumbs = 0
            options.isSendClientReports = false
            options.setBeforeSend { event, _ -> report(event) }
        }
    }

    /**
     * A new event with only the fields below. Whatever else the SDK collects, now or after an update, stays on the
     * phone. The text of an exception can quote a message, so it stays too.
     */
    internal fun report(event: SentryEvent): SentryEvent {
        val exceptions = event.exceptions.orEmpty().map(::exception)
        val images = exceptions.flatMap { it.stacktrace?.frames.orEmpty() }.mapNotNullTo(HashSet()) { it.imageAddr }
        return SentryEvent().apply {
            eventId = event.eventId
            timestamp = event.timestamp
            level = event.level
            platform = event.platform
            release = event.release
            environment = event.environment
            sdk = event.sdk
            event.contexts.operatingSystem?.let { source ->
                contexts.setOperatingSystem(OperatingSystem().apply {
                    name = source.name
                    version = source.version
                    build = source.build
                })
            }
            event.contexts.device?.let { source ->
                contexts.setDevice(Device().apply {
                    manufacturer = source.manufacturer
                    model = source.model
                })
            }
            this.exceptions = exceptions
            debugMeta = DebugMeta().apply {
                this.images = event.debugMeta?.images.orEmpty().filter { it.imageAddr in images }.map(::image)
            }
            // Bugsink groups by type and message alone, which would merge every crash of one type.
            fingerprints = listOfNotNull(exceptions.lastOrNull()?.type, site(exceptions))
        }
    }

    private fun exception(source: SentryException) = SentryException().apply {
        type = source.type
        module = source.module
        mechanism = source.mechanism?.let { from ->
            Mechanism().apply {
                type = from.type
                isHandled = from.isHandled
            }
        }
        stacktrace = source.stacktrace?.frames?.let { frames -> SentryStackTrace(frames.map(::frame)) }
    }

    private fun frame(source: SentryStackFrame) = SentryStackFrame().apply {
        val file = source.`package`?.let(::fileName)
        module = source.module
        filename = source.filename?.let(::fileName) ?: file
        lineno = source.lineno
        isInApp = source.isInApp
        isNative = source.isNative
        platform = source.platform
        `package` = file
        imageAddr = source.imageAddr
        instructionAddr = source.instructionAddr
        function = source.function ?: offset(source)
    }

    private fun image(source: DebugImage) = DebugImage().apply {
        type = source.type
        debugId = source.debugId
        codeId = source.codeId
        codeFile = source.codeFile?.let(::fileName)
        imageAddr = source.imageAddr
        imageSize = source.imageSize
    }

    /** The innermost frame of the app, looking at the cause before what wrapped it; of the system when none is ours. */
    private fun site(exceptions: List<SentryException>): String? {
        val traces = exceptions.mapNotNull { it.stacktrace?.frames }
        val frame = traces.firstNotNullOfOrNull { frames -> frames.lastOrNull { it.isInApp == true } }
            ?: traces.firstNotNullOfOrNull { it.lastOrNull() } ?: return null
        return "${frame.module ?: frame.filename}.${frame.function}"
    }

    private fun offset(frame: SentryStackFrame): String? {
        val at = address(frame.instructionAddr) ?: return null
        val base = address(frame.imageAddr) ?: return null
        return "+0x" + (at - base).toString(16)
    }

    private fun address(hex: String?): ULong? = hex?.removePrefix("0x")?.toULongOrNull(16)

    /** The folders of a path name the install. */
    private fun fileName(path: String) = path.substringAfterLast('/')
}
