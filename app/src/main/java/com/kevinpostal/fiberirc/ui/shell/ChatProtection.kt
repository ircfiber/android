package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.e2ee.*
import com.kevinpostal.fiberirc.data.api.SiteApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun Versions(shell: ShellController, client: IrcClient, channel: IrcBuffer) {
    var collecting by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val results = remember { mutableStateMapOf<String, String>() }
    fun close() { shell.versions = null }
    if (!collecting) {
        AlertDialog(onDismissRequest = ::close, title = { Text("Request client versions?") },
            text = { Text("Send a public CTCP VERSION to ${channel.name} on ${client.settings.networkName}? Known members’ replies will be shown for 10 seconds.") },
            confirmButton = { TextButton(onClick = { collecting = true }) { Text("Request") } },
            dismissButton = { TextButton(onClick = ::close) { Text("Cancel") } })
        return
    }
    LaunchedEffect(client, channel) {
        val known = channel.members.mapTo(hashSetOf()) { ircFold(it.nick) }
        val end = android.os.SystemClock.elapsedRealtime() + 10000
        val listener = object : IrcClientListener {
            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                val nick = line.sender ?: return
                if (android.os.SystemClock.elapsedRealtime() > end || buffer.kind != IrcBufferKind.QUERY ||
                    line.kind != IrcLineKind.NOTICE || ircFold(nick) !in known || !line.text.startsWith("\u0001VERSION ", true)) return
                results[nick] = line.text.substring(9).trimEnd('\u0001').take(500)
            }
        }
        client.addObserver(listener)
        try {
            if (client !in shell.clients || !client.requestVersions(channel)) error = "A connected, joined channel with plaintext enabled is required."
            else delay(10000)
        } finally { client.removeObserver(listener); done = true }
    }
    HubDialog("Client versions · ${channel.name}", ::close) {
        Text(error.ifEmpty { if (done) "Finished · ${results.size} replies" else "Listening for replies…" })
        for ((nick, version) in results.toSortedMap()) Text("$nick · $version")
    }
}

/** Directory entries must come from the server for an authenticated IRC account, never a nickname guess. */
internal suspend fun readyReader(api: SiteApi, account: String): Boolean =
    api.ktLookup(account).getOrNull()?.devices?.any { !it.service && it.credential.isNotBlank() && it.ktSeq > 0 } == true

@Composable
internal fun ReaderControl(shell: ShellController, client: IrcClient, channel: IrcBuffer, nick: String) {
    val service = shell.manager.e2ee ?: return
    val state by service.state.collectAsState()
    val running = state as? E2eeServiceState.Running ?: return
    shell.manager.revision.collectAsState().value
    val account = channel.member(nick)?.account?.lowercase()?.takeUnless { it.isBlank() || it == "*" || it.equals(service.username, true) } ?: return
    if (!client.activeChannel(channel) || client.lockDecision(channel.name) != IrcLockDecision.ENCRYPT || running.status.ktAlarm) return
    val scope = rememberCoroutineScope()
    val network = client.settings.networkId
    var current by remember(account) { mutableStateOf<E2eeAudience?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(account) {
        if (readyReader(shell.api, account)) runCatching { service.audience(network, channel.name) }
            .fold({ current = it }, { error = E2eeTexts.error(it) })
        else error = "No verified reading device for $account"
    }
    if (error.isNotEmpty()) Text(error)
    val a = current ?: return
    val enabled = account in E2eeAudience.readers(listOf(account), a, service.username.orEmpty())
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(enabled, enabled = !busy, onCheckedChange = { checked ->
            busy = true
            scope.launch {
                try {
                    val mode = if (a.mode == E2eeAudience.Mode.EVERYONE) E2eeAudience.Mode.ONLY else a.mode
                    val accounts = if (a.mode != E2eeAudience.Mode.EVERYONE) a.accounts else {
                        val all = channel.members.map { it.account.lowercase() }.distinct().filter { it.isNotBlank() && it != "*" && !it.equals(service.username, true) }
                        all.filter { readyReader(shell.api, it) }
                    }
                    val add = checked == (mode == E2eeAudience.Mode.ONLY)
                    val chosen = if (add) (accounts + account).distinct() else accounts - account
                    check(client.activeChannel(channel) && channel.member(nick)?.account.equals(account, true) &&
                        client.lockDecision(channel.name) == IrcLockDecision.ENCRYPT && service.audience(network, channel.name) == a &&
                        (service.state.value as? E2eeServiceState.Running)?.status?.ktAlarm == false && readyReader(shell.api, account))
                    val next = E2eeAudience(mode, chosen)
                    service.setAudience(network, channel.name, next)
                    current = next
                } catch (e: Exception) { if (isActive) error = "Reader not changed. Check identity and encryption, then retry." }
                finally { busy = false }
            }
        })
        Text("Can read my encrypted messages")
    }
}

@Composable
internal fun BackupNudge(shell: ShellController) {
    val service = shell.manager.e2ee ?: return
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("encryption_tips", 0) }
    val key = service.userId ?: return
    var visible by remember { mutableStateOf(false) }
    var backup by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(false) }
    val state by service.state.collectAsState()
    val policy = (state as? E2eeServiceState.Running)?.status?.policy
    LaunchedEffect(shell.launchBackup, policy) {
        if (!shell.launchBackup || policy == null) return@LaunchedEffect
        shell.launchBackup = false
        if (policy.backupMode != E2eePolicy.BackupMode.FORBIDDEN && !prefs.getBoolean(key, false)) {
            runCatching { service.backupStatus() }.onSuccess { visible = it == null }
        }
    }
    fun done() { visible = false; devices = false; prefs.edit().putBoolean(key, true).apply() }
    if (visible && policy != null) AlertDialog(onDismissRequest = { visible = false }, title = { Text("Protect your message history") }, text = {
        Column {
            Text("Back up with a passkey or recovery key so you can restore encrypted messages after losing a device.")
            if (policy.backupMode == E2eePolicy.BackupMode.ENCOURAGED) {
                if (!devices) TextButton(onClick = { devices = true }) { Text("Keep on this device") }
                else TextButton(onClick = ::done) { Text("I understand that losing this device can lose my history") }
            }
        }
    }, confirmButton = { TextButton(onClick = { visible = false; backup = true }) { Text("Add a backup") } },
        dismissButton = { TextButton(onClick = ::done) { Text("Not now") } })
    if (backup) com.kevinpostal.fiberirc.ui.components.PageSheet(onDismiss = { backup = false }) {
        com.kevinpostal.fiberirc.ui.encryption.BackupScreen(service) { backup = false }
    }
}
