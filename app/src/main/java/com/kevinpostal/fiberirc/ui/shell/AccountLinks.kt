package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.ui.settings.SettingsRoute
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only this installation's own HTTPS origin may supply invitation or subscription tokens. */
internal class AccountLink(val path: String, val token: String) {
    companion object {
        fun parse(text: String, site: String): AccountLink? {
            val uri = text.toHttpUrlOrNull() ?: return null
            val base = site.toHttpUrlOrNull() ?: return null
            if (!uri.isHttps || uri.host != base.host || uri.port != base.port || uri.scheme != base.scheme ||
                uri.username.isNotEmpty() || uri.password.isNotEmpty() || uri.fragment != null) return null
            val path = uri.encodedPath
            if (path !in listOf("/invite", "/unsubscribe", "/notifications/unsubscribe")) return null
            val token = uri.queryParameterValues("token").singleOrNull()?.takeIf { it.length in 1..512 && it.none(Char::isWhitespace) } ?: return null
            return AccountLink(path, token)
        }
    }
}

internal fun settingsRoute(text: String, site: String): SettingsRoute? {
    val uri = text.toHttpUrlOrNull() ?: return null
    val base = site.toHttpUrlOrNull() ?: return null
    if (uri.host != base.host || uri.scheme != base.scheme || uri.port != base.port || uri.encodedPath != "/" ||
        uri.username.isNotEmpty() || uri.password.isNotEmpty() || uri.fragment != null) return null
    if (uri.querySize == 0 || uri.queryParameterName(0) != "/settings" || uri.queryParameterValues("/settings").size != 1) return null
    return when (uri.queryParameterValue(0)) {
        null, "design" -> SettingsRoute.DISPLAY
        "services" -> SettingsRoute.SERVICES
        "ircAccount" -> SettingsRoute.IRC_ACCOUNT
        "chat" -> SettingsRoute.CHAT
        "account" -> SettingsRoute.ACCOUNT
        "sessions" -> SettingsRoute.SESSIONS
        "devices" -> SettingsRoute.DEVICES
        "notifications" -> SettingsRoute.NOTIFICATIONS
        "highlights" -> SettingsRoute.HIGHLIGHTS
        "messenger" -> SettingsRoute.MESSENGER
        "encryption" -> SettingsRoute.ENCRYPTION
        "bouncer" -> SettingsRoute.BOUNCER
        "appearance", "display", "privacy", "sidebar" -> SettingsRoute.DISPLAY
        "ignore", "blocked" -> SettingsRoute.BLOCKED
        else -> null
    }
}

@Composable
internal fun SubscriptionAction(api: SiteApi, signedIn: Boolean, updated: suspend () -> Unit) {
    val pending by AppRouter.pendingAccount.collectAsState()
    val action = pending ?: return
    val invite = action.path == "/invite"
    if (invite && !signedIn) return
    val notification = action.path == "/notifications/unsubscribe"
    val scope = rememberCoroutineScope()
    var busy by remember(action) { mutableStateOf(false) }
    var message by remember(action) { mutableStateOf<String?>(null) }
    var success by remember(action) { mutableStateOf(false) }
    fun close() { if (!busy) AppRouter.pendingAccount.compareAndSet(action, null) }
    AlertDialog(onDismissRequest = ::close, title = { Text(when {
        invite -> "Finish your invite"; success -> "Unsubscribed"; notification -> "Turn off notification email?"; else -> "Unsubscribe from campaign mail?"
    }) }, text = { Text(message ?: when {
        invite -> "You’re already signed in. Sign out, then reopen the invitation to create a different account."
        notification -> "This turns off all notification email for the address that received the link, not campaign mail."
        else -> "This stops campaign mail for the address that received this link, not notification email."
    }) }, confirmButton = {
        if (!invite && !success) TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                val result = api.unsubscribe(action.token, notification)
                result.fold(onSuccess = {
                    success = true
                    message = if (notification) "Notification email is off." else "Campaign email is off."
                    if (signedIn && notification) updated()
                }, onFailure = { message = it.message ?: "Couldn’t unsubscribe. Try again." })
                busy = false
            }
        }) { Text(if (busy) "Saving…" else "Unsubscribe") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = ::close) { Text(if (success || invite) "Done" else "Cancel") } })
}
