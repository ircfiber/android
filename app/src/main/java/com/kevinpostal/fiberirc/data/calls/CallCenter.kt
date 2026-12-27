package com.kevinpostal.fiberirc.data.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.people.ContactRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Ringback the caller hears while the callee rings. The incoming ring is the ringing notification's
 * channel sound ([CallNotifications]), so the system applies ringer mode, volume and Do Not Disturb.
 */
interface Ringback {
    fun startOutgoing()
    fun stop()
}

/** IRC Fiber's two-note ringback chime (`res/raw/fiber_ringback`, a 3 s loop) on the call-signalling stream. */
class SoundRingback(private val context: Context) : Ringback {
    private var player: MediaPlayer? = null

    override fun startOutgoing() {
        if (player != null) return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        player = MediaPlayer.create(context, R.raw.fiber_ringback, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)?.apply {
            isLooping = true
            start()
        }
    }

    override fun stop() {
        player?.release()
        player = null
    }
}

/** The voice side [CallCenter] drives to join/leave the call room (implemented by `VoiceRoomOwner`). */
interface CallVoice {
    fun currentSessionId(): String?
    suspend fun join(roomId: String, replacing: String?)
    suspend fun leave(roomId: String)
    suspend fun refresh()
    fun currentRoomId(): String?
}

/**
 * 1:1 call state for one account (an application-scoped singleton, reachable from
 * `FiberIrcMessagingService` and receivers; ports `stores/calls.svelte.ts`). Frames arrive from the
 * account socket (`VoiceRoomOwner.onCallFrame`) and from FCM ([handlePush]); Phase 8 presents the
 * incoming UI and notifications on top of [incoming].
 */
