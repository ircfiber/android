package com.kevinpostal.fiberirc.ui.shell

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.api.snoozeActive
import com.kevinpostal.fiberirc.data.irc.*

/** Only newly appended DMs and actual MONITOR transitions may chime, never a replay or initial roster. */
@Composable
internal fun MessengerSounds(manager: IrcSessionManager, deps: Deps) {
    val context = LocalContext.current
    val clients by manager.clients.collectAsState()
    DisposableEffect(clients, manager) {
        val audio = context.getSystemService(AudioManager::class.java)
        val presence = mutableMapOf<IrcClient, MutableMap<String, Boolean>>()
        var tone: ToneGenerator? = null
        var last = 0L
        fun chime(client: IrcClient, signal: Int) {
            if (!client.isAppActive() || client.state != IrcState.CONNECTED || client.settings.viaBouncer && !client.attachSynced) return
            if (audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL || audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0) return
            val view = deps.notificationPolicy.view.value
            if (view == null) {
                if (deps.notificationPrefs.muteAll.value || !deps.notificationPrefs.notificationSound.value) return
            } else {
                val self = view.selfRef.orEmpty()
                val now = System.currentTimeMillis()
                if (!view.policy.resolveCell(self, "dm", "mobile") || !view.policy.resolveCell(self, "dm", "sound") ||
                    snoozeActive(view.policy.snoozeOf(self), now)) return
                val quiet = view.effective?.quietNow ?: view.status.quietNow
                val until = view.effective?.quietEndsAt ?: view.status.quietEndsAt
                if (quiet && (until == 0L || until > now)) return
            }
            val now = SystemClock.elapsedRealtime()
            if (now - last < 800) return
            last = now
            try {
                if (tone == null) tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 35)
                tone?.startTone(signal, 120)
            } catch (_: RuntimeException) { tone?.release(); tone = null }
        }
        val listener = object : IrcClientListener {
            override fun onStateChanged(client: IrcClient, state: IrcState, error: Throwable?) {
                if (state != IrcState.CONNECTED) presence.remove(client)
            }
            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                if (!deps.deviceSettings.settings.value.messengerMessageSound || buffer.kind != IrcBufferKind.QUERY) return
                if (line.kind != IrcLineKind.MESSAGE && line.kind != IrcLineKind.ACTION || line.send != null || line.redacted) return
                val sender = line.sender ?: return
                if (sender.equals(client.nick, true) || client.ignored(sender, line.senderMask) || client.isMuted(buffer)) return
                chime(client, ToneGenerator.TONE_PROP_BEEP)
            }
            override fun presenceChanged(client: IrcClient) {
                if (!deps.deviceSettings.settings.value.messengerPresenceSound) { presence.remove(client); return }
                val known = presence.getOrPut(client) { mutableMapOf() }
                for (friend in deps.people.friends.value) {
                    if (friend.networkId != client.settings.networkId) continue
                    val current = client.presence(friend.nick) ?: continue
                    val old = known.put(friend.id, current) ?: continue
                    if (current == old || client.ignored(friend.nick, null) || client.buffer(friend.nick)?.let(client.isMuted) == true) continue
                    chime(client, if (current) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK)
                }
            }
        }
        clients.forEach { it.addObserver(listener); listener.presenceChanged(it) }
        onDispose { clients.forEach { it.removeObserver(listener) }; tone?.release() }
    }
}
