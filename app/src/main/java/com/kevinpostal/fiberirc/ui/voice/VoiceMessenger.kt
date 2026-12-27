package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.voice.*
import com.kevinpostal.fiberirc.ui.shell.BufferKey
import kotlinx.coroutines.*

internal val LocalVoiceMessenger = staticCompositionLocalOf<((IrcClient, IrcBuffer) -> Unit)?> { null }

private data class Audience(val instance: String, val local: String, val people: Map<String, String>)

private fun VoiceRoomOwner.audience(roomId: String): Audience? {
    val s = state.value
    val local = s.session ?: return null
    if (s.pending || s.phase != "connected" || !local.ownedByThisClient || local.roomId != roomId ||
        local.status != VoiceSessionStatus.CONNECTED || !isVisible) return null
    val room = s.snapshot?.rooms?.firstOrNull { it.id == roomId } ?: return null
    val people = room.participants.orEmpty().asSequence().filter { !it.bot && it.accountId != accountId }
        .associate { it.sessionId to it.accountId }
    return if (people.isEmpty()) null else Audience(instanceId ?: return null, local.id, people)
}

internal class VoiceMessaging {
    var nicks by mutableStateOf<Map<String, String>>(emptyMap())
    var pending by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var version = 0L
    var open: ((VoiceParticipant) -> Unit)? = null
}

/** Keep discovery separate from delivery. Never turn a display name or stale channel membership into a query. */
@Composable
internal fun voiceMessaging(owner: VoiceRoomOwner, roomId: String, client: IrcClient?): VoiceMessaging? {
    val manager = LocalChannel.current?.manager ?: return null
    val stores = LocalVoiceDeps.current?.accountStores ?: return null
    val show = LocalVoiceMessenger.current ?: return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateFlow.collectAsState()
    if (client == null || phase != Lifecycle.State.RESUMED) return null
    manager.revision.collectAsState().value
    stores.blockList.masks.collectAsState().value
    val audience = owner.audience(roomId) ?: return null
    val epoch = client.connectionEpoch
    val network = client.settings.networkId
    fun connected() = lifecycle.currentState == Lifecycle.State.RESUMED && fiberVoiceClient(manager) === client &&
        network.isNotBlank() && client.settings.networkId == network && client.connectionEpoch == epoch &&
        client.state == IrcState.CONNECTED && (!client.settings.viaBouncer || client.upstreamConnected && client.attachSynced)
    fun allowed(nick: String): Boolean {
        if (!IrcClient.isValidNick(nick) || nick.toByteArray().size > 64 || nick.any { it.isISOControl() } ||
            nick.first() in (client.isupport["CHANTYPES"] ?: "#&+!") || ircFold(nick) == ircFold(client.nick) ||
            nick.equals("_server", true) || nick.equals("MemoServ", true) || client.serviceIdentity(nick, "") ||
            stores.blockList.isBlocked(nick) || client.ignored(nick, null) ||
            BufferKey(network, nick).string.lowercase() in stores.networkLayout.hub.hidden) return false
        return client.buffer(nick)?.kind?.let { it == IrcBufferKind.QUERY } ?: true
    }
    if (!connected()) return null
    return key(owner, roomId, client, epoch, audience) {
        val messages = remember { VoiceMessaging() }
        val scope = rememberCoroutineScope()
        val opener by rememberUpdatedState(show)
        fun current() = scope.isActive && connected() && owner.audience(roomId) == audience
        suspend fun query(session: String?): Map<String, String>? = try {
            withTimeoutOrNull(5_000) { owner.controlApi.participantNicks(roomId, session) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        LaunchedEffect(messages) {
            while (current()) {
                if (messages.pending == null) {
                    val version = messages.version
                    val nicks = query(null).orEmpty()
                    if (current() && messages.version == version) messages.nicks = nicks.filter { (id, nick) ->
                        id in audience.people && allowed(nick)
                    }
                }
                delay(30_000)
            }
        }
        messages.open = open@{ person ->
            val id = person.sessionId
            if (!current() || person.bot || audience.people[id] != person.accountId || messages.pending == id ||
                messages.nicks[id]?.let(::allowed) != true) return@open
            val ticket = ++messages.version
            messages.pending = id
            messages.error = null
            scope.launch {
                val nicks = query(id)
                if (!current() || messages.version != ticket) return@launch
                messages.pending = null
                val nick = nicks?.get(id)
                when {
                    nicks == null -> messages.error = "Could not verify the current nickname. Try again."
                    nick == null || !allowed(nick) -> {
                        messages.nicks = messages.nicks - id
                        messages.error = "This person is unavailable on IRC."
                    }
                    else -> {
                        messages.nicks = messages.nicks + (id to nick)
                        opener(client, client.queryBuffer(nick))
                    }
                }
            }
        }
        messages
    }
}
