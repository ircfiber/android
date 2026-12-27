package com.kevinpostal.fiberirc.ui.encryption

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.e2ee.E2eeBackupStatus
import com.kevinpostal.fiberirc.data.e2ee.E2eeDefaults
import com.kevinpostal.fiberirc.data.e2ee.E2eeDevice
import com.kevinpostal.fiberirc.data.e2ee.E2eeOwnSafety
import com.kevinpostal.fiberirc.data.e2ee.E2eePendingDrafts
import com.kevinpostal.fiberirc.data.e2ee.E2eePgpImport
import com.kevinpostal.fiberirc.data.e2ee.E2eePolicy
import com.kevinpostal.fiberirc.data.e2ee.E2eeRecoveryKey
import com.kevinpostal.fiberirc.data.e2ee.E2eeService
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.e2ee.E2eeStatus
import com.kevinpostal.fiberirc.data.e2ee.E2eeTexts
import com.kevinpostal.fiberirc.data.e2ee.backupStatus
import com.kevinpostal.fiberirc.data.e2ee.backupWithPasskey
import com.kevinpostal.fiberirc.data.e2ee.backupWithRecoveryKey
import com.kevinpostal.fiberirc.data.e2ee.bootstrapError
import com.kevinpostal.fiberirc.data.e2ee.deleteBackup
import com.kevinpostal.fiberirc.data.e2ee.importOwnKey
import com.kevinpostal.fiberirc.data.e2ee.ktUnknownDevice
import com.kevinpostal.fiberirc.data.e2ee.listDevices
import com.kevinpostal.fiberirc.data.e2ee.oldKeyFingerprints
import com.kevinpostal.fiberirc.data.e2ee.ownKeyFingerprint
import com.kevinpostal.fiberirc.data.e2ee.policy
import com.kevinpostal.fiberirc.data.e2ee.removeDevice
import com.kevinpostal.fiberirc.data.e2ee.removeLocalKeys
import com.kevinpostal.fiberirc.data.e2ee.resetIdentity
import com.kevinpostal.fiberirc.data.e2ee.restoreWithPasskey
import com.kevinpostal.fiberirc.data.e2ee.restoreWithRecoveryKey
import com.kevinpostal.fiberirc.data.e2ee.setDefaults
import com.kevinpostal.fiberirc.data.e2ee.setLocalPassphrase
import com.kevinpostal.fiberirc.data.e2ee.unlockWithPasskey
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.Checkbox
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.Switch
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.Chevron
import com.kevinpostal.fiberirc.ui.settings.Confirmation
import com.kevinpostal.fiberirc.ui.settings.ConfirmDialog
import com.kevinpostal.fiberirc.ui.settings.ErrorDialog
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.SettingsSwitchRow
import com.kevinpostal.fiberirc.ui.settings.SwipeActionRow
import com.kevinpostal.fiberirc.ui.settings.copySensitive
import com.kevinpostal.fiberirc.ui.settings.rememberAlertState
import com.kevinpostal.fiberirc.ui.settings.relativeTime
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class EncryptionPage { MAIN, DEVICES, BACKUP, LINK, PGP }

/** One settings row (`settingsSection` rows). Ports `EncryptionSettingsViewController`. */
internal typealias RowContent = @Composable () -> Unit

/**
 * Settings → Encryption (ports `EncryptionSettingsViewController`): the lock card, the status card, the
 * organization card, the defaults, the Devices / Backup & Restore / Link a Device / OpenPGP sub-pages and the
 * danger zone. Every action runs through the account's encryption service; nothing is shown as done before the
 * runtime committed it. While encryption is locked only the non-secret shell (status, unlock, device id) is usable.
 */
@Composable
fun EncryptionSettingsScreen(service: E2eeService?, api: SiteApi, deviceSettings: DeviceSettingsStore, onBack: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(EncryptionPage.MAIN) }
    if (service == null) {
        SettingsScaffold(title = "Encryption", onBack = onBack, message = "End-to-end encryption is available for the networks of your ircfiber.com account.") {
            composerLockSection(deviceSettings)
        }
        return
    }
    when (page) {
        EncryptionPage.MAIN -> EncryptionMain(service, api, deviceSettings, onPage = { page = it }, onBack = onBack)
        EncryptionPage.DEVICES -> DevicesScreen(service, onBack = { page = EncryptionPage.MAIN })
        EncryptionPage.BACKUP -> BackupScreen(service, onBack = { page = EncryptionPage.MAIN })
        EncryptionPage.LINK -> LinkDeviceScreen(service, onBack = { page = EncryptionPage.MAIN })
        EncryptionPage.PGP -> PgpScreen(service, onBack = { page = EncryptionPage.MAIN })
    }
}

/**
 * The composer's encryption lock, off by default: most people never encrypt, and a stray tap on the lock turned
 * encryption on for new users. A conversation that is already encrypted keeps its lock either way.
 */
