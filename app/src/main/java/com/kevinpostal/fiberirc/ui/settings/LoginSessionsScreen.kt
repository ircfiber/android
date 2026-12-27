package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.kevinpostal.fiberirc.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.api.LoginSession
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.loginSessions
import com.kevinpostal.fiberirc.data.api.revokeSession
import com.kevinpostal.fiberirc.data.api.revokeOthers
import com.kevinpostal.fiberirc.data.api.Revocation
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/** "1.2.3.4 · active 5 min. ago · 2 tabs" (the row's secondary text). */
internal fun sessionDetail(s: LoginSession, active: String): String {
    val address = s.clientIp.ifEmpty { "unknown address" }
    var detail = "$address · active $active"
    if (s.clientCount > 0) detail += " · ${s.clientCount} tabs"
    return detail
}

/**
 * Settings → Login Sessions (ports `LoginSessionsViewController`): every browser or app signed in to the account
 * (GET /api/me/sessions); swipe a row, or tap its End Session button, to sign it out
 * (DELETE /api/me/sessions/<ref>) — never the current one.
 * Details use the full row width; current-device labels and actions stack instead
 * of squeezing long addresses or large accessibility text into a narrow column.
 */
@Composable
fun LoginSessionsScreen(api: SiteApi, onDevices: () -> Unit, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    var sessions by remember { mutableStateOf<List<LoginSession>>(emptyList()) }
    /** Local clock − server clock (ms), so relative times don't inherit the phone's skew. */
    var skew by remember { mutableStateOf(0L) }
    var loaded by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>("Loading…") }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }

    suspend fun load() {
        api.loginSessions().fold(
            onSuccess = {
                sessions = it.sessions
                skew = System.currentTimeMillis() - it.now
                message = null
            },
            onFailure = { message = it.message },
        )
        loaded = true
        refreshing = false
    }
    LaunchedEffect(Unit) { load() }

    var revoking by remember { mutableStateOf(false) }
    fun revoke(call: suspend () -> Result<Revocation>) {
        if (revoking) return
        revoking = true
        scope.launch {
            try {
                call().fold(onSuccess = { result ->
                    alerts.show("Sessions updated", buildString {
                        append("Signed out: ${result.revoked}.")
                        result.clientsDropped?.let { append(" Disconnected tabs: $it.") }
                        if (result.failed > 0) append(" Not signed out: ${result.failed}. Review the list and retry.")
                    })
                    load()
                }, onFailure = { alerts.show("Couldn’t sign out", it) })
            } finally { revoking = false }
        }
    }

    fun confirmSignOut(s: LoginSession) {
        confirmation = Confirmation("Sign Out This Session?", UserAgentSummary.label(s.userAgent), "Sign Out") {
            if (!s.current) revoke { api.revokeSession(s.ref) }
        }
    }

    SettingsScaffold(
        title = appLabel("Login Sessions"),
        onBack = onBack,
        refreshing = refreshing,
        onRefresh = { refreshing = true; scope.launch { load() } },
        message = message,
    ) {
        item(key = "devices") { SettingsRow("Devices", subtitle = "Rename, reset, view history or remove", onClick = onDevices) }
        if (loaded && sessions.isNotEmpty()) {
            if (sessions.any { !it.current }) settingsSection(key = "others", rows = listOf({
                SettingsRow("Sign out all other sessions", titleColor = c.error, onClick = if (revoking) null else ({
                    confirmation = Confirmation("Sign out all other sessions?", "This device stays signed in. All other logins and their open tabs will be disconnected.", "Sign out") {
                        revoke { api.revokeOthers() }
                    }
                }))
            }))
            settingsSection(
                key = "sessions",
                footer = "One row per browser or app signed in to your account. Sessions expire on their own; signing one " +
                    "out ends it immediately.",
                rows = sessions.map { s ->
                    {
                        SwipeActionRow("Sign Out", c.error, enabled = !s.current, onSwipe = { confirmSignOut(s) }) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter),
                                verticalArrangement = Arrangement.spacedBy(Grid.unit),
                            ) {
                                Text(UserAgentSummary.label(s.userAgent), color = c.chatText, style = MaterialTheme.typography.bodyLarge)
                                if (s.current) {
                                    Text("This Device", color = c.accent, style = MaterialTheme.typography.labelMedium)
                                }
                                Text(
                                    sessionDetail(s, relativeTime(s.lastAccess, skew)),
                                    color = c.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                var expanded by remember(s.ref) { mutableStateOf(false) }
                                val location = listOf(s.geoCity, s.geoCountryCode).filter { it.isNotBlank() }.joinToString(", ")
                                if (location.isNotEmpty()) Text(location, color = c.textSecondary)
                                if (s.newLocation) Text("New location at sign-in", color = c.error)
                                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Session details") }
                                if (expanded) {
                                    Text("Signed in ${java.util.Date(s.createdAt)}", color = c.chatText)
                                    if (s.expiresAt > 0) Text("Expires ${java.util.Date(s.expiresAt)}", color = c.textSecondary)
                                    Text(s.userAgent, color = c.textSecondary)
                                    for (tab in s.clients) {
                                        Text("${UserAgentSummary.label(tab.userAgent)} · ${tab.clientIp} · connected ${relativeTime(tab.connectedAt, skew)}" +
                                            if (tab.current) " · Current tab" else "", color = c.chatText)
                                    }
                                }
                                if (!s.current) {
                                    TextButton(onClick = { confirmSignOut(s) }, modifier = Modifier.align(Alignment.End)) {
                                        Text("End Session", color = c.error)
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
}
