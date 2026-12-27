package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings → Blocked Users (ports `BlockedUsersViewController`): the nicks hidden by the account's shared ignore
 * list; swipe a row to unblock, or block a nick from the Add field. Both save the whole list
 * (POST /api/me/ignores) and apply only on success ([BlockListStore]).
 */
@Composable
fun BlockedUsersScreen(blockList: BlockListStore, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val masks by blockList.masks.collectAsStateWithLifecycle()
    val shell = com.kevinpostal.fiberirc.ui.shell.LocalHubPeople.current?.shell
    val revision = shell?.manager?.revision?.collectAsStateWithLifecycle()?.value
    val counts = remember(masks, revision) {
        masks.associateWith { mask -> shell?.clients.orEmpty().sumOf { client -> client.buffers.sumOf { buffer ->
            buffer.lines.count { line -> line.sender?.let { nick ->
                BlockListStore.nickPattern(mask)?.let { BlockListStore.glob(it, nick) }
                    ?: BlockListStore.glob(mask, "$nick!${line.senderMask.orEmpty()}")
            } == true }
        } } }
    }
    var removed by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    fun run(failure: String, action: suspend () -> Unit) {
        scope.launch {
            saving = true
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                alerts.show(failure, e)
            } finally {
                saving = false
            }
        }
    }

    fun add() {
        val nick = draft.trim()
        if (nick.isEmpty() || saving) return
        run("Couldn't ignore $nick") {
            blockList.changeMask(nick, remove = false)
            draft = ""
        }
    }

    SettingsScaffold(title = "Ignore list", onBack = onBack) {
        removed?.let { mask -> item(key = "undo") {
            TextButton(enabled = !saving, onClick = {
                run("Couldn't undo") { blockList.changeMask(mask, remove = false); removed = null }
            }) { Text("Undo removal of $mask") }
        } }
        item(key = "add") {
            Row(Modifier.fillMaxWidth().padding(top = Grid.section), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Nickname or nick!user@host") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = ::add, enabled = !saving && draft.isNotBlank()) { Text("Add") }
            }
        }
        if (masks.isEmpty()) {
            item(key = "empty") { SettingsRow("No blocked users", titleColor = c.textSecondary, centered = true) }
        } else {
            settingsSection(
                key = "nicks",
                rows = masks.map { mask ->
                    {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (shell == null) mask else "$mask · ${counts[mask]} matches", Modifier.weight(1f))
                            TextButton(enabled = !saving, onClick = {
                                run("Couldn't unignore $mask") { blockList.changeMask(mask, remove = true); removed = mask }
                            }) { Text("Unignore") }
                        }
                    }
                },
            )
        }
    }
    ErrorDialog(alerts)
}
