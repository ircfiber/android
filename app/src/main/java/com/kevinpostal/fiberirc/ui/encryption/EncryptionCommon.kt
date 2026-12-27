package com.kevinpostal.fiberirc.ui.encryption

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.e2ee.E2eeAudience
import com.kevinpostal.fiberirc.data.e2ee.E2eeBackupStatus
import com.kevinpostal.fiberirc.data.e2ee.E2eeRecoveryKey
import com.kevinpostal.fiberirc.data.e2ee.E2eeService
import com.kevinpostal.fiberirc.data.e2ee.E2eeServiceState
import com.kevinpostal.fiberirc.data.e2ee.E2eeTexts
import com.kevinpostal.fiberirc.data.e2ee.audience
import com.kevinpostal.fiberirc.data.e2ee.backupStatus
import com.kevinpostal.fiberirc.data.e2ee.policy
import com.kevinpostal.fiberirc.data.e2ee.setAudience
import com.kevinpostal.fiberirc.data.e2ee.unlockWithPasskey
import com.kevinpostal.fiberirc.data.e2ee.unlockWithRecoveryKey
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.Checkbox
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A QR code of [text] (black on a white card so any camera reads it in dark mode too). */
@Composable
fun QrImage(text: String, size: Dp = 200.dp, modifier: Modifier = Modifier) {
    val image = remember(text) { runCatching { QrCodes.bitmap(QrCodes.encode(text)).asImageBitmap() }.getOrNull() } ?: return
    QrCard(image, size, modifier)
}

/** A PNG QR the runtime drew (`qrDataUrl`). */
@Composable
fun QrPng(png: ByteArray, size: Dp = 200.dp, modifier: Modifier = Modifier) {
    val image = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() } ?: return
    QrCard(image, size, modifier)
}

@Composable
private fun QrCard(image: ImageBitmap, size: Dp, modifier: Modifier) {
    Image(
        bitmap = image,
        contentDescription = "QR code",
        filterQuality = FilterQuality.None,
        modifier = modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp).testTag("qrCode"),
    )
}

/** Digits in a monospace face, grouped as given ("01234 56789 …"). */
@Composable
fun SafetyDigits(number: String, modifier: Modifier = Modifier) {
    Text(
        number,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodyLarge,
        color = LocalFiberIrcColors.current.chatText,
        modifier = modifier.testTag("safetyNumber"),
    )
}

/**
 * Unlock when the account or this device requires it: a passkey (PRF) when this device has a passkey provider and an
 * enrolled credential, else the explicit not-supported explanation; a recovery key only when unlock isn't required
 * by the organization and a recovery-key backup exists (the runtime proves the key against that backup).
 * Ports `EncryptionPrompts.EncryptionUnlock` through the components' `AlertDialog` contract.
 */
