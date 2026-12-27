package com.kevinpostal.fiberirc.ui.encryption

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.e2ee.ComposerLock
import com.kevinpostal.fiberirc.data.e2ee.E2eeComposerLock
import com.kevinpostal.fiberirc.data.e2ee.E2eePeerDirectory
import com.kevinpostal.fiberirc.data.e2ee.E2eePeerKey
import com.kevinpostal.fiberirc.data.e2ee.E2eeService
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.e2ee.E2eeTexts
import com.kevinpostal.fiberirc.data.e2ee.archivedBy
import com.kevinpostal.fiberirc.data.e2ee.audience
import com.kevinpostal.fiberirc.data.e2ee.e2eeBufferKey
import com.kevinpostal.fiberirc.data.e2ee.ktLookup
import com.kevinpostal.fiberirc.data.e2ee.listDevices
import com.kevinpostal.fiberirc.data.e2ee.markPeerVerified
import com.kevinpostal.fiberirc.data.e2ee.peerKey
import com.kevinpostal.fiberirc.data.e2ee.pinPeerKey
import com.kevinpostal.fiberirc.data.e2ee.safetyNumber
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.Chevron
import com.kevinpostal.fiberirc.ui.settings.Confirmation
import com.kevinpostal.fiberirc.ui.settings.ErrorDialog
import com.kevinpostal.fiberirc.ui.settings.PopUpRow
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.SettingsSwitchRow
import com.kevinpostal.fiberirc.ui.settings.rememberAlertState
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** A conversation peer's encryption identity: their IRC account, KT directory and the safety number with you. */
private data class PeerSafety(val account: String, val directory: E2eePeerDirectory, val number: String)

/**
 * One channel's or conversation's encryption (opened from the composer's lock menu, the gear menu or a member;
 * presented as a page sheet). Ports `ConversationEncryptionViewController`: the lock, a channel's audience and
 * compliance archive, a conversation's mode (IRC Fiber MLS or OpenPGP), the peer's safety number and
 * key-transparency credentials to compare with them, and their pinned OpenPGP key. Key transparency alerts and
 * the organization's compliance archive show here and are never dismissed silently.
 */
