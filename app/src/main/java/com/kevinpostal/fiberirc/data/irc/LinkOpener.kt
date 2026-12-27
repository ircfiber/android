package com.kevinpostal.fiberirc.data.irc

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.kevinpostal.fiberirc.data.diagnostics.AppLog as Log

/**
 * Every link the app opens goes through here (ports `ios/UI/Media/LinkOpener.swift`): web links in a Custom Tab
 * when Settings → Open Links In App is on ([com.kevinpostal.fiberirc.data.prefs.DeviceSettings.openLinksInApp]),
 * else `ACTION_VIEW` (the default browser or the app that owns the link); other schemes (`mailto:`, `tel:`) always
 * go to the system.
 */
object LinkOpener {
    private const val TAG = "FiberIRC.ui"

    /** Whether [url] opens in the in-app browser: an http(s) link while [openLinksInApp] is on. */
    fun opensInApp(url: String, openLinksInApp: Boolean): Boolean {
        if (!openLinksInApp) return false
        val scheme = url.substringBefore(':', "").lowercase()
        return scheme == "http" || scheme == "https"
    }

    private val tracking = setOf("fbclid", "gclid", "dclid", "msclkid", "mc_cid", "mc_eid", "igshid", "twclid", "ttclid")

    private val sentUrl = Regex("""(?i)\bhttps?://[^\s<>"\p{Cc}]+""")

    internal fun cleanMessage(text: String): String {
        if ('?' !in text || !text.contains("://")) return text
        return sentUrl.replace(text) { match ->
            val raw = match.value
            val url = raw.trimEnd('.', ',', ';', '!', ':', ')', ']', '}', '\'')
            withoutTrackers(url) + raw.substring(url.length)
        }
    }

    internal fun withoutTrackers(url: String): String {
        if ('?' !in url || !opensInApp(url, true)) return url
        val head = url.substringBefore('#')
        if ('?' !in head) return url
        val parts = head.substringAfter('?').split('&')
        val kept = parts.filterNot { entry ->
            val key = entry.substringBefore('=').lowercase()
            key.startsWith("utm_") || key in tracking
        }
        if (kept.size == parts.size) return url
        return head.substringBefore('?') + (if (kept.isEmpty()) "" else kept.joinToString("&", prefix = "?")) + url.substring(head.length)
    }

    fun open(context: Context, url: String, openLinksInApp: Boolean, removeTrackers: Boolean = false) {
        val target = if (removeTrackers) withoutTrackers(url) else url
        if (opensInApp(target, openLinksInApp)) openInCustomTab(context, target) else openExternally(context, target)
    }

    /** A Custom Tab whatever the setting (the image viewer's Open in Browser, Send Feedback). */
    fun openInCustomTab(context: Context, url: String) {
        val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
        if (context !is android.app.Activity) intent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            intent.launchUrl(context, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            openExternally(context, url)
        }
    }

    /** `ACTION_VIEW`, without a package-visibility preflight. Other link callers deliberately ignore failure. */
    fun openExternally(context: Context, url: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            runCatching { Log.w(TAG, "No app opens a ${Uri.parse(url).scheme} link") }
            false
        }
    }
}
