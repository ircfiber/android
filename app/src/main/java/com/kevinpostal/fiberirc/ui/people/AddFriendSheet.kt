package com.kevinpostal.fiberirc.ui.people

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.people.FriendError
import com.kevinpostal.fiberirc.data.people.FriendException
import com.kevinpostal.fiberirc.data.people.PeopleStore
import com.kevinpostal.fiberirc.data.people.nickProblem
import com.kevinpostal.fiberirc.ui.shell.HubToasts
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

private fun friendErrorMessage(error: FriendError): Int = when (error) {
    FriendError.ALREADY_FRIEND -> R.string.people_already_friend
    FriendError.FRIENDS_LIMIT -> R.string.people_friends_limit
    FriendError.NETWORK_NOT_FOUND -> R.string.people_network_not_found
    FriendError.BAD_NICK -> R.string.people_bad_nick
    FriendError.NOTE_TOO_LONG, FriendError.SAME_CONTACT, FriendError.FAILED ->
        R.string.people_request_failed
}

/**
 * The Add-friend sheet (Phase 5): a nick field, a network picker only when more than one network
 * is connected, inline `nickProblem`/`FriendError` messages, and a success or not-monitored toast.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddFriendSheet(
    people: PeopleStore,
    clients: List<IrcClient>,
    toasts: HubToasts,
    toastScope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState()
    val connected = remember(clients) { clients.filter { it.state == IrcState.CONNECTED } }
    var nick by remember { mutableStateOf("") }
    var networkId by remember(connected) {
        mutableStateOf(connected.firstOrNull()?.settings?.networkId.orEmpty())
    }
    var netMenuOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var serverError by remember { mutableStateOf<FriendError?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Grid.margin)
                .padding(bottom = 32.dp),
        ) {
            Text(
                stringResource(R.string.people_add_friend_title),
                style = MaterialTheme.typography.titleLarge,
                color = c.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.people_unverified_nick),
                style = MaterialTheme.typography.bodySmall,
                color = c.textSecondary,
            )
            Spacer(Modifier.height(12.dp))
            TextField(
                value = nick,
                onValueChange = {
                    nick = it
                    problem = ""
                    serverError = null
                },
                placeholder = { Text(stringResource(R.string.people_nick)) },
                singleLine = true,
                isError = problem.isNotEmpty() || serverError != null,
                supportingText = {
                    val message = when {
                        problem.isNotEmpty() -> context.getString(nickProblemMessageRes(problem))
                        serverError != null -> serverError?.let { context.getString(friendErrorMessage(it)) }
                        else -> null
                    }
                    if (message != null) Text(message, color = c.error)
                },
                modifier = Modifier.fillMaxWidth().testTag("addFriendNick"),
            )
            if (connected.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.people_network) + ": ",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.textSecondary,
                    )
                }
                TextButton(onClick = { netMenuOpen = true }) {
                    Text(
                        connected.firstOrNull { it.settings.networkId == networkId }
                            ?.settings?.networkName ?: networkId,
                    )
                }
                DropdownMenu(expanded = netMenuOpen, onDismissRequest = { netMenuOpen = false }) {
                    for (client in connected) {
                        DropdownMenuItem(
                            text = { Text(client.settings.networkName) },
                            onClick = {
                                networkId = client.settings.networkId
                                netMenuOpen = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val trimmed = nick.trim()
                    val hit = nickProblem(trimmed)
                    if (hit.isNotEmpty()) {
                        problem = hit
                        return@Button
                    }
                    if (adding) return@Button
                    adding = true
                    scope.launch {
                        try {
                            val (friend, monitored) = people.add(networkId, trimmed).getOrThrow()
                            // The sheet unmounts on dismiss, cancelling this scope: the toast needs a
                            // scope that survives (the People list's), or it never shows.
                            toastScope.launch {
                                toasts.show(
                                    if (monitored) context.getString(R.string.people_added_friend, friend.nick)
                                    else context.getString(R.string.people_not_monitored),
                                )
                            }
                            onDismiss()
                        } catch (e: FriendException) {
                            serverError = e.error
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            serverError = FriendError.FAILED
                        } finally {
                            adding = false
                        }
                    }
                },
                enabled = !adding,
                modifier = Modifier.fillMaxWidth().testTag("addFriendSubmit"),
            ) {
                Text(
                    if (adding) stringResource(R.string.people_adding)
                    else stringResource(R.string.people_add_friend),
                )
            }
        }
    }
}