@Composable
fun ConversationEncryptionScreen(
    service: E2eeService?,
    api: SiteApi,
    prefs: BufferPrefsStore,
    manager: IrcSessionManager,
    client: IrcClient,
    buffer: IrcBuffer,
    onBack: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val networkId = client.settings.networkId
    val title = buffer.name
    if (service == null || networkId.isEmpty()) {
        SettingsScaffold(title = title, onBack = onBack, navigation = { NavCloseButton(onBack) }, message = "Encryption isn't available on this network.") {}
        return
    }
    val state by service.state.collectAsState()
    val revision by manager.revision.collectAsState()
    val values by prefs.values.collectAsState()
    val status = (state as? E2eeServiceState.Running)?.status
    val usable = status != null && !status.locked
    val key = e2eeBufferKey(networkId, buffer.name)
    val lock = remember(state, revision, values) { E2eeComposerLock.of(client.lockDecision(buffer.name), state, key) }
    val channel = buffer.kind == IrcBufferKind.CHANNEL
    val mode = remember(values) { prefs.e2eeMode(networkId, buffer.name) ?: BufferPrefsStore.E2eeMode.MLS }

    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var audienceOpen by remember { mutableStateOf(false) }
    var turnOff by remember(buffer) { mutableStateOf(false) }
    var chip by remember { mutableStateOf<String?>(null) }
    var safety by remember { mutableStateOf<PeerSafety?>(null) }
    var safetyError by remember { mutableStateOf<String?>(null) }
    var peerKey by remember { mutableStateOf<E2eePeerKey?>(null) }
    var pasteOpen by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }

    fun op(title: String, block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
                reload++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                alerts.show(title, E2eeTexts.error(e))
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(status != null, reload, lock) {
        if (status == null) return@LaunchedEffect
        if (channel) chip = runCatching { service.audience(networkId, buffer.name) }.getOrNull()?.chip
        if (!channel && usable) peerKey = runCatching { service.peerKey(networkId, buffer.name) }.getOrNull()
    }
    LaunchedEffect(status != null, reload) {
        if (channel || status == null) return@LaunchedEffect
        safetyError = null
        safety = try {
            val account = peerAccount(client, buffer.name)
            if (account == null) {
                safetyError = "${buffer.name} isn't signed in to an IRC account, so there's no encryption identity to compare."
                null
            } else {
                val self = service.username ?: error("not signed in")
                val directory = api.ktLookup(account).getOrThrow()
                if (directory.devices.isEmpty()) {
                    safetyError = "$account has no encryption device yet."
                    null
                } else {
                    val mine = service.listDevices().map { it.credential }
                    // Both sides order the two credential sets by account name.
                    val number = if (self.lowercase() < account.lowercase()) service.safetyNumber(mine, directory.credentials)
                    else service.safetyNumber(directory.credentials, mine)
                    PeerSafety(account, directory, number)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            safetyError = E2eeTexts.error(e)
            null
        }
    }

    SettingsScaffold(title = title, onBack = onBack, navigation = { NavCloseButton(onBack) }) {
        settingsSection(
            key = "lock",
            footer = E2eeComposerLock.label(lock, buffer.name.takeIf { !channel }) ?: "Messages here are not encrypted.",
            footerColor = if (lock is ComposerLock.Partial || lock == ComposerLock.NoPeer || lock is ComposerLock.Unavailable) c.error else null,
            rows = listOf<RowContent>(
                {
                    SettingsSwitchRow(
                        "Encrypt Messages",
                        checked = lock.encrypting,
                        enabled = !busy && status != null && lock != ComposerLock.Locked && lock !is ComposerLock.Unavailable,
                    ) { on -> if (channel && !on) turnOff = true else op("Encryption not changed") { service.setLock(networkId, buffer.name, on) } }
                },
            ) + if (!channel) {
                listOf<RowContent>(
                    {
                        PopUpRow(
                            title = "Encryption Type",
                            options = BufferPrefsStore.E2eeMode.entries,
                            selected = mode,
                            label = { if (it == BufferPrefsStore.E2eeMode.MLS) "IRC Fiber (MLS)" else "OpenPGP" },
                            subtitle = {
                                if (it == BufferPrefsStore.E2eeMode.MLS) "Forward secrecy, every device"
                                else "Signed, for other OpenPGP clients"
                            },
                        ) { next -> op("Mode not changed") { prefs.setE2eeMode(next, networkId, buffer.name) } }
                    },
                )
            } else {
                listOfNotNull<RowContent>(
                    {
                        SettingsRow(
                            title = "Who Can Read",
                            value = chip ?: "Everyone",
                            onClick = if (lock.encrypting && usable && !busy) ({ audienceOpen = true }) else null,
                            trailing = { Chevron() },
                        )
                    },
                    status?.archivedBy(key)?.let { org ->
                        {
                            SettingsRow(
                                title = "Compliance archive",
                                subtitle = "Messages here are also encrypted to $org's compliance archive.",
                                leading = { Icon(Icons.Filled.Archive, contentDescription = null, tint = c.textSecondary) },
                            )
                        }
                    },
                    if (status?.ktAlarm == true) {
                        {
                            SettingsRow(
                                title = "Key transparency alert",
                                titleColor = c.error,
                                subtitle = "A key change couldn't be verified. Check your devices and compare safety numbers before trusting new keys.",
                                leading = { Icon(Icons.Filled.Warning, contentDescription = null, tint = c.error) },
                            )
                        }
                    } else null,
                )
            },
        )

        if (!channel) {
            settingsSection(
                key = "pgp",
                header = "Their OpenPGP Key",
                footer = "OpenPGP mode signs and encrypts to this key. Compare the fingerprint with them before marking it verified.",
                rows = buildList<RowContent> {
                    val pk = peerKey
                    add {
                        SettingsRow(
                            title = when {
                                pk == null -> "No key yet"
                                pk.verified -> "Verified"
                                else -> "Not verified"
                            },
                            subtitle = pk?.let { formatFingerprint(it.fingerprint) }
                                ?: "Paste their public key to send them OpenPGP messages.",
                            leading = {
                                Icon(
                                    if (pk?.verified == true) Icons.Filled.Lock else Icons.Filled.Key,
                                    contentDescription = null,
                                    tint = if (pk?.verified == true) c.submitGreen else c.textTertiary,
                                )
                            },
                        )
                    }
                    add {
                        SettingsRow(
                            title = if (pk == null) "Paste Their Public Key…" else "Replace Their Key…",
                            titleColor = if (usable) c.link else null,
                            onClick = if (usable && !busy) ({ pasteOpen = true }) else null,
                        )
                    }
                    if (pk != null && !pk.verified) {
                        add {
                            SettingsRow(title = "Mark as Verified…", titleColor = if (usable) c.link else null, onClick = if (usable && !busy) ({
                                confirmation = Confirmation(
                                    "Verify ${buffer.name}'s Key?",
                                    "Mark as verified only if ${buffer.name} confirmed this fingerprint to you directly:\n\n${formatFingerprint(pk.fingerprint)}",
                                    "It Matches",
                                ) { op("Not verified") { service.markPeerVerified(networkId, buffer.name) } }
                            }) else null)
                        }
                    }
                },
            )
            settingsSection(
                key = "safety",
                header = "Safety Number",
                footer = safetyError ?: "Compare this number with ${buffer.name} in person or by another channel you trust. " +
                    "If it matches, no one is intercepting your encrypted messages. It changes when either of you adds or resets a device.",
                footerColor = safetyError?.let { c.error },
                rows = safety?.let { s ->
                    listOf<RowContent>(
                        {
                            SettingsRow(
                                title = s.number,
                                subtitle = "Shown as a QR code below",
                            )
                        },
                        {
                            Column(Modifier.fillMaxWidth().padding(Grid.margin), horizontalAlignment = Alignment.CenterHorizontally) {
                                QrImage(s.number)
                                SafetyDigits(s.number)
                            }
                        },
                        {
                            SettingsRow(
                                title = "${s.account}'s devices",
                                value = "${s.directory.devices.size}",
                            )
                        },
                    ) + s.directory.devices.map { d ->
                        {
                            var detail = "Key log entry ${d.ktSeq}"
                            if (d.service) detail += " · Organization archive"
                            SettingsRow(title = d.deviceId, subtitle = detail)
                        }
                    }
                } ?: emptyList(),
            )
        }
    }

    if (turnOff) ConfirmPlaintext(buffer.name, { turnOff = false }) {
        turnOff = false; op("Encryption not changed") { service.setLock(networkId, buffer.name, false) }
    }
    if (audienceOpen) {
        AudienceSheet(service, api, networkId, buffer, client.nick, revision, onDismiss = { audienceOpen = false; reload++ })
    }
    if (pasteOpen) {
        PeerKeyDialog(peer = buffer.name, onDismiss = { pasteOpen = false }) { armored ->
            pasteOpen = false
            op("Key not saved") { service.pinPeerKey(networkId, buffer.name, armored) }
        }
    }
    confirmation?.let { ask ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(ask.title) },
            text = { AlertMessage(ask.message ?: "") },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = { confirmation = null; ask.perform() }) { Text(ask.button) }
            },
        )
    }
    ErrorDialog(alerts)
}

/** The peer's IRC account: a shared channel's member list first, else WHOIS. Never inferred from the nick. */
private suspend fun peerAccount(client: IrcClient, nick: String): String? {
    client.buffers.firstNotNullOfOrNull { b -> b.member(nick)?.account?.takeIf { it.isNotEmpty() && it != "*" } }?.let { return it }
    return withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine { cont -> client.whois(nick) { info -> if (cont.isActive) cont.resume(info.account?.takeIf { it.isNotEmpty() && it != "*" }) } }
    }
}

@Composable
private fun PeerKeyDialog(peer: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var armored by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$peer's Public Key") },
        text = {
            Column {
                AlertMessage("Paste $peer's armored OpenPGP public key.")
                OutlinedTextField(
                    value = armored,
                    onValueChange = { armored = it },
                    label = { Text("-----BEGIN PGP PUBLIC KEY BLOCK-----") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth().testTag("peerArmored"),
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { TextButton(enabled = armored.isNotBlank(), onClick = { onSave(armored.trim()) }) { Text("Save") } },
    )
}
