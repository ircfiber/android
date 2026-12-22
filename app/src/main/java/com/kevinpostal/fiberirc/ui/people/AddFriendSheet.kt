package com.kevinpostal.fiberirc.ui.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.people.FriendError
import com.kevinpostal.fiberirc.data.people.FriendException
import com.kevinpostal.fiberirc.data.people.PeopleStore
import com.kevinpostal.fiberirc.data.people.nickProblem
import com.kevinpostal.fiberirc.ui.components.Button
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.shell.HubToasts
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
 * The Add-friend sheet (ports iOS `AddFriendViewController`), half the screen high: the nick hint, a nick field, a
 * network picker only when more than one network is connected, and inline `nickProblem`/`FriendError` messages.
 */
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
    val title = stringResource(R.string.people_add_friend_title)
    val connected = remember(clients) { clients.filter { it.state == IrcState.CONNECTED } }
    var nick by remember { mutableStateOf("") }
    var networkId by remember(connected) {
        mutableStateOf(connected.firstOrNull()?.settings?.networkId.orEmpty())
    }
    var netMenuOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var serverError by remember { mutableStateOf<FriendError?>(null) }

    fun submit() {
        val trimmed = nick.trim()
        val hit = nickProblem(trimmed)
        if (hit.isNotEmpty()) {
            problem = hit
            return
        }
        if (adding) return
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
    }

    val focus = remember { FocusRequester() }
    PageSheet(onDismiss = onDismiss, medium = true) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(top = 22.dp).semantics { paneTitle = title },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.people_unverified_nick),
                style = MaterialTheme.typography.bodySmall,
                color = c.textSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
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
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("addFriendNick"),
            )
            if (connected.size > 1) {
                Box {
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
                                trailingIcon = {
                                    if (client.settings.networkId == networkId) {
                                        Icon(Icons.Rounded.Check, contentDescription = null, tint = c.link)
                                    }
                                },
                                onClick = {
                                    networkId = client.settings.networkId
                                    netMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }
            Button(
                onClick = ::submit,
                enabled = !adding,
                modifier = Modifier.fillMaxWidth().height(36.dp).testTag("addFriendSubmit"),
            ) {
                Text(
                    if (adding) stringResource(R.string.people_adding)
                    else stringResource(R.string.people_add_friend),
                )
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
