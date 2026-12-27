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
    suspend fun join(roomId: String)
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

    /** The account whose pushes this center accepts (null: none bound yet, e.g. a fresh FCM process). */
    fun boundAccount(): String? = accountId

    /** The voice owner, set by the session owner (join/leave/current room for the drop watcher). */
    var voice: CallVoice? = null

    fun bind(account: String?) {
        if (accountId == account) return
        accountId = account
        _incoming.value = null
        _outgoing.value = null
        _active.value = null
        _recent.value = emptyList()
        _localIntent.value = null
        _lastError.value = null
        _joinedCallRoom.value = false
        ringback.stop()
        if (account != null) scope.launch { reconcile() }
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
        _lastError.value = null
        try {
            val call = calls.startCall(networkId, nick)
            _localIntent.value = call.id
            _outgoing.value = call
            upsertRecent(call)
            ringback.startOutgoing()
        } catch (e: CallException) {
            _lastError.value = e.error
            toast(callErrorText(e.error, nick))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _lastError.value = CallError.FAILED
            toast(callErrorText(CallError.FAILED, nick))
        }
    }

    /** Answers the ringing call: joins its voice room when the answer came from here. */
    suspend fun answer(id: String) {
        _lastError.value = null
        try {
            _localIntent.value = id
            val call = calls.answerCall(id)
            onCallEvent("answered", call)
        } catch (e: CallException) {
            _localIntent.value = null
            val current = _incoming.value?.takeIf { it.id == id }
            _lastError.value = e.error
            toast(callErrorText(e.error, current?.nick.orEmpty()))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _localIntent.value = null
            _lastError.value = CallError.FAILED
        }
    }

    suspend fun decline(id: String) {
        try {
            onCallEvent("ended", calls.declineCall(id))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // A racing callee action (missed sweep, duplicate tap) already ended it.
        }
    }

    suspend fun cancel(id: String) {
        try {
            onCallEvent("ended", calls.cancelCall(id))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Already ended server-side; the event (or sweep) converges the state.
        }
    }

    suspend fun end(id: String) {
        try {
            onCallEvent("ended", calls.endCall(id))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Already ended server-side; the event (or sweep) converges the state.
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
                        scope.launch { joinCallRoom(call) }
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
        if (_incoming.value?.id == call.id) _incoming.value = null
        if (_outgoing.value?.id == call.id) _outgoing.value = null
        if (_active.value?.id == call.id) {
            _active.value = null
            _joinedCallRoom.value = false
        }
        if (_localIntent.value == call.id) _localIntent.value = null
        ringback.stop()
        val roomId = call.roomId
        if (roomId != null && voice?.currentRoomId() == roomId) {
            scope.launch { runCatching { voice?.leave(roomId) } }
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
        try {
            v.join(roomId)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // App checks (IllegalStateException) carry fixed text; SDK messages can carry URLs, so class only.
            android.util.Log.w("FiberIRC/calls", "call room join failed: ${e.javaClass.simpleName}" +
                if (e is IllegalStateException) ": ${e.message}" else "")
            // The room can be missing from a stale snapshot: one refresh + retry.
            try {
                v.refresh()
                v.join(roomId)
            } catch (e2: Exception) {
                if (e2 is kotlinx.coroutines.CancellationException) throw e2
                _lastError.value = CallError.FAILED
                end(call.id)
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
        val account = accountId
        val list = calls.calls(MAX_RECENT_CALLS)
        if (account != accountId) return
        _recent.update { old -> (list + old).distinctBy { it.id }.sortedByDescending { it.createdAt }.take(MAX_RECENT_CALLS) }
        _incoming.value = list.firstOrNull { it.state == CallState.RINGING && it.direction == CallDirection.INCOMING }
        _outgoing.value = list.firstOrNull { it.state == CallState.RINGING && it.direction == CallDirection.OUTGOING }
        val active = list.firstOrNull { it.state == CallState.ACTIVE }
        _active.value = active
        if (active == null) {
            _joinedCallRoom.value = false
            ringback.stop()
        }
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
                upsertRecent(call)
                _incoming.value = call
                scope.launch { runCatching { reconcile() } }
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
                handleEnded(call)
                upsertRecent(call)
                scope.launch { runCatching { reconcile() } }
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
        if (_incoming.value?.id == id) return null
        return CallView(
            id = id, direction = CallDirection.INCOMING, networkId = networkId, nick = nick,
            state = CallState.RINGING, createdAt = data["createdAt"]?.toLongOrNull() ?: clock(),
            expiresAt = expiresAt,
        )
    }
}
