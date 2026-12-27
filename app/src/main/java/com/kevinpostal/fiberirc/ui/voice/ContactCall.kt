package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal val LocalVoiceDeps = staticCompositionLocalOf<Deps?> { null }

@Composable
internal fun voiceBlocked(nick: String): Boolean {
    val blocks = LocalVoiceDeps.current?.accountStores?.blockList ?: return true
    blocks.masks.collectAsState().value
    return blocks.isBlocked(nick)
}

@Composable
internal fun contactAction(client: IrcClient, nick: String, blocked: Boolean, known: Boolean = false,
                           host: String = ""): Pair<String, () -> Unit>? {
    val calls = LocalVoiceDeps.current?.callCenter ?: return null
    val net = client.settings.networkId
    fun eligible() = !blocked && nick.isNotBlank() && net.isNotBlank() && client.settings.networkId == net &&
        client.state == IrcState.CONNECTED && (!client.settings.viaBouncer || client.upstreamConnected && client.attachSynced) &&
        !nick.equals(client.nick, true) && !nick.equals("MemoServ", true) && !client.serviceIdentity(nick, host) &&
        !client.ignored(nick, host.takeIf { it.isNotBlank() })
    if (!eligible()) return null
    val outgoing by calls.outgoing.collectAsState()
    val ringing = outgoing
    if (ringing != null) return if (ringing.networkId == net && ringing.nick.equals(nick, true)) {
        "Cancel call" to { calls.contactAction(net, nick, ringing.id) }
    } else null
    if (calls.active.collectAsState().value != null || calls.incoming.collectAsState().value != null) return null
    var available by remember(client, nick, known) { mutableStateOf(known) }
    if (!known) LaunchedEffect(client, nick, calls) {
        while (true) {
            available = try { calls.available(net, nick) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            delay(60_000)
        }
    }
    val blocks = LocalVoiceDeps.current?.accountStores?.blockList ?: return null
    return if (available) "Call" to {
        if (!blocks.isBlocked(nick) && eligible()) calls.contactAction(net, nick, null)
    } else null
}

@Composable
internal fun ContactButton(client: IrcClient, nick: String, blocked: Boolean, known: Boolean = false) {
    val action = contactAction(client, nick, blocked, known) ?: return
    TextButton(onClick = action.second) { Text(action.first) }
}