private fun LazyListScope.composerLockSection(deviceSettings: DeviceSettingsStore) {
    settingsSection(
        key = "composerLock",
        footer = "Shows the lock in the message bar, where it turns encryption on for a conversation. Conversations that are already encrypted keep their lock.",
        rows = listOf<RowContent>(
            {
                val device by deviceSettings.settings.collectAsState()
                SettingsSwitchRow("Encryption Lock in Chats", checked = device.encryptionLockInComposer) { on ->
                    deviceSettings.update { it.copy(encryptionLockInComposer = on) }
                }
            },
        ),
    )
}

@Composable
private fun EncryptionMain(service: E2eeService, api: SiteApi, deviceSettings: DeviceSettingsStore, onPage: (EncryptionPage) -> Unit, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val state by service.state.collectAsState()
    val status = (state as? E2eeServiceState.Running)?.status
    val policy = status?.policy
    val locked = status?.locked == true
    val usable = status != null && !locked
    val ready = state is E2eeServiceState.Running

    var busy by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var unlockOpen by remember { mutableStateOf(false) }
    var hasCredential by remember { mutableStateOf(false) }
    LaunchedEffect(locked) {
        hasCredential = runCatching { service.unlockCredentialId() }.getOrNull() != null
    }

    /** Runs one user action; [done] words its success. Errors show as an alert; a cancelled passkey sheet is quiet. */
    fun op(title: String, done: String? = null, block: suspend () -> Unit) {
        busy = true
        notice = null
        scope.launch {
            try {
                block()
                if (done != null) notice = done
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!E2eeTexts.isPasskeyCancellation(e)) alerts.show(title, E2eeTexts.error(e))
            } finally {
                busy = false
            }
        }
    }

    val defaults = service.localDefaults()
    fun saveDefaults(next: E2eeDefaults) = op("Setting not saved") { service.setDefaults(next) }
    fun enrollPasskeyUnlock() {
        // Enroll and prove a PRF credential first; only then require it.
        op("Passkey unlock not turned on", "Passkey unlock is on") {
            val credentialId = service.enrollPasskey()
            service.unlockWithPasskey(credentialId)
            service.setUnlockCredentialId(credentialId)
            service.setDefaults(defaults.copy(requireUnlock = true))
        }
    }

    SettingsScaffold(title = "Encryption", onBack = onBack) {
        composerLockSection(deviceSettings)
        // ── status ──
        settingsSection(
            key = "status",
            rows = buildList<RowContent> {
                val (text, warning) = statusText(state, status)
                add {
                    SettingsRow(
                        title = "Status",
                        subtitle = text,
                        valueColor = if (warning) c.error else null,
                        leading = {
                            Icon(
                                if (warning) Icons.Filled.Warning else Icons.Filled.Lock,
                                contentDescription = null,
                                tint = if (warning) c.error else c.submitGreen,
                            )
                        },
                    )
                }
                val deviceId = status?.deviceId
                if (ready && deviceId != null) {
                    add {
                        SettingsRow(
                            title = "This Device",
                            subtitle = deviceId,
                            onClick = { copyPlain(context, "Device id", deviceId) },
                        )
                    }
                }
                val unknown = status?.ktUnknownDevice
                if (status?.ktAlarm == true) {
                    add {
                        SettingsRow(
                            title = "Key transparency alert",
                            titleColor = c.error,
                            subtitle = if (unknown.isNullOrEmpty()) {
                                "The server's key log failed verification. Don't trust new keys until this is resolved."
                            } else {
                                "An unknown device ($unknown) was added to your account. If it isn't yours, remove it in Devices and reset your password."
                            },
                            leading = { Icon(Icons.Filled.Warning, contentDescription = null, tint = c.error) },
                            onClick = { onPage(EncryptionPage.DEVICES) },
                            trailing = { Chevron() },
                        )
                    }
                }
                if (locked) add { SettingsRow(title = "Unlock…", titleColor = c.link, onClick = { unlockOpen = true }) }
                val canRetry = state is E2eeServiceState.Unavailable || status?.bootstrapError != null || (status != null && policy == null)
                if (canRetry) add { SettingsRow(title = "Try Again", titleColor = c.link, onClick = { notice = null; service.retry() }) }
                val unavailable = state as? E2eeServiceState.Unavailable
                if (unavailable?.webViewUpdate == true) {
                    add {
                        SettingsRow(title = "Update Android System WebView", titleColor = c.link, onClick = {
                            val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.webview"))
                            try {
                                context.startActivity(market)
                            } catch (_: ActivityNotFoundException) {
                                alerts.show("Can't open the store", "Update Android System WebView from your device's app store.")
                            }
                        })
                    }
                }
                if (state is E2eeServiceState.RecoveryRequired) {
                    add {
                        SettingsRow(title = "Remove This Device's Keys and Start Over…", titleColor = c.error, onClick = {
                            confirmation = Confirmation(
                                "Remove Unreadable Keys",
                                "This device's encryption keys can't be read. Removing them starts over with a new identity; " +
                                    "encrypted history stored on this device is lost. Your other devices are unaffected.",
                                "Remove",
                            ) { op("Keys not removed", "Started over with a new identity") { service.discardUnrecoverableStore() } }
                        })
                    }
                }
            },
        )
        notice?.let { text -> item(key = "notice") { Text(text, color = c.submitGreen, modifier = Modifier.padding(top = Grid.gutter).testTag("encryptionNotice")) } }
        if (status != null && policy?.archiveEnabled == true && policy.orgDomain.isNotEmpty()) {
            settingsSection(key = "archive", footer = "${policy.orgDomain} archives encrypted conversations for compliance.", rows = emptyList())
        }

        // ── organization ──
        if (policy != null && policy.orgDomain.isNotEmpty()) {
            var footer = "Managed by ${policy.orgDomain}."
            if (policy.archiveEnabled) {
                footer += " Your organization keeps a compliance archive: messages in conversations it covers are also encrypted to its archive."
            }
            when (policy.backupMode) {
                E2eePolicy.BackupMode.REQUIRED -> footer += " A backup is required."
                E2eePolicy.BackupMode.FORBIDDEN -> footer += " Backups are not allowed."
                E2eePolicy.BackupMode.ENCOURAGED -> Unit
            }
            settingsSection(
                key = "org",
                header = "Organization",
                footer = footer,
                rows = buildList<RowContent> {
                    add { SettingsRow(title = "Organization", value = policy.orgDomain) }
                    if (policy.orgIdp) {
                        add {
                            SettingsRow(
                                title = "Install Organization Certificate…",
                                titleColor = if (usable) c.link else null,
                                onClick = if (usable && !busy) ({
                                    if (!E2eeOrgSignIn.start(context, api, service, policy.orgDomain)) {
                                        alerts.show("Can't open the browser", "No browser is available for your organization's sign-in.")
                                    }
                                }) else null,
                            )
                        }
                    }
                },
            )
        }

        // ── defaults ──
        if (ready) {
            val orgUnlock = policy?.requireUnlock == true
            val orgDm = policy?.dmDefault == true
            settingsSection(
                key = "defaults",
                header = "Defaults",
                footer = "Decrypted messages are never written to disk. Without the cache, conversations you leave " +
                    "are decrypted again from the encrypted archive when you return. With Require Passkey, " +
                    "encrypted messages stay hidden after the app goes to the background until you unlock.",
                rows = listOf<RowContent>(
                    {
                        SettingsSwitchRow("Encrypt New Direct Messages", checked = orgDm || defaults.dmDefault, enabled = usable && !busy && !orgDm) {
                            saveDefaults(defaults.copy(dmDefault = it))
                        }
                    },
                    {
                        SettingsRow(
                            title = "Lock When They Encrypt",
                            subtitle = "Turn encryption on in a conversation when the other person sends an encrypted message",
                            onClick = if (usable && !busy) ({ saveDefaults(defaults.copy(autoLockIncoming = !defaults.autoLockIncoming)) }) else null,
                            trailing = {
                                Box(Modifier.padding(start = Grid.gutter)) {
                                    Switch(checked = defaults.autoLockIncoming, onCheckedChange = null, enabled = usable && !busy)
                                }
                            },
                        )
                    },
                    {
                        SettingsRow(
                            title = "Keep Decrypted Messages in Memory",
                            subtitle = "For conversations you aren't viewing, until the app locks or you sign out",
                            onClick = if (usable && !busy) ({ saveDefaults(defaults.copy(cacheDecrypted = !defaults.cacheDecrypted)) }) else null,
                            trailing = {
                                Box(Modifier.padding(start = Grid.gutter)) {
                                    Switch(checked = defaults.cacheDecrypted, onCheckedChange = null, enabled = usable && !busy)
                                }
                            },
                        )
                    },
                    {
                        val forced = orgUnlock
                        val subtitle = when {
                            forced && hasCredential -> "Required by your organization"
                            forced -> "Required by your organization — tap to set up a passkey"
                            !service.passkeysAvailable -> "Needs a passkey with PRF support (iOS 18 or later)"
                            else -> null
                        }
                        SettingsRow(
                            title = "Require Passkey to Unlock",
                            subtitle = subtitle,
                            onClick = if (usable && !busy) ({
                                if (forced) {
                                    if (!hasCredential) enrollPasskeyUnlock()
                                } else if (!defaults.requireUnlock && !service.passkeysAvailable) {
                                    alerts.show("Passkeys Not Supported", E2eeTexts.PRF_UNSUPPORTED)
                                } else if (defaults.requireUnlock) {
                                    saveDefaults(defaults.copy(requireUnlock = false))
                                } else {
                                    enrollPasskeyUnlock()
                                }
                            }) else null,
                            trailing = {
                                Box(Modifier.padding(start = Grid.gutter)) {
                                    Switch(checked = forced || defaults.requireUnlock, onCheckedChange = null, enabled = usable && !busy && !forced)
                                }
                            },
                        )
                    },
                ),
            )
            // ── sub-pages ──
            settingsSection(
                key = "pages",
                rows = listOf<RowContent>(
                    { NavPageRow("Devices", Icons.Filled.Devices, c.link) { onPage(EncryptionPage.DEVICES) } },
                    { NavPageRow("Backup & Restore", Icons.Filled.CloudUpload, c.link) { onPage(EncryptionPage.BACKUP) } },
                    { NavPageRow("Link a Device", Icons.Filled.QrCode, c.link) { onPage(EncryptionPage.LINK) } },
                    { NavPageRow("OpenPGP Key", Icons.Filled.Key, c.link) { onPage(EncryptionPage.PGP) } },
                ),
            )
            // ── danger zone ──
            settingsSection(
                key = "danger",
                footer = "Resetting gives this device a new encryption identity; people see a new key for you. " +
                    "Removing this device's keys signs it out of encryption and deletes its encrypted history here.",
                rows = listOf(
                    {
                        SettingsRow(title = "Reset Encryption Identity…", titleColor = if (usable) c.error else null, onClick = if (usable && !busy) ({
                            confirmation = Confirmation(
                                "Reset Identity",
                                "Generate a new device credential? Your contacts will see a new safety number. You can do this at most once per 24 hours.",
                                "Reset",
                            ) { op("Identity not reset", "Identity reset") { service.resetIdentity() } }
                        }) else null)
                    },
                    {
                        SettingsRow(title = "Remove This Device's Keys…", titleColor = if (status?.deviceId != null) c.error else null, onClick = if (!busy) ({
                            confirmation = Confirmation(
                                "Remove This Device's Keys",
                                "Remove this device from your encryption devices and delete its keys and encrypted history? Messages you can't read on another device become unreadable here.",
                                "Remove",
                            ) {
                                busy = true
                                scope.launch {
                                    try {
                                        service.removeLocalKeys()
                                        forgetDrafts(context, service)
                                        notice = "This device's keys were removed"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        // Revocation failed: nothing was deleted. A local-only removal is a separate choice.
                                        confirmation = Confirmation(
                                            "Couldn't Remove This Device",
                                            "${E2eeTexts.error(e)}. You can delete the keys from this device only; it stays listed in your devices until you remove it from another device.",
                                            "Remove from This Device Only",
                                        ) {
                                            op("Keys not removed", "This device's keys were removed") {
                                                service.removeLocalStateOnlyAndRestart()
                                                forgetDrafts(context, service)
                                            }
                                        }
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        }) else null)
                    },
                ),
            )
        }
    }

    if (unlockOpen) UnlockDialog(service, onDismiss = { unlockOpen = false })
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
}

/** A push row to one of the encryption sub-pages (the disclosure rows of `EncryptionSettingsViewController`). */
@Composable
private fun NavPageRow(title: String, icon: ImageVector, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    SettingsRow(
        title = title,
        leading = { Icon(icon, contentDescription = null, tint = tint) },
        onClick = onClick,
        trailing = { Chevron() },
    )
}

private fun copyPlain(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** The status card's words (EncryptionSettingsViewController's `stateText`); the flag tints them red. */
private fun statusText(state: E2eeServiceState, status: E2eeStatus?): Pair<String, Boolean> = when (state) {
    E2eeServiceState.Idle, E2eeServiceState.Starting -> "Starting…" to false
    is E2eeServiceState.Unavailable -> "Unavailable: ${state.message}" to true
    is E2eeServiceState.RecoveryRequired -> "This device's encrypted data can't be read (${state.detail}). Nothing was deleted." to true
    E2eeServiceState.Stopped -> "Stopped" to true
    is E2eeServiceState.Running -> when {
        status?.locked == true -> "Locked — unlock to read and send encrypted messages" to true
        status?.bootstrapError != null -> "Setup failed: ${status.bootstrapError!!.text}" to true
        status?.policy == null -> "Setting up this device…" to false
        status?.ready == true -> "On — this device can send and read encrypted messages" to false
        else -> "Setting up this device…" to false
    }
}

/**
 * Encryption → Devices (ports `EncryptionDevicesViewController`): every device of the account from its
 * key-transparency directory. Another device is removed after confirmation (swipe); this device's own keys are
 * removed from the Encryption screen, where the consequences are explained.
 */
@Composable
private fun DevicesScreen(service: E2eeService, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val state by service.state.collectAsState()
    val status = (state as? E2eeServiceState.Running)?.status
    var devices by remember { mutableStateOf<List<E2eeDevice>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }

    LaunchedEffect(state, attempt) {
        if (status == null) return@LaunchedEffect
        devices = try {
            error = null
            service.listDevices()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = E2eeTexts.error(e)
            null
        }
    }

    val unknown = status?.ktUnknownDevice
    var footer = "Each device has its own key. Swipe to remove a device you no longer use or don't recognize; " +
        "it can no longer read new encrypted messages."
    if (status?.ktAlarm == true && !unknown.isNullOrEmpty()) {
        footer = "Device $unknown was added to your account without being seen by this device. If it isn't " +
            "yours, remove it and change your password.\n\n$footer"
    }
    SettingsScaffold(
        title = "Devices",
        onBack = onBack,
        refreshing = status != null && devices == null && error == null,
        onRefresh = { attempt++ },
        message = when {
            status == null -> "Devices are listed once this device is set up."
            devices == null && error == null -> "Loading…"
            error != null -> error
            devices?.isEmpty() == true -> "No encryption devices yet"
            else -> null
        },
    ) {
        val list = devices
        val self = service.username
        if (!list.isNullOrEmpty() && self != null) {
            item(key = "ownQr") {
                val payload = remember(list) { E2eeOwnSafety.payload(self, list) }
                val number = remember(payload) { E2eeOwnSafety.number(payload) }
                Column(Modifier.fillMaxWidth().padding(top = Grid.section), horizontalAlignment = Alignment.CenterHorizontally) {
                    QrImage(payload, modifier = Modifier.padding(bottom = Grid.gutter))
                    SafetyDigits(number)
                    // Keep the comparison note with the number it explains.
                    Text(
                        "Compare the safety number with what your contacts see for you. It changes when you add or remove a device.",
                        color = c.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = Grid.margin, end = Grid.margin, top = Grid.unit * 2),
                    )
                }
            }
        }
        settingsSection(
            key = "devices",
            header = if (status?.ktAlarm == true) "⚠︎ Key transparency alert" else null,
            footer = footer,
            rows = (list ?: emptyList()).map<E2eeDevice, RowContent> { d ->
                {
                    val own = d.deviceId == status?.deviceId
                    var detail = "Key log entry ${d.ktSeq}"
                    if (d.service) detail += " · Organization archive"
                    if (own) detail += " · This device"
                    if (status?.ktAlarm == true && d.deviceId == unknown) detail += " · Unknown device"
                    val row: RowContent = {
                        SettingsRow(
                            title = d.deviceId,
                            subtitle = detail,
                            titleColor = if (status?.ktAlarm == true && d.deviceId == unknown) c.error else null,
                        )
                    }
                    if (own || d.service) {
                        row()
                    } else {
                        SwipeActionRow(label = "Remove", color = c.error, onSwipe = {
                            confirmation = Confirmation(
                                "Remove This Device?",
                                "Device ${d.deviceId} is removed from your encryption devices and can't read new encrypted messages. " +
                                    "This can't be undone; that device would need to be linked again.",
                                "Remove",
                            ) {
                                scope.launch {
                                    try {
                                        service.removeDevice(d.deviceId)
                                        attempt++
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        alerts.show("Device not removed", E2eeTexts.error(e))
                                    }
                                }
                            }
                        }, content = row)
                    }
                }
            },
        )
    }
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
}

/**
 * Encryption → Backup & Restore (ports `EncryptionBackupViewController`): whether the account has an encrypted
 * server backup and how it is wrapped (passkey PRF or recovery key), backing up, restoring and deleting it. The
 * backup is encrypted on this device before upload; nothing is uploaded without the user choosing to.
 */
@Composable
internal fun BackupScreen(service: E2eeService, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val state by service.state.collectAsState()
    val status = (state as? E2eeServiceState.Running)?.status
    val policy = status?.policy
    val locked = status?.locked == true
    val usable = status != null && !locked

    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var backup by remember { mutableStateOf<E2eeBackupStatus?>(null) }
    var backupLoaded by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var recoveryKeyShown by remember { mutableStateOf<String?>(null) }
    var restoreKey by remember { mutableStateOf("") }
    var restored by remember { mutableStateOf<String?>(null) }
    var replaceWith by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(status != null, reload) {
        if (status == null) return@LaunchedEffect
        backup = runCatching { service.backupStatus() }.getOrNull()
        backupLoaded = true
    }

    /** Runs one operation; errors show as an alert, a cancelled passkey sheet is quiet. */
    fun op(title: String, block: suspend () -> Unit) {
        busy = true
        notice = null
        scope.launch {
            try {
                block()
                reload++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!E2eeTexts.isPasskeyCancellation(e)) alerts.show(title, E2eeTexts.error(e))
            } finally {
                busy = false
            }
        }
    }

    val saveKeyFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val key = recoveryKeyShown ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write((key + "\n").toByteArray()) }
                        ?: error("couldn't open the file")
                }
            }.onFailure { alerts.show("Recovery key not saved", it) }
        }
    }

    val b = backup
    SettingsScaffold(title = "Backup & Restore", onBack = onBack) {
        settingsSection(
            key = "status",
            footer = when (policy?.backupMode) {
                E2eePolicy.BackupMode.FORBIDDEN -> "Your organization doesn't allow encryption backups. Link another device to keep your history."
                E2eePolicy.BackupMode.REQUIRED -> "Your organization requires a backup. It is encrypted on this device before upload; the server can't read it."
                else -> "Without a backup, your encrypted history lives only on this device and devices you link. " +
                    "A backup is encrypted on this device before upload; the server can't read it. Uploaded files are not part of encryption."
            },
            rows = listOf<RowContent>(
                {
                    SettingsRow(
                        title = "Backup",
                        value = when {
                            !backupLoaded -> "…"
                            b == null -> "Off — devices only"
                            b.passkey -> "On, protected by your passkey · last backed up ${relativeTime(b.updatedAt, 0)}"
                            else -> "On, protected by your recovery key · last backed up ${relativeTime(b.updatedAt, 0)}"
                        },
                    )
                },
            ),
        )
        if (status != null && policy?.backupMode != E2eePolicy.BackupMode.FORBIDDEN) {
            settingsSection(
                key = "actions",
                rows = buildList<RowContent> {
                    if (service.passkeysAvailable) {
                        add {
                            SettingsRow(
                                title = if (b?.passkey == true) "Back Up Again with Passkey" else "Back Up with Passkey",
                                titleColor = if (usable) c.link else null,
                                onClick = if (usable && !busy) ({
                                    if (b != null) replaceWith = "passkey"
                                    else op("Backup not saved") { service.backupWithPasskey() }
                                }) else null,
                            )
                        }
                    } else {
                        add {
                            SettingsRow(
                                title = "Passkey Backup Unavailable",
                                subtitle = E2eeTexts.PRF_UNSUPPORTED,
                            )
                        }
                    }
                    add {
                        SettingsRow(
                            title = if (b?.passkey == false) "Back Up Again with New Recovery Key" else "Back Up with Recovery Key",
                            titleColor = if (usable) c.link else null,
                            onClick = if (usable && !busy) ({
                                if (b != null) replaceWith = "recovery"
                                else op("Backup not saved") { recoveryKeyShown = service.backupWithRecoveryKey() }
                            }) else null,
                        )
                    }
                },
            )
        }
        if (b != null) {
            settingsSection(
                key = "manage",
                rows = buildList<RowContent> {
                    add {
                        if (b.passkey) {
                            SettingsRow(
                                title = "Restore from Backup…",
                                titleColor = if (usable) c.link else null,
                                subtitle = "Imports backed-up history and OpenPGP keys. This device keeps its own encryption identity.",
                                onClick = if (usable && !busy) ({
                                    op("Not restored") {
                                        val r = service.restoreWithPasskey()
                                        restored = restoreMessage(r.archivedRows, r.pgpConflicts.size)
                                    }
                                }) else null,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth().padding(Grid.margin), verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                                Text(
                                    "Restore from Backup",
                                    color = c.chatText,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    "Imports backed-up history and OpenPGP keys. This device keeps its own encryption identity.",
                                    color = c.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                OutlinedTextField(
                                    value = restoreKey,
                                    onValueChange = { restoreKey = it },
                                    label = { Text("Recovery key") },
                                    singleLine = true,
                                    enabled = usable && !busy,
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                                    modifier = Modifier.fillMaxWidth().testTag("restoreRecoveryKey"),
                                )
                                TextButton(
                                    enabled = usable && !busy && E2eeRecoveryKey.isWellFormed(restoreKey),
                                    onClick = {
                                        op("Not restored") {
                                            val r = service.restoreWithRecoveryKey(restoreKey)
                                            restoreKey = ""
                                            restored = restoreMessage(r.archivedRows, r.pgpConflicts.size)
                                        }
                                    },
                                ) { Text("Restore with Recovery Key") }
                                if (restoreKey.isNotBlank() && !E2eeRecoveryKey.isWellFormed(restoreKey)) {
                                    Text("That isn't a valid recovery key", color = c.error, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (policy?.backupMode != E2eePolicy.BackupMode.REQUIRED) {
                        add {
                            SettingsRow(
                                title = "Delete Backup…",
                                titleColor = if (usable) c.error else null,
                                onClick = if (usable && !busy) ({ confirmDelete = true }) else null,
                            )
                        }
                    }
                },
            )
        }
        notice?.let { text -> item(key = "notice") { Text(text, color = c.submitGreen, modifier = Modifier.padding(top = Grid.gutter).testTag("encryptionNotice")) } }
    }

    replaceWith?.let { wrap ->
        val current = if (b?.passkey == true) "passkey" else "recovery key"
        AlertDialog(
            onDismissRequest = { replaceWith = null },
            title = { Text("Replace Backup?") },
            text = {
                AlertMessage(
                    if (b?.passkey == (wrap == "passkey")) "The current backup is replaced with a new one."
                    else "The current backup is replaced. It will no longer open with your $current.",
                )
            },
            dismissButton = { TextButton(onClick = { replaceWith = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(destructive = true, onClick = {
                    replaceWith = null
                    if (wrap == "passkey") op("Backup not saved") { service.backupWithPasskey() }
                    else op("Backup not saved") { recoveryKeyShown = service.backupWithRecoveryKey() }
                }) { Text("Replace") }
            },
        )
    }
    if (confirmDelete) {
        var acknowledged by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete Backup?") },
            text = {
                Column {
                    AlertMessage("The encrypted backup is deleted from the server. Only these devices will retain your history; losing them means losing your history.")
                    Row {
                        Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
                        Text("I understand that losing my devices means losing my history.")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(enabled = acknowledged, destructive = true, onClick = {
                    confirmDelete = false
                    op("Backup not deleted") {
                        service.deleteBackup()
                        notice = "Backup turned off — devices only"
                    }
                }) { Text("Delete") }
            },
        )
    }
    restored?.let { message ->
        AlertDialog(
            onDismissRequest = { restored = null },
            title = { Text("Backup Restored") },
            text = { AlertMessage(message) },
            confirmButton = { TextButton(onClick = { restored = null }) { Text("OK") } },
        )
    }
    recoveryKeyShown?.let { key ->
        RecoveryKeyDialog(
            key = key,
            onCopy = { copySensitive(context, "Recovery key", key) },
            onSave = { saveKeyFile.launch("ircfiber-recovery-key-${service.username ?: "account"}.txt") },
            onDone = { recoveryKeyShown = null; notice = "Backed up with your recovery key"; reload++ },
        )
    }
    ErrorDialog(alerts)
}

/** The restored-history report (EncryptionBackupViewController's `showRestored`). */
private fun restoreMessage(rows: Int, conflicts: Int): String =
    "$rows messages were restored. Older messages that weren't backed up can't be recovered." +
        if (conflicts > 0) "\n\n${E2eeTexts.pgpConflicts(conflicts)}" else ""

/**
 * Encryption → OpenPGP Key (ports `EncryptionPGPViewController`): your own private key for signed OpenPGP
 * conversations with people who use other OpenPGP clients, its fingerprint and a local passphrase. A newly
 * imported key replaces the current one for sending; earlier keys are kept to decrypt older messages.
 */
@Composable
private fun PgpScreen(service: E2eeService, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val state by service.state.collectAsState()
    val status = (state as? E2eeServiceState.Running)?.status
    val locked = status?.locked == true
    val usable = status != null && !locked

    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var fingerprint by remember { mutableStateOf<String?>(null) }
    var fingerprintLoaded by remember { mutableStateOf(false) }
    var oldKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var importOpen by remember { mutableStateOf(false) }
    var passphraseOpen by remember { mutableStateOf(false) }

    LaunchedEffect(status != null, reload) {
        if (status == null) return@LaunchedEffect
        fingerprint = if (locked) null else runCatching { service.ownKeyFingerprint() }.getOrNull()
        fingerprintLoaded = !locked
        oldKeys = if (locked) emptyList() else runCatching { service.oldKeyFingerprints() }.getOrDefault(emptyList())
    }

    SettingsScaffold(title = "OpenPGP Key", onBack = onBack) {
        settingsSection(
            key = "pgp",
            footer = "Used for conversations you switch to OpenPGP mode. Importing another key keeps the previous " +
                "ones for decrypting older messages. Your key is stored encrypted on this device and included in " +
                "encrypted backups.",
            rows = buildList<RowContent> {
                add {
                    SettingsRow(
                        title = "Your Key",
                        value = when {
                            locked -> "Locked"
                            !fingerprintLoaded -> "…"
                            else -> fingerprint?.let { formatFingerprint(it) } ?: "None imported"
                        },
                    )
                }
                add {
                    SettingsRow(
                        title = if (fingerprint == null) "Import Private Key…" else "Import a Different Key…",
                        titleColor = if (usable) c.link else null,
                        onClick = if (usable && !busy) ({ importOpen = true }) else null,
                    )
                }
                if (fingerprint != null) {
                    add {
                        SettingsRow(
                            title = "Set Local Passphrase…",
                            titleColor = if (usable) c.link else null,
                            onClick = if (usable && !busy) ({ passphraseOpen = true }) else null,
                        )
                    }
                }
            },
        )
        if (oldKeys.isNotEmpty()) {
            settingsSection(
                key = "pgpOld",
                header = "Previous Keys (Decrypt Only)",
                footer = "These keys are no longer used to send. They stay on this device to decrypt messages sent to them before.",
                rows = oldKeys.map<String, RowContent> { print ->
                    { SettingsRow(title = formatFingerprint(print), modifier = Modifier.testTag("pgpOldKey")) }
                },
            )
        }
    }

    if (importOpen) PgpImportDialog(service, onDone = { importOpen = false; reload++ })
    if (passphraseOpen) PassphraseDialog(service, onDone = { passphraseOpen = false })
    ErrorDialog(alerts)
}

/** The recovery key, shown once: copy or save only on the user's explicit action; Done after "I saved it". */
@Composable
private fun RecoveryKeyDialog(key: String, onCopy: () -> Unit, onSave: () -> Unit, onDone: () -> Unit) {
    var saved by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Your Recovery Key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                AlertMessage("Write this key down or save it somewhere safe. It's the only way to restore your backup without your devices, and it won't be shown again.")
                SelectionContainer { Text(key, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("recoveryKey")) }
                Row {
                    TextButton(onClick = onCopy) { Text("Copy") }
                    TextButton(onClick = onSave) { Text("Save to File…") }
                }
                Row(Modifier.heightIn(min = Grid.tapTarget), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saved, onCheckedChange = { saved = it }, modifier = Modifier.testTag("recoveryKeySaved"))
                    Text("I saved the key somewhere else")
                }
            }
        },
        confirmButton = { TextButton(enabled = saved, onClick = onDone) { Text("Done") } },
    )
}

/** OpenPGP own-key import with every outcome the runtime reports, and the local passphrase for a key without one. */
@Composable
private fun PgpImportDialog(service: E2eeService, onDone: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    var armored by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var localPassphrase by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<E2eePgpImport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = E2eeTexts.error(e)
            } finally {
                busy = false
            }
        }
    }

    val r = result
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Import OpenPGP Private Key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                if (r == null || r.error) {
                    OutlinedTextField(
                        value = armored,
                        onValueChange = { armored = it },
                        label = { Text("-----BEGIN PGP PRIVATE KEY BLOCK-----") },
                        minLines = 3,
                        maxLines = 6,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("pgpArmored"),
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("Key passphrase (if any)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                r?.let {
                    Text(
                        it.text + (it.fingerprint?.let { f -> " · ${formatFingerprint(f)}" } ?: ""),
                        color = if (it.error) c.error else if (it.issue == "ok") c.submitGreen else c.textSecondary,
                        modifier = Modifier.testTag("pgpImportResult"),
                    )
                }
                if (r?.issue == "no_passphrase") {
                    OutlinedTextField(
                        value = localPassphrase,
                        onValueChange = { localPassphrase = it },
                        label = { Text("New passphrase for this device") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { AlertMessage(it) }
            }
        },
        confirmButton = {
            when {
                r == null || r.error -> TextButton(enabled = !busy && armored.isNotBlank(), onClick = {
                    run {
                        val outcome = service.importOwnKey(armored.trim(), passphrase)
                        result = outcome
                        if (outcome.stored) {
                            armored = ""
                            passphrase = ""
                        }
                    }
                }) { Text("Import") }
                r.issue == "no_passphrase" -> TextButton(enabled = !busy && localPassphrase.isNotEmpty(), onClick = {
                    run {
                        service.setLocalPassphrase(localPassphrase)
                        localPassphrase = ""
                        onDone()
                    }
                }) { Text("Set Passphrase") }
                else -> TextButton(onClick = onDone) { Text("Done") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(if (r?.stored == true) "Close" else "Cancel") } },
    )
}

/** The local passphrase protecting the OpenPGP key on this device (`askPassphrase`). */
@Composable
private fun PassphraseDialog(service: E2eeService, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Local Passphrase") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                AlertMessage("Protects your OpenPGP key on this device.")
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { AlertMessage(it) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = !busy && passphrase.isNotEmpty(), onClick = {
                busy = true
                scope.launch {
                    try {
                        service.setLocalPassphrase(passphrase)
                        onDone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = E2eeTexts.error(e)
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Save") }
        },
    )
}

private suspend fun forgetDrafts(context: Context, service: E2eeService) {
    val userId = service.userId ?: return
    withContext(Dispatchers.IO) { runCatching { E2eePendingDrafts.removeAccount(context, service.apiOrigin, userId) } }
}

/** `ABCD 1234 …` groups of 4 for a hex fingerprint. */
internal fun formatFingerprint(hex: String): String = hex.uppercase().chunked(4).joinToString(" ")