@Composable
fun UnlockDialog(service: E2eeService, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by service.state.collectAsState()
    val policy = (state as? E2eeServiceState.Running)?.status?.policy
    var backup by remember { mutableStateOf<E2eeBackupStatus?>(null) }
    var backupLoaded by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        backup = runCatching { service.backupStatus() }.getOrNull()
        backupLoaded = true
    }
    val orgRequired = policy?.requireUnlock == true
    val recoveryAllowed = !orgRequired && backup?.passkey == false
    val passkeys = service.passkeysAvailable

    fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A cancelled passkey sheet leaves the dialog as it was.
                error = if (E2eeTexts.isPasskeyCancellation(e)) null else E2eeTexts.error(e)
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Unlock Encryption") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                AlertMessage(
                    if (orgRequired) "Your organization requires a passkey to unlock encrypted messages on this device."
                    else "Encrypted messages on this device are locked until you unlock them.",
                )
                if (!passkeys) AlertMessage(E2eeTexts.PRF_UNSUPPORTED)
                if (recoveryAllowed) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("Recovery key") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().testTag("unlockRecoveryKey"),
                    )
                } else if (backupLoaded && !orgRequired && !passkeys) {
                    AlertMessage("Without a recovery-key backup this device can't be unlocked here. You can remove this device's keys in Settings → Encryption and link it again.")
                }
                error?.let { AlertMessage(it) }
            }
        },
        confirmButton = {
            if (passkeys) {
                TextButton(enabled = !busy, onClick = { run { service.unlockWithPasskey(service.unlockCredentialId()) } }) {
                    Text("Unlock with Passkey")
                }
            }
            if (recoveryAllowed) {
                TextButton(
                    enabled = !busy && E2eeRecoveryKey.isWellFormed(key),
                    onClick = { run { service.unlockWithRecoveryKey(key) } },
                ) { Text("Unlock with Recovery Key") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * A channel's encrypted audience (web `AudiencePopover`, iOS `AudiencePickerViewController`): Everyone /
 * Everyone except… / Only…, over the channel's members that have an IRC account (a member without one can't read
 * encrypted messages). Saved per buffer on this device; the count follows membership changes. Presented as a
 * [PageSheet] with its own bar and Save.
 */
@Composable
fun AudienceSheet(service: E2eeService, api: com.kevinpostal.fiberirc.data.api.SiteApi, networkId: String, buffer: IrcBuffer, ownNick: String, revision: Long, onDismiss: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    var audience by remember { mutableStateOf<E2eeAudience?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        audience = try {
            service.audience(networkId, buffer.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = E2eeTexts.error(e)
            null
        }
    }
    val self = service.username.orEmpty()
    val members = remember(revision, buffer) {
        buffer.members.filter { !it.nick.equals(ownNick, ignoreCase = true) && !it.account.equals(self, ignoreCase = true) }
    }
    val a = audience
    var query by remember { mutableStateOf("") }
    val state by service.state.collectAsState()
    val ready = remember(networkId, buffer) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val candidates = members.map { it.account.lowercase() }.filter { it.isNotBlank() && it != "*" }.distinct()
    val trusted = (state as? E2eeServiceState.Running)?.status?.ktAlarm == false
    LaunchedEffect(candidates, trusted) {
        ready.keys.retainAll(candidates.toSet())
        if (!trusted) ready.clear() else for (account in candidates) {
            if (account !in ready) ready[account] = com.kevinpostal.fiberirc.ui.shell.readyReader(api, account)
        }
    }
    val accounts = candidates.filter { trusted && ready[it] == true }
    val readers = if (a == null) emptySet() else E2eeAudience.readers(accounts, a, self)
    val total = members.size + 1
    val nobody = a != null && a.mode == E2eeAudience.Mode.ONLY && readers.size <= 1

    fun save() {
        val chosen = audience ?: return
        saving = true
        scope.launch {
            try {
                check((service.state.value as? E2eeServiceState.Running)?.status?.ktAlarm == false &&
                    chosen.accounts.all { account -> ready[account] == true && buffer.members.any { it.account.equals(account, true) } }) {
                    "A selected account is no longer ready. Check the selection."
                }
                service.setAudience(networkId, buffer.name, if (chosen.mode == E2eeAudience.Mode.EVERYONE) E2eeAudience.EVERYONE else chosen)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = E2eeTexts.error(e)
            } finally {
                saving = false
            }
        }
    }

    PageSheet(onDismiss = { if (!saving) onDismiss() }) {
        Column(Modifier.fillMaxSize()) {
            NavBar(
                "Who Can Read",
                leading = { NavCloseButton({ if (!saving) onDismiss() }) },
                trailing = { NavTextButton("Save", ::save, prominent = true, enabled = !saving && a != null && !nobody) },
            )
            val current = a
            if (current == null) {
                Text(
                    error ?: "Loading…",
                    color = if (error != null) c.error else c.textSecondary,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(Grid.margin),
                )
                return@Column
            }
            androidx.compose.material3.OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text("Search nick or account") }, modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin))
            Text("${readers.size} of $total can read · ${accounts.size} verified accounts", Modifier.padding(Grid.margin), color = c.textSecondary)
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "modes") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.margin)) {
                        for (mode in E2eeAudience.Mode.entries) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).clickable {
                                    if (mode != current.mode) audience = E2eeAudience(mode, emptyList())
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(mode.title, color = c.chatText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                if (current.mode == mode) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = c.accent)
                            }
                            if (mode != E2eeAudience.Mode.entries.last()) Separator(start = Grid.margin)
                        }
                    }
                }
                if (current.mode == E2eeAudience.Mode.EVERYONE) {
                    items(members.filter { it.nick.contains(query, true) || it.account.contains(query, true) }, key = { it.nick }) { member ->
                        val verified = member.account.lowercase() in accounts
                        Text("${member.nick} · ${if (verified) "Ready" else "Not verified"}", color = c.chatText,
                            modifier = Modifier.fillMaxWidth().clickable(enabled = verified && ready.size == candidates.size) {
                                audience = E2eeAudience(E2eeAudience.Mode.ONLY, accounts - member.account.lowercase())
                            }.padding(Grid.margin))
                    }
                } else {
                    item(key = "membersHeader") {
                        Text(
                            if (current.mode == E2eeAudience.Mode.ONLY) "Only These Accounts" else "Everyone Except",
                            color = c.sectionText,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = Grid.margin, end = Grid.margin, top = Grid.section, bottom = Grid.gutter),
                        )
                    }
                    items(members.filter { it.nick.contains(query, true) || it.account.contains(query, true) }, key = { it.nick }) { m ->
                        val account = m.account.lowercase().takeIf { it in accounts }
                        val checked = account != null && account in current.accounts
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).clickable(enabled = account != null) {
                                val acct = account ?: return@clickable
                                audience = current.copy(accounts = if (checked) current.accounts - acct else (current.accounts + acct).distinct())
                            }.padding(horizontal = Grid.margin),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = account != null,
                                onCheckedChange = { on ->
                                    val acct = account ?: return@Checkbox
                                    audience = current.copy(accounts = if (on) (current.accounts + acct).distinct() else current.accounts - acct)
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(m.nick, color = c.chatText)
                                Text(
                                    account ?: "No verified encryption device",
                                    color = c.textSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (checked) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = c.accent)
                        }
                    }
                }
                item(key = "footer") {
                    Column(Modifier.fillMaxWidth().padding(Grid.margin)) {
                        Text(
                            if (nobody) "No one selected can read this" else "${readers.size} of $total can read",
                            color = if (nobody) c.error else c.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("audienceCount"),
                        )
                        Text(
                            "Only members signed in to an IRC account with an encryption device can read. People left out see that a message wasn't addressed to them.",
                            color = c.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        error?.let { Text(it, color = c.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}
