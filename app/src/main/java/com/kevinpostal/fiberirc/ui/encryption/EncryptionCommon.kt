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
import com.kevinpostal.fiberirc.data.e2ee.AudienceSnapshot
import com.kevinpostal.fiberirc.data.e2ee.backupStatus
import com.kevinpostal.fiberirc.data.e2ee.policy
import com.kevinpostal.fiberirc.data.e2ee.ReaderSelection
import com.kevinpostal.fiberirc.data.e2ee.unlockWithPasskey
import com.kevinpostal.fiberirc.data.e2ee.unlockWithRecoveryKey
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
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

/** Delivery uses the runtime's proven site identities, never an IRC account guessed to be a site account. */
@Composable
fun AudienceSheet(service: E2eeService, client: IrcClient, buffer: IrcBuffer, revision: Long, onDismiss: () -> Unit) {
    val state by service.state.collectAsState()
    val generation = (state as? E2eeServiceState.Running)?.generation
    androidx.compose.runtime.key(service, generation, client, client.connectionEpoch, buffer, buffer.name) {
        val selection = remember { ReaderSelection(service, client, buffer) }
        AudienceEditor(selection, buffer, client.nick, revision,
            (state as? E2eeServiceState.Running)?.status?.ktAlarm == false, onDismiss)
    }
}

@Composable
private fun AudienceEditor(selection: ReaderSelection, buffer: IrcBuffer, ownNick: String, revision: Long,
                           trusted: Boolean, onDismiss: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<AudienceSnapshot?>(null) }
    var audience by remember { mutableStateOf<E2eeAudience?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload, trusted) {
        audience = null
        snapshot = null
        error = null
        try {
            val result = selection.read()
            snapshot = result
            audience = result.audience
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Couldn’t verify channel readers. Check your connection and encryption."
        }
    }
    val members = remember(revision, buffer, ownNick) {
        buffer.members.filterNot { it.nick.equals(ownNick, ignoreCase = true) }
    }
    val a = audience
    val source = snapshot
    var query by remember { mutableStateOf("") }
    val verified = remember(source, members) { members.mapNotNull { source?.peer(it) } }
    val readers = remember(a, verified) { if (a == null) 0 else 1 + verified.count(a::allows) }
    val total = members.size + 1
    val nobody = a?.mode == E2eeAudience.Mode.ONLY && readers <= 1

    fun save() {
        val chosen = audience ?: return
        val before = snapshot ?: return
        saving = true
        scope.launch {
            try {
                selection.save(before, chosen)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Couldn’t confirm this change. Refresh readers and check your selection."
            } finally {
                saving = false
            }
        }
    }

    PageSheet(onDismiss = { if (!saving) onDismiss() }) {
        Column(Modifier.fillMaxSize()) {
            NavBar(
                "Choose who can read",
                leading = { NavCloseButton({ if (!saving) onDismiss() }) },
                trailing = { NavTextButton("Save", ::save, prominent = true,
                    enabled = trusted && !saving && a != null && !nobody && error == null) },
            )
            val current = a
            if (current == null || source == null || error != null) {
                Text(
                    error ?: "Loading…",
                    color = if (error != null) c.error else c.textSecondary,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(Grid.margin),
                )
                if (error != null) androidx.compose.material3.TextButton(onClick = { reload++ }) { Text("Refresh readers") }
                return@Column
            }
            androidx.compose.material3.OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text("Search nick or account") }, modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin))
            Text("$readers of $total can read · ${verified.size} verified peers", Modifier.padding(Grid.margin), color = c.textSecondary)
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "modes") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.margin)) {
                        for (mode in E2eeAudience.Mode.entries) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).clickable(enabled = !saving) {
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
                item(key = "membersHeader") {
                    Text(
                        when (current.mode) {
                            E2eeAudience.Mode.READY -> "Automatic · select a ready member to leave them out"
                            E2eeAudience.Mode.ONLY -> "Only these accounts"
                            E2eeAudience.Mode.EXCEPT -> "Everyone except"
                        },
                        color = c.sectionText,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = Grid.margin, end = Grid.margin, top = Grid.section, bottom = Grid.gutter),
                    )
                }
                items(members.filter {
                    query.isBlank() || it.nick.contains(query, true) || it.account.contains(query, true) ||
                        source.peer(it)?.account?.contains(query, true) == true
                }, key = { "member:${it.nick}" }) { member ->
                    val peer = source.peer(member)
                    val automatic = current.mode == E2eeAudience.Mode.READY
                    val checked = peer != null && (automatic || current.listed(peer))
                    fun select(on: Boolean) {
                        if (peer == null) return
                        audience = if (automatic) source.copy(audience = current).withAccess(peer, on)
                            else current.withListed(peer, on)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget)
                            .clickable(enabled = !saving && peer != null) { select(!checked) }
                            .padding(horizontal = Grid.margin),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, enabled = !saving && peer != null, onCheckedChange = ::select)
                        Column(Modifier.weight(1f)) {
                            Text(member.nick, color = c.chatText)
                            Text(peer?.account ?: "No verified encryption device",
                                color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        if (checked) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = c.accent)
                    }
                }
                item(key = "footer") {
                    Column(Modifier.fillMaxWidth().padding(Grid.margin)) {
                        Text(
                            if (nobody) "No one selected can read this" else "$readers of $total can read",
                            color = if (nobody) c.error else c.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("audienceCount"),
                        )
                        Text(
                            "Only members with a verified, ready identity can read. People left out see that a message wasn't addressed to them.",
                            color = c.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