class CallCenter(
    private val calls: CallBackend,
    private val scope: CoroutineScope = MainScope(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ringback: Ringback,
) {
    companion object {
        const val MAX_RECENT_CALLS = 100
    }

    private val _incoming = MutableStateFlow<CallView?>(null)
    val incoming: StateFlow<CallView?> = _incoming.asStateFlow()
    private val _outgoing = MutableStateFlow<CallView?>(null)
    val outgoing: StateFlow<CallView?> = _outgoing.asStateFlow()
    private val _active = MutableStateFlow<CallView?>(null)
    val active: StateFlow<CallView?> = _active.asStateFlow()
    private val _recent = MutableStateFlow<List<CallView>>(emptyList())
    val recent: StateFlow<List<CallView>> = _recent.asStateFlow()
    private val _localIntent = MutableStateFlow<String?>(null)
    val localIntent: StateFlow<String?> = _localIntent.asStateFlow()
    /** The call whose room join already started: the answered frame arrives twice (reply and socket). */
    private var joinStartedFor: String? = null
    private val _lastError = MutableStateFlow<CallError?>(null)
    val lastError: StateFlow<CallError?> = _lastError.asStateFlow()
    /** Latched once our voice session reaches the active call's room (the drop watcher needs a real join). */
    private val _joinedCallRoom = MutableStateFlow(false)
    val joinedCallRoom: StateFlow<Boolean> = _joinedCallRoom.asStateFlow()
    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toasts: SharedFlow<String> = _toasts.asSharedFlow()
    /** Incoming calls that ended missed (socket frames and `call_missed` pushes): the missed notification. */
    private val _missedCalls = MutableSharedFlow<CallView>(extraBufferCapacity = 8)
    val missedCalls: SharedFlow<CallView> = _missedCalls.asSharedFlow()

    private var accountId: String? = null
    private var login = 0L
    private val signedIn = MutableStateFlow(false)
    private var callRevision = 0L
    private var dialing = false
    private var answering: String? = null
    private var joining: kotlinx.coroutines.Job? = null

    /** The account whose pushes this center accepts (null: none bound yet, e.g. a fresh FCM process). */
    fun boundAccount(): String? = accountId

    /** The voice owner, set by the session owner (join/leave/current room for the drop watcher). */
    var voice: CallVoice? = null

    fun bind(account: String?) {
        if (accountId == account) return
        accountId = account
        login++
        dialing = false
        answering = null
        joining?.cancel()
        joining = null
        joinStartedFor = null
        _incoming.value = null
        _outgoing.value = null
        _active.value = null
        _recent.value = emptyList()
        _localIntent.value = null
        _lastError.value = null
        _joinedCallRoom.value = false
        ringback.stop()
        signedIn.value = account != null
        if (account != null) onSocketOpen()
    }

    private fun toast(text: String) {
        _toasts.tryEmit(text)
    }

    private fun upsertRecent(call: CallView) {
        _recent.update { list ->
            (listOf(call) + list.filterNot { it.id == call.id }).take(MAX_RECENT_CALLS)
        }
    }

    internal suspend fun available(network: String, nick: String): Boolean {
        val id = accountId ?: return false
        val result = calls.callAvailability(listOf(ContactRef(network, nick)))
        return accountId == id && result.available.any { it.networkId == network && it.nick.equals(nick, true) }
    }
    internal fun contactAction(network: String, nick: String, cancelId: String?) {
        val id = accountId ?: return
        scope.launch {
            if (accountId != id) return@launch
            if (cancelId != null) {
                if (_outgoing.value?.id == cancelId) cancel(cancelId)
            } else if (_active.value == null && _outgoing.value == null && _incoming.value == null) start(network, nick)
        }
    }
    /** Dials `nick` on `networkId`: ringback until answered, ended or failed. */
    suspend fun start(networkId: String, nick: String) {
        fun busy() = _active.value != null || _outgoing.value != null || _incoming.value != null
        if (accountId == null || dialing || busy()) return
        val attempt = login
        dialing = true
        _lastError.value = null
        try {
            val reachable = available(networkId, nick)
            if (attempt != login || busy()) return
            if (!reachable) throw CallException(CallError.UNAVAILABLE, "Unavailable")
            val call = calls.startCall(networkId, nick)
            if (attempt != login) return
            // A socket answer or hang-up may have overtaken the HTTP reply.
            val latest = _recent.value.firstOrNull { it.id == call.id } ?: call
            if (latest.state == CallState.ENDED) return
            _localIntent.value = latest.id
            if (latest.state == CallState.ACTIVE) onCallEvent("answered", latest)
            else {
                onCallEvent("outgoing", latest)
                ringback.startOutgoing()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (attempt != login) return
            val error = (e as? CallException)?.error ?: CallError.FAILED
            _lastError.value = error
            toast(callErrorText(error, nick))
        } finally {
            if (attempt == login) dialing = false
        }
    }

    /** Answers the ringing call: joins its voice room when the answer came from here. */
    suspend fun answer(id: String) {
        // A notification can launch the activity before the session owner binds or the socket opens.
        if (accountId == null && kotlinx.coroutines.withTimeoutOrNull(5_000) { signedIn.first { it } } != true) return
        if (answering != null || accountId == null) return
        val attempt = login
        answering = id
        _lastError.value = null
        try {
            if (_incoming.value == null) reconcile()
            if (attempt != login || _incoming.value?.id != id) return
            val call = calls.answerCall(id)
            // Only the device whose answer succeeded owns the join, not a racing second tap.
            if (attempt != login || _recent.value.any { it.id == id && it.state == CallState.ENDED }) return
            _localIntent.value = id
            onCallEvent("answered", call)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (attempt != login) return
            val current = _incoming.value?.takeIf { it.id == id }
            val error = (e as? CallException)?.error ?: CallError.FAILED
            _lastError.value = error
            toast(callErrorText(error, current?.nick.orEmpty()))
        } finally {
            if (attempt == login) answering = null
        }
    }

    suspend fun decline(id: String) = finish { calls.declineCall(id) }
    suspend fun cancel(id: String) = finish { calls.cancelCall(id) }
    suspend fun end(id: String) = finish { calls.endCall(id) }

    private suspend fun finish(action: suspend () -> CallView) {
        val attempt = login
        try {
            val ended = action()
            if (attempt == login) onCallEvent("ended", ended)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // A racing tap or server sweep may have already finished it.
            if (attempt == login) onSocketOpen()
        }
    }

    /** Ends the active call (voice dock "End call"). */
    fun hangUp() {
        val id = _active.value?.id ?: return
        scope.launch { end(id) }
    }

    /** Routes one socket `call_event` frame (unknown shapes are dropped, never crashing). */
    fun onCallFrame(event: String, call: JsonObject) {
        val parsed = runCatching { parseCallView(call) }.getOrNull() ?: return
        onCallEvent(event, parsed)
    }

    /** The account socket (re)opened: reconcile ringing/active calls. */
    fun onSocketOpen() {
        scope.launch {
            runCatching { reconcile() }
        }
    }

    fun onCallEvent(event: String, call: CallView) {
        // A ringing frame past its expiry is a stale push redelivery: dropped entirely, never shown
        // and never tracked (an FCM push past expiry never reaches here either).
        if (event == "ringing" && call.expiresAt != null && call.expiresAt <= clock()) return
        val previous = _recent.value.firstOrNull { it.id == call.id }
        if (previous?.state == CallState.ENDED ||
            (previous?.state == CallState.ACTIVE && call.state == CallState.RINGING)) return
        callRevision++
        upsertRecent(call)
        when (event) {
            "ringing" -> {
                _incoming.value = call
            }
            "outgoing" -> {
                _outgoing.value = call
            }
            "answered" -> {
                // The answer reply and the socket frame both deliver this: only the first one joins voice.
                // A second join would replace the session just admitted.
                _active.value = call
                if (_incoming.value?.id == call.id) _incoming.value = null
                if (_outgoing.value?.id == call.id) _outgoing.value = null
                if (_localIntent.value == call.id) {
                    ringback.stop()
                    if (joinStartedFor != call.id) {
                        joinStartedFor = call.id
                        joining = scope.launch { joinCallRoom(call) }
                    }
                } else {
                    // Answered on another device: dismiss our ringing UI.
                    ringback.stop()
                }
            }
            "ended" -> handleEnded(call)
            else -> Unit
        }
    }

    private fun handleEnded(call: CallView) {
        if (joinStartedFor == call.id) {
            joining?.cancel()
            joining = null
            joinStartedFor = null
        }
        if (_incoming.value?.id == call.id) _incoming.value = null
        if (_outgoing.value?.id == call.id) _outgoing.value = null
        if (_active.value?.id == call.id) {
            _active.value = null
            _joinedCallRoom.value = false
        }
        if (_localIntent.value == call.id) {
            _localIntent.value = null
            ringback.stop()
        }
        val roomId = call.roomId
        val owner = voice
        val attempt = login
        if (roomId != null && owner != null && owner.currentRoomId() == roomId) {
            scope.launch {
                if (attempt == login && owner === voice && owner.currentRoomId() == roomId) runCatching { owner.leave(roomId) }
            }
        }
        if (call.direction == CallDirection.OUTGOING &&
            (call.endReason == "declined" || call.endReason == "missed" ||
                call.endReason == "busy" || call.endReason == "failed")
        ) {
            toast(callLabel(call, call.nick, clock()).text)
        }
        if (call.direction == CallDirection.INCOMING && call.endReason == "missed") {
            _missedCalls.tryEmit(call)
        }
    }

    private suspend fun joinCallRoom(call: CallView) {
        val roomId = call.roomId
        val v = voice
        if (roomId == null || v == null) {
            _lastError.value = CallError.FAILED
            end(call.id)
            return
        }
        // Retry a stale room, never a replacement decision. A new session on the same room
        // (or a session appearing where there was none) is not covered by the original intent.
        val replacing = v.currentSessionId()
        val attempt = login
        repeat(2) { index ->
            try {
                v.refresh()
                if (attempt != login || voice !== v || _localIntent.value != call.id || _active.value?.id != call.id) return
                if (v.currentSessionId() != replacing) {
                    _lastError.value = CallError.IN_PROGRESS
                    end(call.id)
                    return
                }
                v.join(roomId, replacing)
                return
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (attempt != login || _localIntent.value != call.id) return
                if (index == 1 || e is CallException) {
                    _lastError.value = (e as? CallException)?.error ?: CallError.FAILED
                    end(call.id)
                    return
                }
            }
        }
    }

    /** The voice session moved rooms: leaving the call room mid-call ends it. */
    fun onVoiceSessionChanged(roomId: String?) {
        val current = _active.value
        if (current == null) {
            _joinedCallRoom.value = false
            return
        }
        if (roomId == current.roomId) {
            _joinedCallRoom.value = true
            return
        }
        if (_joinedCallRoom.value) {
            _joinedCallRoom.value = false
            scope.launch { end(current.id) }
        }
    }

    /** Rebuilds ringing/active state from the server and upserts recent (socket open, foreground, push). */
    suspend fun reconcile() {
        if (accountId == null) return
        val attempt = login
        val revision = callRevision
        val response = calls.calls(MAX_RECENT_CALLS)
        if (attempt != login || revision != callRevision) return
        val now = clock()
        val known = _recent.value.associateBy { it.id }
        val list = response.mapNotNull { call ->
            val previous = known[call.id]
            when {
                previous?.state == CallState.ENDED && call.state != CallState.ENDED -> previous
                previous?.state == CallState.ACTIVE && call.state == CallState.RINGING -> previous
                call.state == CallState.RINGING && call.expiresAt != null && call.expiresAt <= now -> null
                else -> call
            }
        }
        // An interrupted socket can miss the terminal frame or the answer to our outgoing call.
        val active = list.firstOrNull { it.state == CallState.ACTIVE }
        val localId = _localIntent.value
        if (localId != null) {
            val local = list.firstOrNull { it.id == localId }
            if (local?.state == CallState.ENDED) handleEnded(local)
            else if (active?.id == localId && joinStartedFor != localId) onCallEvent("answered", active)
        }
        _recent.update { old -> (list + old).distinctBy { it.id }.sortedByDescending { it.createdAt }.take(MAX_RECENT_CALLS) }
        _incoming.value = list.firstOrNull { it.state == CallState.RINGING && it.direction == CallDirection.INCOMING }
        _outgoing.value = list.firstOrNull { it.state == CallState.RINGING && it.direction == CallDirection.OUTGOING }
        _active.value = active
        if (active == null) _joinedCallRoom.value = false
        if (_outgoing.value == null || _outgoing.value?.id != _localIntent.value) ringback.stop()
    }

    /** Marks unseen missed incoming calls with any of `members` seen, locally and on the server. */
    suspend fun markSeen(members: List<ContactRef>) {
        var changed = false
        val unseenByMember = HashSet<ContactRef>()
        _recent.update { list ->
            list.map { call ->
                val member = members.firstOrNull {
                    call.direction == CallDirection.INCOMING && call.endReason == "missed" && !call.seen &&
                        call.networkId == it.networkId && call.nick.equals(it.nick, ignoreCase = true)
                }
                if (member != null) {
                    changed = true
                    unseenByMember.add(member)
                    call.copy(seen = true)
                } else call
            }
        }
        if (!changed) return
        for (member in unseenByMember) {
            runCatching { calls.markCallsSeen(member.networkId, member.nick) }
        }
    }

    /**
     * Routes one FCM data payload (`call_ringing`/`call_ended`/`call_missed`, all strings). Payloads for
     * another account are ignored. Ringing past `expiresAt` is never shown; shown ringing also triggers a
     * reconcile once the API is reachable. (Phase 8 presents the incoming UI and notifications.)
     */
    fun handlePush(data: Map<String, String>) {
        val account = accountId ?: return
        if (data["userId"] != account) return
        when (data["category"]) {
            "call_ringing" -> {
                val call = pushRingingCall(data) ?: return
                onCallEvent("ringing", call)
                onSocketOpen()
            }
            "call_ended", "call_missed" -> {
                val endReason = if (data["category"] == "call_missed") "missed"
                else data["endReason"].orEmpty().ifEmpty { "completed" }
                val id = data["callId"] ?: return
                val known = _recent.value.firstOrNull { it.id == id }
                val call = known?.copy(state = CallState.ENDED, endReason = endReason, endedAt = clock())
                    ?: CallView(
                        id = id, direction = CallDirection.INCOMING,
                        networkId = data["networkId"].orEmpty(), nick = data["buffer"].orEmpty(),
                        state = CallState.ENDED, endReason = endReason, endedAt = clock(),
                    )
                onCallEvent("ended", call)
                onSocketOpen()
            }
            else -> Unit
        }
    }

    private fun pushRingingCall(data: Map<String, String>): CallView? {
        val id = data["callId"] ?: return null
        val expiresAt = data["expiresAt"]?.toLongOrNull() ?: return null
        if (expiresAt <= clock()) return null
        val networkId = data["networkId"] ?: return null
        val nick = data["nick"] ?: return null
        if (_incoming.value?.id == id || _recent.value.any { it.id == id && it.state != CallState.RINGING }) return null
        return CallView(
            id = id, direction = CallDirection.INCOMING, networkId = networkId, nick = nick,
            state = CallState.RINGING, createdAt = data["createdAt"]?.toLongOrNull() ?: clock(),
            expiresAt = expiresAt,
        )
    }
}
