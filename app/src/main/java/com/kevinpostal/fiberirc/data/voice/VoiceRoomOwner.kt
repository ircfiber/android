package com.kevinpostal.fiberirc.data.voice

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.twilio.audioswitch.AudioDevice
import com.twilio.audioswitch.AudioDeviceChangeListener
import io.livekit.android.*
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.*
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.util.LoggingLevel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.UUID

internal data class VoiceState(
    val snapshot: VoiceSnapshot? = null, val session: VoiceSession? = null,
    val phase: String = "disconnected", val pending: Boolean = false,
    val muted: Boolean = true, val deafened: Boolean = false,
    val error: String? = null, val errorCode: String? = null,
    val speakers: Set<String> = emptySet(), val devices: List<String> = emptyList(),
    val route: String? = null, val volume: Float = 1f, val openAudio: Boolean = false,
    val profile: VoiceAudioProfile = VoiceAudioProfile.SPEECH,
    val membershipSounds: Boolean = true, val participantVolumes: Map<String, Float> = emptyMap(),
    val micLevel: Float? = null,
    val media: VoiceMedia = VoiceMedia(), val talking: Boolean = false,
    val testError: String? = null, val screenBusy: Boolean = false, val micBusy: Boolean = false,
    val connectedAt: Long = 0, val recovery: VoiceRecovery? = null,
    val quality: Map<String, String> = emptyMap(), val shareAudio: Set<String> = emptySet(),
    val moderationPending: Boolean = false,
    val pin: VideoTileKey? = null,
    /** A camera publish is in flight (`requesting`, cancellable like the mic request). */
    val cameraBusy: Boolean = false,
    /** Which way the published camera faces (front after every fresh publish). */
    val frontCamera: Boolean = true,
    /** True while the room screen or mini player is visible: remote video subscribes only then. */
    val videoVisible: Boolean = false,
    /** Live remote/local video publications for tiles and the mini player. */
    val videoTracks: List<VoiceVideoTrackInfo> = emptyList(),
    /** `SystemClock.elapsedRealtime()` when the snapshot carrying the joined room's `watch` arrived; 0 without one. */
    val watchArrivedAt: Long = 0,
)

/** How often "Share link" asks again while the previous server browser is still closing, one second apart. */
private const val BROWSER_BUSY_RETRIES = 20
/** How often queued server-browser commands go out. */
private const val BROWSER_SEND_INTERVAL_MS = 50L

/** All SDK/native objects stay here, outside Compose and persistence. Main-thread confined. */
class VoiceRoomOwner(
    private val app: Application, private val site: SiteApi, private val http: OkHttpClient,
    private val baseUrl: String, private val deviceId: () -> String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transitions = Mutex()
    private val _state = MutableStateFlow(VoiceState())
    internal val state: StateFlow<VoiceState> = _state.asStateFlow()
    private var account: String? = null
    private var generation = 0L
    private var captureGeneration = 0L
    private var api: VoiceApi? = null
    private var events: VoiceEvents? = null
    private var room: Room? = null
    private data class OwnedTrack(val room: Room, val track: LocalAudioTrack)
    private val capture = VoiceCaptureLifecycle<OwnedTrack> { disposeTrack(it.room, it.track) }
    private val membershipCues = VoiceMembershipSounds(scope)
    private val membershipRule = VoiceMembershipRule()
    private val browserQueue = ArrayList<JsonObject>()
    private var browserSender: Job? = null
    private val micTest = VoiceMicTest(scope, { level ->
        _state.update { if (it.micLevel == level) it else it.copy(micLevel = level) }
    }, { testFailed() })
    private val gate = VoiceInputGate()
    private var release: Job? = null
    private var microphoneRequest = 0L
    private var cameraRequest = 0L
    private var screenRequest = 0L
    private var lastHealthy = 0L
    private var recoveryJob: Job? = null
    private var retryLeave: String? = null
    private var testRequest = 0L
    internal val accountId get() = account
    internal fun pin(key: VideoTileKey?) { _state.update { it.copy(pin = key) } }
    internal var requestScreen: (suspend () -> android.content.Intent?)? = null
    internal val preferences get() = app.getSharedPreferences("voice_device_preferences", 0)
    private var roomEvents: Job? = null
    private var reconcile: Job? = null
    private var refreshJob: Job? = null
    private var service: VoiceConnectionService? = null
    private var serviceReady: CompletableDeferred<VoiceConnectionService>? = null
    private var micQualified = false
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var deviceListener: AudioDeviceChangeListener? = null
    private var routeDevice: AudioDevice? = null
    private var visible = false
    /** Installed only by the visible Activity; never used from a service or a background first unmute. */
    var requestMicrophone: (suspend () -> Boolean)? = null
    /** Installed only by the visible Activity; never used from a service. */
    var requestCamera: (suspend () -> Boolean)? = null
    /**
     * True while the room's synced video has its web view on screen (set by the player, main thread only). The web
     * view takes audio focus for the video's sound, so a focus loss in that time is this app's own and must not
     * mute the microphone. When the player leaves, the call takes the focus back ([retakeAudioFocus]).
     */
    var watchPlayerMounted: Boolean
        get() = watchMounted
        set(value) {
            if (watchMounted == value) return
            watchMounted = value
            if (!value) retakeAudioFocus()
        }
    private var watchMounted = false
    private var retakenFocus: AudioFocusRequest? = null
    val actionGeneration: Long get() = generation
    val instanceId: String? get() = api?.instanceId
    val controlApi: VoiceApi get() = checkNotNull(api) { "Sign in to use Audio" }

    fun setVisible(value: Boolean) {
        visible = value
        if (!value) {
            micTest.stop()
            // The app entering background turns the camera off (unpublish + PATCH false); no camera
            // foreground-service type is added, so capture must not outlive the foreground.
            if (state.value.session?.camera == true) perform { setCameraEnabled(false) }
            releaseTalk(immediate = true)
        } else {
            refresh()
            if (state.value.recovery != null) scheduleRecovery()
        }
    }
    internal val isVisible: Boolean get() = visible
    fun openAudio() { _state.update { it.copy(openAudio = true) } }
    fun audioOpened() { _state.update { it.copy(openAudio = false) } }
    /**
     * Binds the account-scoped voice instance (one session per account, like web `voiceState.session`):
     * rooms carry no per-server affinity on the wire ([VoiceRoom] has no network/server id), so the hub's
     * servers share this owner and the Live pill is the same on every tab. Never owned by
     * `IrcSessionManager`: IRC reconnects must not disturb audio; only account loss ([unbind],
     * [stopBeforeCredentialLoss]) ends it.
     */
    /** The call layer's handle on this owner: join the call room (muted when mic permission is denied),
     * leave it, refresh the snapshot, and read the owned session's room for the drop watcher. Taking a call
     * moves the account's voice here: a session in another room or on another device is replaced (web
     * `joinCallRoom`). */
    fun callVoice(): com.kevinpostal.fiberirc.data.calls.CallVoice =
        object : com.kevinpostal.fiberirc.data.calls.CallVoice {
            override fun currentSessionId(): String? = state.value.session?.id
            override suspend fun join(roomId: String, replacing: String?) {
                val choices = state.value.media
                if (currentSessionId() != replacing) {
                    throw com.kevinpostal.fiberirc.data.calls.CallException(
                        com.kevinpostal.fiberirc.data.calls.CallError.IN_PROGRESS, "Voice session changed")
                }
                this@VoiceRoomOwner.join(roomId, replacing = replacing)
                // Private calls respect the same opt-in as joining a room. Never arm PTT on answer.
                if (choices.muteOnJoin || choices.pushToTalk) return
                // Wait for activation; permission refusal leaves the call up, muted.
                val joined = state.value.session?.takeIf { it.roomId == roomId }?.id ?: return
                val intent = captureGeneration
                var tries = 0
                while (tries++ < 10) {
                    val s = state.value.session
                    if (s?.id != joined || intent != captureGeneration) return
                    if (s.status == VoiceSessionStatus.CONNECTED && s.canSpeak) break
                    delay(500)
                    refreshNow()
                }
                if (state.value.session?.id != joined || intent != captureGeneration || state.value.media.pushToTalk ||
                    state.value.media.muteOnJoin || !state.value.maySpeakNow() || !visible) return
                try {
                    setMuted(false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (state.value.session?.id == joined) report(e)
                }
            }
            override suspend fun leave(roomId: String) {
                if (currentRoomId() == roomId) this@VoiceRoomOwner.leave()
            }
            override suspend fun refresh() {
                refreshNow()
            }
            override fun currentRoomId(): String? =
                state.value.session?.takeIf { it.ownedByThisClient }?.roomId
        }

    /** Call-layer hooks (set by the call owner): raw `call_event` frames and socket opens. Null until bound. */
    var onCallFrame: ((event: String, call: kotlinx.serialization.json.JsonObject) -> Unit)? = null
    var onSocketOpen: (() -> Unit)? = null
    private val holiday = MutableStateFlow<String?>(null)
    val holidayTheme = holiday.asStateFlow()
    private val support = MutableStateFlow(0L)
    val supportRevision = support.asStateFlow()
    private val layout = MutableStateFlow(0L)
    val hubRevision = layout.asStateFlow()
    private var deviceRef: String? = null
    internal var removedDeviceRevision = 0L
        private set
    private val directory = MutableStateFlow(0L)
    val directoryRevision = directory.asStateFlow()
    private fun hubEvent(frame: JsonObject) {
        when ((frame["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
            "stat_user" -> {
                deviceRef = frame.deviceRef("device")
                holiday.value = (frame["holidayTheme"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                // The socket may have missed account changes while disconnected.
                layout.value++
            }
            "holiday_theme" -> holiday.value = (frame["holidayTheme"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            "support_update" -> support.value++
            "friends_update", "contacts_update" -> directory.value++
            "pref_update" -> when (val key = (frame["key"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                "deviceSettings", "deviceRemoved" -> if (deviceRef != null && frame.deviceRef("value") == deviceRef) {
                    if (key == "deviceRemoved") removedDeviceRevision = layout.value + 1
                    layout.value++
                }
                "showMemberPrefixes", "displayPrefs", "clientPrefDefaults" -> if (deviceRef == null) layout.value++
                "hubFolders", "hubFooter", "hubRailOrder", "networkOrder", "collapsed", "pinned", "archived", "bufferPrefs",
                "messengerPrefs", "language", "showSidebarTooltips", "welcomeTour", "clientPrefs",
                "membersCollapsed", "inactiveCollapsed", "conversationsCollapsed",
                "notificationPolicy", "ignores" -> layout.value++
            }
        }
    }

    fun bind(accountId: String?) {
        if (account == accountId) return
        unbind()
        if (accountId == null) return
        account = accountId
        val instance = UUID.randomUUID().toString()
        api = VoiceApi(site, instance) { account == accountId && api?.instanceId == instance }
        val epoch = generation
        val prefs = app.getSharedPreferences("voice_device_preferences", 0)
        val prefix = "$accountId.participantVolume."
        _state.value = VoiceState(
            media = VoiceMedia.load(prefs, accountId),
            volume = prefs.getFloat("$accountId.volume", 1f).finiteVolume(1f),
            profile = parseVoiceAudioProfile(prefs.getString("$accountId.profile", null)),
            membershipSounds = prefs.getBoolean("$accountId.membershipSounds", true),
            participantVolumes = prefs.all.mapNotNull { (key, value) ->
                if (key.startsWith(prefix) && value is Float) key.removePrefix(prefix) to value.finiteVolume(2f) else null
            }.toMap(),
        )
        events = VoiceEvents(http, baseUrl, deviceId, { if (epoch == generation) refresh() }, {
            if (epoch == generation) { unbind(); _state.update { it.copy(error = "Session expired — sign in again") } }
        }, onCallEvent = { event, call -> onCallFrame?.invoke(event, call) },
            onOpen = { onSocketOpen?.invoke() }, onHubEvent = ::hubEvent).also { it.start() }
        reconcile = scope.launch { while (account == accountId) { refreshNow(); delay(5_000) } }
    }
    /** Immediate local hardware/output stop precedes every account/cookie teardown await. */
    fun unbind() {
        holiday.value = null
        deviceRef = null
        removedDeviceRevision = 0L
        // Keep revisions unique across a socket owner unbind/rebind within the same login.
        layout.value++
        directory.value = 0L
        support.value = 0L
        val oldApi = api; val id = _state.value.session?.takeIf { it.ownedByThisClient }?.id
        recoveryJob?.cancel(); recoveryJob = null
        retryLeave = null; ++testRequest
        ++generation; ++captureGeneration
        closeRoom()
        events?.close(); events = null
        reconcile?.cancel(); reconcile = null; refreshJob?.cancel(); refreshJob = null
        serviceReady?.cancel(); serviceReady = null
        service?.finish(); service = null; micQualified = false
        account = null; api = null; _state.value = VoiceState()
        if (id != null && oldApi != null) scope.launch { runCatching { oldApi.leave(id) } }
    }
    fun refresh() {
        if (refreshJob?.isActive == true || api == null) return
        refreshJob = scope.launch { refreshNow() }
    }
    suspend fun refreshNow() {
        val a = api ?: return; val epoch = generation
        try {
            val snapshot = a.snapshot()
            val arrived = SystemClock.elapsedRealtime()
            if (a !== api || epoch != generation) return
            val current = _state.value.session
            val authoritative = newestVoiceSession(current, snapshot.session)
            if (state.value.phase == "connected" && current?.ownedByThisClient == true && authoritative?.id == current.id && snapshot.available) lastHealthy = arrived
            if (state.value.recovery != null && authoritative != null && !authoritative.ownedByThisClient) {
                recoveryJob?.cancel(); _state.update { it.copy(recovery = null) }
            }
            if (current != null && current.ownedByThisClient && !state.value.pending &&
                snapshot.available && (authoritative == null || authoritative.id != current.id || !authoritative.ownedByThisClient || authoritative.status == VoiceSessionStatus.REVOKING)) {
                android.util.Log.w("FiberIRC/voice", "snapshot ended the session: present=${authoritative != null} " +
                    "same=${authoritative?.id == current.id} owned=${authoritative?.ownedByThisClient} status=${authoritative?.status}")
                ++generation; ++captureGeneration; closeRoom(); service?.finish(); service = null; micQualified = false
                _state.update { it.copy(snapshot = snapshot, session = authoritative, phase = "disconnected", muted = true,
                    error = authoritative?.reason ?: "Voice session ended or was replaced", speakers = emptySet(), watchArrivedAt = 0) }
                restartEvents()
                return
            }
            if ((authoritative?.serverMuted == true || authoritative?.canSpeak == false || authoritative?.muted == true) &&
                (capture.active || !state.value.muted)) {
                ++captureGeneration; stopCapture()
            }
            val session = if (current?.ownedByThisClient == true && authoritative?.id == current.id) authoritative else if (room == null) authoritative else current
            val joined = session?.takeIf { it.ownedByThisClient }?.let { owned -> snapshot.rooms.firstOrNull { it.id == owned.roomId } }
            _state.update { it.copy(snapshot = snapshot, session = session,
                muted = it.muted || authoritative?.muted == true || authoritative?.serverMuted == true || authoritative?.canSpeak == false,
                deafened = it.deafened || authoritative?.deafened == true,
                // Every snapshot restarts the clock: `watch.nowMs` is the server's time when this one was built.
                watchArrivedAt = if (joined?.watch != null) arrived else 0) }
            if (room != null && !state.value.pending) enforceMediaPolicy()
            if (joined != null && membershipRule.settle(joined)) playMembershipCue(true)
            micTest.updateEligibility(canTestMicrophone)
            if (state.value.deafened) membershipCues.stop()
            room?.setSpeakerMute(state.value.deafened)
            subscribe()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (epoch == generation && a === api) report(e) }
    }
    /** Only explicit public-room admission applies locally opted-in capture choices. Recovery always listens first. */
    internal fun joinRoom(roomId: String, replacing: String?) = perform {
        recoveryJob?.cancel()
        _state.update { it.copy(recovery = null) }
        val choices = state.value.media
        val a = controlApi
        val epoch = generation
        _state.update { it.copy(pending = true) }
        try {
            val fresh = a.snapshot()
            checkCurrent(epoch, a)
            check(fresh.session?.id == replacing) { "Voice session changed. Refresh before moving." }
            check(voiceRoomJoinBlockedReason(fresh, roomId, fresh.session) == null) { "This room is no longer available." }
            withTimeout(30_000) { join(roomId, replacing) }
        } catch (e: Exception) {
            if (api === a && generation == epoch) _state.update { it.copy(pending = false) }
            if (api === a && state.value.session == null && (e !is CancellationException || e is TimeoutCancellationException)) {
                offerRecovery(roomId, null, false, SystemClock.elapsedRealtime(), e)
            }
            if (e is TimeoutCancellationException) error("Joining timed out. Retry or cancel.")
            throw e
        }
        val id = state.value.session?.id ?: return@perform
        if (choices.muteOnJoin && !choices.cameraOnJoin) return@perform
        val intent = captureGeneration
        for (i in 0 until 10) {
            if (state.value.session?.id != id || intent != captureGeneration || !visible) return@perform
            if (state.value.session?.status == VoiceSessionStatus.CONNECTED) break
            delay(500); refreshNow()
        }
        val s = state.value.session ?: return@perform
        if (s.id != id || !s.canSpeak || s.serverMuted || !visible || intent != captureGeneration) return@perform
        if (!choices.muteOnJoin && !choices.pushToTalk) perform {
            val current = state.value
            if (visible && current.session?.id == id && intent == captureGeneration && !current.media.muteOnJoin &&
                !current.media.pushToTalk && current.maySpeakNow()) setMuted(false)
        }
        if (choices.cameraOnJoin && state.value.media.cameraOnJoin && state.value.mayPublish(false)) setCameraEnabled(true)
    }
    suspend fun join(roomId: String, replacing: String? = null) {
        micTest.stop()
        val a = controlApi; var epoch = generation
        check(visible) { "Open Audio in the app to join" }
        transitions.withLock {
            checkCurrent(epoch, a)
            _state.update { it.copy(pending = true, error = null, errorCode = null) }
            var admitted: VoiceJoin? = null
            try {
                // A denied/full target does not disturb the old membership or microphone.
                val join = a.join(roomId, replacing, current = { checkCurrent(epoch, a) }); admitted = join
                checkCurrent(epoch, a)
                check(visible) { "Return to Audio in the app to finish joining" }
                ++generation; epoch = generation; ++captureGeneration
                restartEvents()
                stopCapture(); closeRoom()
                _state.update { it.copy(session = join.session, muted = true, deafened = false, phase = "connecting") }
                val ready = CompletableDeferred<VoiceConnectionService>(); serviceReady = ready
                if (service == null) VoiceConnectionService.start(app, a.instanceId, epoch)
                else { checkNotNull(service).retarget(a.instanceId, epoch); ready.complete(checkNotNull(service)) }
                val foreground = withTimeout(5_000) { ready.await() }
                checkCurrent(epoch, a)
                serviceReady = null
                foreground.promote(false)
                LiveKit.loggingLevel = LoggingLevel.OFF
                LiveKit.enableWebRTCLogging = false
                val r = LiveKit.create(app, overrides = LiveKitOverrides(audioOptions = AudioOptions(
                    disableCommunicationModeWorkaround = true, disableAudioPrewarming = true)))
                room = r
                r.setMicrophoneMute(true)
                r.audioSwitchHandler?.loggingEnabled = false
                listenRouting(r, epoch)
                roomEvents = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    r.events.collect { if (room === r && generation == epoch) onRoomEvent(it, r, epoch) }
                }
                r.connect(join.liveKitUrl, join.token, ConnectOptions(autoSubscribe = false, audio = false, video = false))
                if (epoch != generation || api !== a || room !== r) { r.disconnect(); r.release(); throw CancellationException("Voice session changed") }
                lastHealthy = SystemClock.elapsedRealtime()
                _state.update { it.copy(phase = "connected", muted = true, connectedAt = lastHealthy, recovery = null) }
                subscribe(); refresh()
            } catch (e: Exception) {
                if (epoch == generation && api === a) {
                    if (admitted != null) { closeRoom(); service?.finish(); service = null; micQualified = false
                        _state.update { it.copy(session = null, phase = "disconnected", muted = true) }
                    }
                    if (e !is CancellationException) report(e)
                    refresh()
                }
                admitted?.let { scope.launch { runCatching { a.leave(it.session.id) } } }
                throw e
            } finally { if (epoch == generation && api === a) _state.update { it.copy(pending = false) } }
        }
    }
    private fun Room.granted(source: Track.Source): Boolean = localParticipant.permissions?.let {
        it.canPublish && (it.canPublishSources.isEmpty() || source in it.canPublishSources)
    } == true

    suspend fun setMuted(value: Boolean) {
        if (value) {
            ++microphoneRequest
            _state.update { it.copy(micBusy = false) }
            changeMuted(true)
            return
        }
        if (state.value.micBusy || !state.value.muted) return
        val epoch = generation
        val request = ++microphoneRequest
        _state.update { it.copy(micBusy = true) }
        try { changeMuted(false) }
        finally { if (epoch == generation && request == microphoneRequest) _state.update { it.copy(micBusy = false) } }
    }

    private suspend fun changeMuted(value: Boolean) {
        stopMicrophoneTest()
        // Do not queue a hardware stop behind an in-flight HTTP permission request.
        if (value) { ++captureGeneration; stopCapture(); _state.update { it.copy(muted = true) } }
        val intent = captureGeneration; val epoch = generation; val a = controlApi
        transitions.withLock {
            checkCurrent(epoch, a)
            val s = state.value.session?.takeIf { it.ownedByThisClient } ?: error("No owned voice session")
            if (value) {
                val result = a.control(s, true, state.value.deafened)
                checkCurrent(epoch, a)
                _state.update { it.copy(session = result, muted = true) }
            } else {
                checkCapture(intent)
                check(voiceMayUnmute(state.value.maySpeakNow(), state.value.deafened || s.deafened, s.serverMuted, s.canSpeak)) { "Speaking is not permitted right now" }
                val r = checkNotNull(room)
                val policy = VoiceAudioPolicy.policy(state.value.profile)
                var allowed: VoiceSession? = null
                try {
                    capture.start(
                        authorize = {
                            val grantedAlready = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (!micQualified || !grantedAlready) {
                                check(visible) { "Open the app to allow microphone access" }
                                val granted = if (grantedAlready) true else requestMicrophone?.invoke() == true
                                checkCurrent(epoch, a); checkCapture(intent)
                                check(granted) { "Microphone permission denied. You can keep listening; allow it in Android app settings to speak." }
                                check(visible) { "Return to the app to enable the microphone" }
                                checkNotNull(service).promote(true)
                                micQualified = true
                            }
                            val result = a.control(s, false, false)
                            checkCurrent(epoch, a); checkCapture(intent)
                            check(state.value.session?.let { it.id == s.id && it.canSpeak && !it.serverMuted && it.controlRevision <= result.controlRevision } == true) { "Speaking is no longer authorized." }
                            check(!result.muted && !result.deafened && !result.serverMuted && result.canSpeak) { "Speaking was not authorized" }
                            allowed = result
                            _state.update { it.copy(session = result) }
                            val ready = withTimeoutOrNull(5_000) {
                                while (!r.granted(Track.Source.MICROPHONE)) {
                                    checkCurrent(epoch, a); checkCapture(intent)
                                    delay(50)
                                }
                                true
                            }
                            check(ready == true && state.value.maySpeakNow() && !state.value.deafened &&
                                state.value.session?.muted == false) { "Speaking is no longer authorized." }
                        },
                        create = {
                            micTest.stop()
                            r.setMicrophoneMute(false)
                            gate.gain = if (state.value.media.pushToTalk) 0f else state.value.media.input
                            OwnedTrack(r, r.localParticipant.createAudioTrack("microphone", policy.captureOptions()).also {
                                it.setAudioBufferCallback(gate)
                            })
                        },
                        publish = { owned ->
                            owned.track.start()
                            check(r.localParticipant.publishAudioTrack(owned.track, policy.publishOptions())) { "Microphone publication failed" }
                        },
                        current = { epoch == generation && a === api && room === r && intent == captureGeneration &&
                            state.value.maySpeakNow() && !state.value.deafened && r.granted(Track.Source.MICROPHONE) },
                    )
                    _state.update { it.copy(session = newestVoiceSession(it.session, checkNotNull(allowed)), muted = false, error = null, errorCode = null) }
                } catch (e: Exception) {
                    if (epoch == generation && a === api) {
                        stopCapture()
                        allowed?.let { granted -> _state.update { it.copy(session = newestVoiceSession(it.session, granted), muted = true) } }
                        if (intent == captureGeneration) perform {
                            if (generation == epoch && intent == captureGeneration) setMuted(true)
                        }
                    }
                    if (e is SecurityException) throw IllegalStateException(
                        "Microphone permission denied. You can keep listening; allow it in Android app settings, then tap Unmute.",
                    )
                    throw e
                }
            }
            service?.update()
        }
    }
    suspend fun setDeafened(value: Boolean) {
        micTest.stop(); membershipCues.stop()
        ++captureGeneration; stopCapture(); room?.setSpeakerMute(true)
        _state.update { it.copy(muted = true, deafened = value || it.deafened) }
        val epoch = generation; val a = controlApi
        transitions.withLock {
            checkCurrent(epoch, a)
            val s = checkNotNull(state.value.session).also { check(it.ownedByThisClient) }
            val result = a.control(s, true, value)
            checkCurrent(epoch, a)
            _state.update { it.copy(session = result, muted = true, deafened = value) }
            room?.setSpeakerMute(value); subscribe(); service?.update()
        }
    }
    /** The room this client is connected in, for what it shares there. */
    private fun sharedRoom(): VoiceRoom {
        val owned = state.value.session?.takeIf { it.ownedByThisClient } ?: error("No owned voice session")
        return state.value.snapshot?.rooms?.firstOrNull { it.id == owned.roomId } ?: error("This voice room is unavailable")
    }
    /**
     * "Share link": a YouTube link starts the room's synced video; any other address goes to the running server
     * browser when this person steers it, or starts one. While the previous browser is still closing the start is
     * asked again once a second.
     */
    suspend fun shareLink(text: String) {
        val a = controlApi; val epoch = generation
        val room = sharedRoom()
        val sessionId = state.value.session?.id
        fun permitted(): Boolean {
            val current = state.value
            return current.phase == "connected" && current.session?.id == sessionId &&
                current.snapshot?.available == true && current.snapshot.enabled &&
                sharedRoom().let { it.id == room.id && it.screenShareAllowed }
        }
        check(permitted()) { "Sharing isn't available in this room." }
        when (val step = shareLinkStep(text, room.browser)) {
            ShareLinkStep.Invalid -> throw VoiceApiError(400, "voice_watch_invalid", app.getString(R.string.voice_link_invalid), JsonNull)
            is ShareLinkStep.Watch -> a.putWatch(room.id, step.videoId, true,
                (step.startSeconds * 1000L).coerceIn(0, VOICE_WATCH_MAX_POSITION_MS))
            is ShareLinkStep.Navigate -> a.browserCommands(room.id, JsonArray(listOf(buildJsonObject {
                put("type", "navigate"); put("url", step.url)
            })))
            is ShareLinkStep.Taken -> throw VoiceApiError(409, "voice_browser_exists", app.getString(R.string.voice_link_taken, step.name), JsonNull)
            is ShareLinkStep.Start -> {
                val closing = app.getString(R.string.voice_link_closing)
                var retries = 0
                try {
                    while (true) {
                        try { a.startBrowser(room.id, step.url); break }
                        catch (e: VoiceApiError) {
                            // 409 means the previous browser is still closing; the same code with 429 is a full queue.
                            if (e.status != 409 || e.code != "voice_browser_busy" || retries++ == BROWSER_BUSY_RETRIES) throw e
                            checkCurrent(epoch, a)
                            _state.update { it.copy(error = closing, errorCode = e.code) }
                            delay(1_000)
                            checkCurrent(epoch, a)
                            check(permitted()) { "Sharing is no longer available." }
                        }
                    }
                } finally { _state.update { if (it.error == closing) it.copy(error = null, errorCode = null) else it } }
            }
        }
        refresh()
    }
    /** The local player moved the synced video. A refusal is ignored: the next snapshot puts the player back in step. */
    suspend fun reportWatch(videoId: String, playing: Boolean, positionMs: Long) {
        val a = api ?: return
        val roomId = state.value.session?.takeIf { it.ownedByThisClient }?.roomId ?: return
        val watch = state.value.snapshot?.rooms?.firstOrNull { it.id == roomId }?.watch ?: return
        if (state.value.phase != "connected" || !watch.canControl || watch.videoId != videoId) return
        try { a.putWatch(roomId, videoId, playing, positionMs.coerceIn(0, VOICE_WATCH_MAX_POSITION_MS)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return }
        refresh()
    }
    suspend fun stopWatch() {
        val current = sharedRoom()
        check(state.value.phase == "connected" && current.watch?.canControl == true) { "You can’t stop this video." }
        controlApi.deleteWatch(current.id)
        refresh()
    }
    suspend fun stopBrowser() {
        val current = sharedRoom()
        check(state.value.phase == "connected" && current.browser?.canControl == true) { "You can’t stop this browser." }
        controlApi.stopBrowser(current.id)
        refresh()
    }
    /**
     * Input for the room's server browser. Commands collect here and leave every 50 ms, in order and at most 16
     * a request ([takeBrowserBatch]); a refused request drops what is still waiting.
     */
    fun queueBrowser(command: JsonObject) {
        val a = api ?: return
        val roomId = state.value.session?.takeIf { it.ownedByThisClient }?.roomId ?: return
        val browser = state.value.snapshot?.rooms?.firstOrNull { it.id == roomId }?.browser ?: return
        if (!browser.canControl || !browser.running || state.value.phase != "connected") return
        browserQueue += command
        if (browserSender?.isActive == true) return
        browserSender = scope.launch {
            while (browserQueue.isNotEmpty()) {
                delay(BROWSER_SEND_INTERVAL_MS)
                val active = state.value.snapshot?.rooms?.firstOrNull { it.id == roomId }?.browser
                if (active?.id != browser.id || active.botSessionId != browser.botSessionId || !active.running ||
                    !active.canControl || state.value.phase != "connected") { browserQueue.clear(); break }
                try { a.browserCommands(roomId, JsonArray(takeBrowserBatch(browserQueue))) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { browserQueue.clear(); report(e) }
            }
        }
    }

    /**
     * True while the room screen or mini player is visible. Remote camera/screen-share subscribes only
     * then (autosubscribe stays off).
     */
    fun setVideoVisible(visibleVideo: Boolean) {
        if (state.value.videoVisible == visibleVideo) return
        _state.update { it.copy(videoVisible = visibleVideo) }
        subscribe()
    }

    suspend fun setCameraEnabled(on: Boolean) = publishVideo(screen = false, on)
    internal fun toggleScreen() = perform { publishVideo(true, !state.value.screenBusy && state.value.session?.screenShare != true) }

    private fun stopVideoLocally(live: Room, screen: Boolean) {
        val source = if (screen) Track.Source.SCREEN_SHARE else Track.Source.CAMERA
        val local = live.localParticipant
        val track = local.videoTrackPublications.firstOrNull { it.first.source == source }?.second as? LocalVideoTrack ?: return
        runCatching { track.stop() }
        runCatching { local.unpublishTrack(track, true) }
    }
    private fun enforceMediaPolicy() {
        val s = state.value
        for (screen in listOf(false, true)) {
            val enabled = if (screen) s.session?.screenShare else s.session?.camera
            val busy = if (screen) s.screenBusy else s.cameraBusy
            val live = s.videoTracks.any { it.local && (it.source == VoiceVideoSource.SCREEN) == screen }
            if ((!s.mayPublish(screen) && (live || busy || enabled == true)) || (live && enabled != true && !busy)) {
                perform { publishVideo(screen, false) }
            }
        }
    }
    /** The picker grant is single-use and stays on this stack. Stop invalidates any suspended request
     * immediately, even when a permission dialog or server authorization still owns the mutex. */
    private suspend fun publishVideo(screen: Boolean, on: Boolean) {
        val live = room ?: error("Join a voice room first")
        val epoch = generation; val a = controlApi
        val ticket = if (screen) ++screenRequest else ++cameraRequest
        fun current() = room === live && epoch == generation && ticket == (if (screen) screenRequest else cameraRequest)
        fun busy(value: Boolean) = _state.update { if (screen) it.copy(screenBusy = value) else it.copy(cameraBusy = value) }
        fun allowed() {
            if (!current()) throw CancellationException("Video request cancelled")
            check(visible && state.value.mayPublish(screen)) { "Video is not permitted right now." }
        }
        suspend fun patch(value: Boolean) {
            if (room !== live || epoch != generation) return
            val s = state.value.session?.takeIf { it.ownedByThisClient } ?: return
            if (!value && !(if (screen) s.screenShare else s.camera)) return
            val result = a.control(s, state.value.muted, state.value.deafened,
                camera = value.takeUnless { screen }, screenShare = value.takeIf { screen })
            checkCurrent(epoch, a)
            _state.update { it.copy(session = newestVoiceSession(it.session, result)) }
            if (value) check(if (screen) result.screenShare else result.camera) { "Video was not authorized." }
        }
        if (!on) {
            busy(false)
            stopVideoLocally(live, screen)
            transitions.withLock { if (current()) patch(false) }
            refreshVideoTracks(); service?.update(); return
        }
        allowed(); micTest.stop(); busy(true); clearError()
        try {
            val grant = if (screen) {
                requestScreen?.invoke() ?: error("Screen sharing cancelled or unavailable. Choose an app or screen to share.")
            } else {
                check(ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ||
                    requestCamera?.invoke() == true) { "Camera permission denied. Allow Camera in Android app settings, then try again." }
                null
            }
            transitions.withLock {
                allowed()
                try {
                    patch(true)
                    val source = if (screen) Track.Source.SCREEN_SHARE else Track.Source.CAMERA
                    val ready = withTimeoutOrNull(5_000) {
                        while (!live.granted(source)) {
                            allowed(); delay(100)
                        }
                        true
                    }
                    allowed(); check(ready == true && live.granted(source)) { "Server did not allow this video source." }
                    val published = if (screen) {
                        // Android LiveKit's playback capturer mixes into the mic track. Never attach it.
                        val params = io.livekit.android.room.track.screencapture.ScreenCaptureParams(checkNotNull(grant),
                            onStop = { scope.launch { if (current()) perform { publishVideo(true, false) } } })
                        live.localParticipant.setScreenShareEnabled(true, params)
                    } else {
                        val front = state.value.media.front
                        live.videoTrackCaptureDefaults = live.videoTrackCaptureDefaults.copy(
                            position = if (front) CameraPosition.FRONT else CameraPosition.BACK)
                        _state.update { it.copy(frontCamera = front) }
                        live.localParticipant.setCameraEnabled(true)
                    }
                    allowed()
                    check(published && live.granted(source)) { if (screen) "Could not start screen sharing. Choose an app or screen and retry." else "Camera unavailable. Check other apps and try again." }
                } catch (e: Exception) {
                    if (room === live) {
                        stopVideoLocally(live, screen)
                        withContext(NonCancellable) { withTimeoutOrNull(5_000) { runCatching { patch(false) } } }
                    }
                    throw e
                }
            }
        } finally {
            if (current()) { busy(false); refreshVideoTracks(); service?.update() }
        }
    }

    /** Flips the published camera between front and back. */
    suspend fun switchCamera() {
        val epoch = generation; val a = controlApi
        transitions.withLock {
            checkCurrent(epoch, a)
            val live = room ?: error("Join a voice room before switching cameras")
            val video = live.localParticipant.videoTrackPublications
                .filter { it.first.source == Track.Source.CAMERA }
                .mapNotNull { (publication, _) -> (publication as? LocalTrackPublication)?.track as? LocalVideoTrack }
                .firstOrNull() ?: error("Turn the camera on before switching cameras")
            val next = if (state.value.frontCamera) CameraPosition.BACK else CameraPosition.FRONT
            video.switchCamera(null, next)
            _state.update { it.copy(frontCamera = next == CameraPosition.FRONT) }
        }
    }

    /** The LiveKit video track behind a tile, for `AndroidView` renderers to attach to. */
    fun videoTrackFor(sessionId: String, source: VoiceVideoSource): VideoTrack? {
        val live = room ?: return null
        val want = when (source) {
            VoiceVideoSource.CAMERA -> Track.Source.CAMERA
            VoiceVideoSource.SCREEN -> Track.Source.SCREEN_SHARE
        }
        if (sessionId == state.value.session?.id) {
            return live.localParticipant.videoTrackPublications
                .firstOrNull { (publication, _) -> publication.source == want }?.second as? VideoTrack
        }
        return live.remoteParticipants.values.firstOrNull { it.identity?.value == sessionId }
            ?.videoTrackPublications
            ?.firstOrNull { (publication, _) -> publication.source == want }?.second as? VideoTrack
    }

    /** Attaches a tile renderer to the current LiveKit room's EGL context. */
    fun initVideoRenderer(renderer: TextureViewRenderer) {
        runCatching { room?.initVideoRenderer(renderer) }
    }

    /** A number for each track object seen, for [VoiceVideoTrackInfo.track]. The map forgets a track with the SDK. */
    private val videoTrackIds = java.util.WeakHashMap<Track, Int>()
    private var lastVideoTrackId = 0
    private fun videoTrackId(track: Track?): Int = if (track == null) 0 else videoTrackIds.getOrPut(track) { ++lastVideoTrackId }
    private fun refreshVideoTracks() {
        val live = room
        val session = state.value.session
        if (live == null || session?.ownedByThisClient != true) {
            _state.update { if (it.videoTracks.isEmpty()) it else it.copy(videoTracks = emptyList()) }
            return
        }
        val selfId = session.id
        val out = ArrayList<VoiceVideoTrackInfo>()
        for ((publication, track) in live.localParticipant.videoTrackPublications) {
            val source = when (publication.source) {
                Track.Source.CAMERA -> VoiceVideoSource.CAMERA
                Track.Source.SCREEN_SHARE -> VoiceVideoSource.SCREEN
                else -> null
            } ?: continue
            val enabled = if (source == VoiceVideoSource.SCREEN) session.screenShare else session.camera
            out += VoiceVideoTrackInfo(selfId, source, local = true, live = enabled && !publication.muted, track = videoTrackId(track))
        }
        for (participant in live.remoteParticipants.values) {
            val sid = participant.identity?.value ?: continue
            for ((publication, track) in participant.videoTrackPublications) {
                val remote = publication as? RemoteTrackPublication ?: continue
                val source = when (remote.source) {
                    Track.Source.CAMERA -> VoiceVideoSource.CAMERA
                    Track.Source.SCREEN_SHARE -> VoiceVideoSource.SCREEN
                    else -> null
                } ?: continue
                out += VoiceVideoTrackInfo(sid, source, local = false,
                    live = remote.subscribed && !remote.muted && remote.track != null, track = videoTrackId(track))
            }
        }
        val quality = buildMap {
            put(selfId, live.localParticipant.connectionQuality.name.lowercase())
            live.remoteParticipants.values.forEach { p -> p.identity?.value?.let { put(it, p.connectionQuality.name.lowercase()) } }
        }
        val audio = live.remoteParticipants.values.mapNotNull { p ->
            p.identity?.value?.takeIf { p.audioTrackPublications.any { it.first.source == Track.Source.SCREEN_SHARE_AUDIO && !it.first.muted } }
        }.toSet()
        _state.update { if (it.videoTracks == out && it.quality == quality && it.shareAudio == audio) it
                        else it.copy(videoTracks = out, quality = quality, shareAudio = audio) }
    }
    /** Stop locally now; logout must not wait indefinitely for a remote removal operation. */
    fun stopBeforeCredentialLoss() { scope.launch(start = CoroutineStart.UNDISPATCHED) { leave() } }
    private fun offerRecovery(roomId: String, previous: String?, deafened: Boolean, healthy: Long, error: Exception? = null) {
        val now = SystemClock.elapsedRealtime()
        val target = state.value.snapshot?.rooms?.firstOrNull { it.id == roomId } ?: return
        if (target.kind == VoiceRoomKind.CALL || healthy + 120_000 <= now) return
        val wait = (error as? VoiceApiError)?.retryAfter?.toLongOrNull()?.coerceIn(1, 120) ?: 3L
        _state.update { it.copy(recovery = VoiceRecovery(roomId, previous, healthy + 120_000, deafened, now + wait * 1000),
            error = it.error ?: "Voice disconnected. Rejoin muted or cancel.") }
        if (error == null) scheduleRecovery()
    }
    private fun scheduleRecovery() {
        val offer = state.value.recovery ?: return
        if (recoveryJob?.isActive == true || !visible) return
        recoveryJob = scope.launch {
            delay((offer.retryAfter - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            if (visible && offer == state.value.recovery) recover(offer)
        }
    }
    private suspend fun recover(offer: VoiceRecovery) {
        val now = SystemClock.elapsedRealtime()
        if (!visible || state.value.pending || state.value.recovery != offer || now < offer.retryAfter) return
        if (now >= offer.until) {
            _state.update { it.copy(recovery = null, error = "Rejoin expired. Choose a voice room again.") }; return
        }
        val a = controlApi
        try {
            withTimeout(minOf(30_000L, offer.until - now)) {
                val fresh = a.snapshot()
                if (state.value.recovery != offer || !visible) return@withTimeout
                val current = fresh.session
                check(current == null || current.ownedByThisClient && current.id == offer.previous && current.roomId == offer.roomId) {
                    "Voice changed on another device. Open Voice to review."
                }
                check(fresh.rooms.any { it.id == offer.roomId && it.kind == VoiceRoomKind.ROOM } &&
                    voiceRoomJoinBlockedReason(fresh, offer.roomId, current) == null) { "This room is no longer available." }
                join(offer.roomId, current?.id)
                if (offer.deafened) setDeafened(true)
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            if (api === a && state.value.recovery == offer) {
                report(if (e is TimeoutCancellationException) IllegalStateException("Rejoining timed out.") else e)
                offerRecovery(offer.roomId, offer.previous, offer.deafened, offer.until - 120_000, e)
            }
        }
    }
    internal fun retryVoice() {
        val offer = state.value.recovery
        if (offer != null) {
            recoveryJob?.cancel(); recoveryJob = scope.launch { recover(offer) }
        } else if (retryLeave != null) perform { leave() } else refresh()
    }
    internal fun cancelPending() {
        recoveryJob?.cancel(); recoveryJob = null
        if (state.value.pending && retryLeave == null || state.value.recovery != null && state.value.session?.ownedByThisClient == true) {
            perform { leave() }; return
        }
        retryLeave = null
        _state.update { it.copy(pending = false, recovery = null, error = null, errorCode = null) }
    }
    suspend fun leave() {
        recoveryJob?.cancel(); recoveryJob = null
        val a = api; val id = state.value.session?.takeIf { it.ownedByThisClient }?.id ?: retryLeave
        retryLeave = id
        ++captureGeneration; ++generation; val epoch = generation
        closeRoom(); serviceReady?.cancel(); serviceReady = null
        service?.finish(); service = null; micQualified = false
        _state.update { it.copy(session = null, phase = "disconnected", pending = id != null, muted = true, deafened = false,
            speakers = emptySet(), recovery = null, error = null, errorCode = null) }
        // Rebuild account event callbacks after a connection generation changes; the instance stays in memory.
        restartEvents()
        try {
            if (id != null && a != null) withTimeout(30_000) { a.leave(id) }
            if (epoch == generation) retryLeave = null
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            if (epoch == generation && retryLeave != null) report(IllegalStateException("Could not finish leaving voice. Retry or cancel."))
        } finally { if (epoch == generation) { _state.update { it.copy(pending = retryLeave != null) }; refresh() } }
    }
    private fun restartEvents() {
        events?.close()
        if (api != null) events = VoiceEvents(http, baseUrl, deviceId, { refresh() }, { unbind() },
            onCallEvent = { event, call -> onCallFrame?.invoke(event, call) },
            onOpen = { onSocketOpen?.invoke() }, onHubEvent = ::hubEvent).also { it.start() }
    }
    internal fun serviceAttached(value: VoiceConnectionService, instance: String, epoch: Long): Boolean {
        if (api?.instanceId != instance || epoch != generation || state.value.session?.ownedByThisClient != true) return false
        service = value; serviceReady?.complete(value); return true
    }
    internal fun serviceLost(value: VoiceConnectionService) {
        if (service !== value) return
        service = null; micQualified = false
        stopCapture(); closeRoom(); _state.update { it.copy(muted = true, phase = "disconnected", error = "Android stopped voice. Join again from the app.") }
        scope.launch { leave() }
    }
    internal fun action(instance: String?, epoch: Long, action: String) {
        if (!voiceActionIsCurrent(instance, api?.instanceId, epoch, generation, state.value.session?.ownedByThisClient == true)) return
        if (action == "mute" && state.value.muted && (!micQualified ||
                ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)) {
            _state.update { it.copy(error = "Open Audio in the app to enable the microphone.") }
            openAudio(); runCatching { service?.openApp() }; return
        }
        perform { when (action) {
            "mute" -> setMuted(!state.value.muted)
            "deafen" -> setDeafened(!state.value.deafened)
            "leave" -> leave()
        } }
    }
    fun perform(action: suspend () -> Unit) { scope.launch {
        try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { report(e) }
    } }
    private fun report(e: Exception) {
        // Never log SDK errors/URLs: a transport exception may contain a signaling JWT.
        val text = if (e is VoiceApiError) e.message else if (e is IllegalStateException) e.message else "Voice connection failed. Try again."
        _state.update { it.copy(error = text?.let(VoicePrivacy::redact), errorCode = (e as? VoiceApiError)?.code) }
    }
    fun clearError() { _state.update { it.copy(error = null, errorCode = null) } }
    private fun checkCurrent(epoch: Long, a: VoiceApi) { if (epoch != generation || api !== a) throw CancellationException("Voice account/session changed") }
    private fun checkCapture(intent: Long) { if (intent != captureGeneration) throw CancellationException("Microphone request cancelled") }
    private fun disposeTrack(r: Room?, track: LocalAudioTrack) {
        runCatching { track.stopPrewarm() }
        runCatching { r?.localParticipant?.unpublishTrack(track, stopOnUnpublish = true) }
        runCatching { track.stop() }
        runCatching { track.dispose() }
    }
    private fun stopCapture() {
        releaseTalk(immediate = true); gate.gain = 0f
        runCatching { room?.setMicrophoneMute(true) }; capture.stop()
    }
    private fun closeRoom() {
        ++screenRequest; ++cameraRequest
        pin(null)
        micTest.stop(); membershipCues.stop(); membershipRule.clear(); watchMounted = false; abandonRetakenFocus()
        browserSender?.cancel(); browserSender = null; browserQueue.clear()
        stopCapture(); roomEvents?.cancel(); roomEvents = null
        val r = room; room = null
        if (r != null) {
            runCatching { r.setSpeakerMute(true) }
            runCatching { focusListener?.let { r.audioSwitchHandler?.unregisterOnAudioFocusChangeListener(it) } }
            runCatching { deviceListener?.let { r.audioSwitchHandler?.unregisterAudioDeviceChangeListener(it) } }
            runCatching { r.disconnect() }
            runCatching { r.release() }
        }
        focusListener = null; deviceListener = null; routeDevice = null
        _state.update { it.copy(devices = emptyList(), route = null, videoTracks = emptyList(), cameraBusy = false, micBusy = false,
            screenBusy = false, quality = emptyMap(), shareAudio = emptySet(), connectedAt = 0) }
    }
    private fun subscribe() {
        val r = room
        if (r == null) {
            _state.update { if (it.videoTracks.isEmpty()) it else it.copy(videoTracks = emptyList()) }
            return
        }
        val allowed = state.value.snapshot?.rooms?.firstOrNull { it.id == state.value.session?.roomId }?.participants
            ?.associate { it.sessionId to it.accountId }.orEmpty()
        val showVideo = state.value.videoVisible
        for (participant in r.remoteParticipants.values) for (publication in participant.trackPublications.values) {
            val remote = publication as? RemoteTrackPublication ?: continue
            val participantAccount = allowed[participant.identity?.value]
            if (remote.kind == Track.Kind.VIDEO) {
                // Autosubscribe stays off: remote camera/screen-share subscribes only while the room
                // screen or mini player is visible.
                remote.setSubscribed(showVideo && participantAccount != null &&
                    (remote.source == Track.Source.CAMERA || remote.source == Track.Source.SCREEN_SHARE))
            } else {
                val receive = voiceMayReceive(state.value.deafened, participantAccount != null) && remote.kind == Track.Kind.AUDIO
                remote.setSubscribed(receive)
                val s = state.value
                val shared = remote.source == Track.Source.SCREEN_SHARE_AUDIO
                val muted = if (shared) s.media.shareMuted else participantAccount in s.media.mutedAccounts
                val gain = if (shared) s.media.shareVolume else s.participantVolumes[participantAccount] ?: 1f
                (remote.track as? RemoteAudioTrack)?.setVolume(if (!receive || muted) 0.0 else effectiveVoiceVolume(s.volume, gain).toDouble())
            }
        }
        refreshVideoTracks()
    }
    private fun onRoomEvent(event: RoomEvent, r: Room, epoch: Long) {
        when (event) {
            is RoomEvent.Reconnecting -> { interrupt("reconnecting"); refresh() }
            is RoomEvent.Reconnected -> { interrupt("connected"); refresh(); subscribe() }
            is RoomEvent.Disconnected -> {
                ++captureGeneration; stopCapture()
                micTest.stop(); membershipCues.stop()
                _state.update { it.copy(muted = true, phase = "disconnected", speakers = emptySet()) }
                // Predecessor removal is expected while an explicit move/takeover admission drains.
                if (!state.value.pending) {
                    val s = state.value
                    val previous = s.session?.takeIf { it.ownedByThisClient }
                    val target = s.snapshot?.rooms?.firstOrNull { it.id == previous?.roomId }
                    if (previous == null || target?.kind != VoiceRoomKind.ROOM || lastHealthy + 120_000 <= SystemClock.elapsedRealtime()) {
                        scope.launch { leave() }
                    } else {
                        ++generation; closeRoom(); service?.finish(); service = null; micQualified = false; restartEvents()
                        offerRecovery(previous.roomId, previous.id, s.deafened, lastHealthy)
                    }
                }
            }
            is RoomEvent.TrackMuted -> if (event.participant !== r.localParticipant) refreshVideoTracks() else when (event.publication.source) {
                Track.Source.CAMERA -> perform { setCameraEnabled(false) }
                Track.Source.SCREEN_SHARE -> perform { publishVideo(true, false) }
                Track.Source.MICROPHONE -> interrupt(state.value.phase)
                else -> Unit
            }
            is RoomEvent.TrackUnmuted -> refreshVideoTracks()
            is RoomEvent.ConnectionQualityChanged, is RoomEvent.TrackUnpublished, is RoomEvent.TrackUnsubscribed -> refreshVideoTracks()
            is RoomEvent.ParticipantPermissionsChanged -> if (event.participant === r.localParticipant) {
                if (capture.active && !r.granted(Track.Source.MICROPHONE)) interrupt(state.value.phase)
                if (state.value.session?.camera == true && !r.granted(Track.Source.CAMERA) && !state.value.cameraBusy) perform { setCameraEnabled(false) }
                if (state.value.session?.screenShare == true && !r.granted(Track.Source.SCREEN_SHARE) && !state.value.screenBusy) perform { publishVideo(true, false) }
                refresh()
            }
            is RoomEvent.ActiveSpeakersChanged -> { _state.update { it.copy(speakers = event.speakers.mapNotNull { p -> p.identity?.value }.toSet()) }; refreshVideoTracks() }
            is RoomEvent.ParticipantConnected -> { membershipCue(true, event.participant.identity?.value); subscribe(); refresh() }
            is RoomEvent.ParticipantDisconnected -> { membershipCue(false, event.participant.identity?.value); subscribe(); refresh() }
            is RoomEvent.TrackPublished, is RoomEvent.TrackSubscribed -> { subscribe(); refresh() }
            else -> Unit
        }
        if (generation == epoch) service?.update()
    }
    private fun interrupt(phase: String) {
        micTest.stop(); membershipCues.stop()
        ++captureGeneration; stopCapture(); _state.update { it.copy(muted = true, phase = phase) }
        perform { setMuted(true) }
    }
    private fun listenRouting(r: Room, epoch: Long) {
        val handler = r.audioSwitchHandler ?: return
        val focus = AudioManager.OnAudioFocusChangeListener { change -> scope.launch {
            // Audio focus belongs to one requester, not to the app: when the shared video starts or resumes with
            // sound, its web view takes focus from the call. While that player is mounted a focus loss is ours, so it
            // no longer mutes. A removed audio device still does (below).
            if (generation == epoch && room === r && change != AudioManager.AUDIOFOCUS_GAIN && !watchMounted) interrupt(state.value.phase)
        } }
        val devices = object : AudioDeviceChangeListener {
            override fun invoke(audioDevices: List<AudioDevice>, selectedAudioDevice: AudioDevice?) { scope.launch {
                if (epoch != generation || room !== r) return@launch
                val old = routeDevice
                if (old != null && old !in audioDevices) interrupt(state.value.phase)
                routeDevice = selectedAudioDevice
                if (old == null) {
                    val preferred = account?.let { app.getSharedPreferences("voice_device_preferences", 0).getString("$it.route", null) }
                    audioDevices.firstOrNull { it.name == preferred && it != selectedAudioDevice }?.let { handler.selectDevice(it) }
                }
                _state.update { it.copy(devices = audioDevices.map { d -> d.name }, route = selectedAudioDevice?.name) }
            } }
        }
        focusListener = focus; deviceListener = devices
        handler.registerOnAudioFocusChangeListener(focus); handler.registerAudioDeviceChangeListener(devices)
    }
    /**
     * The video's web view took the audio focus from the call for good: the SDK asks for it once, when the call
     * starts, and is not told when the web view lets go. So when the player has left the screen the call asks again
     * itself, for the same kind of focus and with the listener above. Otherwise another app taking the audio later
     * would no longer mute the microphone. Only the focus: the route is not touched.
     */
    private fun retakeAudioFocus() {
        val handler = room?.audioSwitchHandler ?: return
        val listener = focusListener ?: return
        abandonRetakenFocus()
        val request = AudioFocusRequest.Builder(handler.focusMode)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(handler.audioAttributeUsageType)
                .setContentType(handler.audioAttributeContentType).build())
            .setOnAudioFocusChangeListener(listener)
            .build()
        retakenFocus = request
        (app.getSystemService(Application.AUDIO_SERVICE) as AudioManager).requestAudioFocus(request)
    }
    private fun abandonRetakenFocus() {
        retakenFocus?.let { (app.getSystemService(Application.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        retakenFocus = null
    }
    fun refreshAudioRoutes() {
        val handler = room?.audioSwitchHandler ?: return
        interrupt(state.value.phase)
        handler.stop(); handler.start()
    }
    fun selectOutput(name: String) {
        stopMicrophoneTest()
        if (!state.value.muted || state.value.micBusy || capture.active) perform { setMuted(true) }
        val handler = room?.audioSwitchHandler ?: return
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().putString("$it.route", name).apply() }
        handler.availableAudioDevices.firstOrNull { it.name == name }?.let { handler.selectDevice(it) }
    }
    fun setVolume(volume: Float) {
        val v = volume.finiteVolume(1f); _state.update { it.copy(volume = v) }; subscribe()
        if (v == 0f) membershipCues.stop() else membershipCues.setVolume(v)
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().putFloat("$it.volume", v).apply() }
    }
    internal suspend fun setProfile(profile: VoiceAudioProfile) {
        if (profile == state.value.profile) return
        stopMicrophoneTest()
        _state.update { it.copy(profile = profile) }
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().putString("$it.profile", profile.value).apply() }
        // Invalidates in-flight authorization too; the next explicit unmute captures the new policy.
        ++captureGeneration
        if (!state.value.muted || capture.active) setMuted(true)
    }
    fun setMembershipSounds(enabled: Boolean) {
        _state.update { it.copy(membershipSounds = enabled) }
        if (!enabled) membershipCues.stop()
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().putBoolean("$it.membershipSounds", enabled).apply() }
    }
    /** A membership event of the media server, whose participant identity is the [session] id. The server browser's bot is silent. */
    private fun membershipCue(join: Boolean, session: String?) {
        val s = state.value
        val room = s.session?.let { owned -> s.snapshot?.rooms?.firstOrNull { it.id == owned.roomId } }
        val play = when {
            session == null -> true
            join -> membershipRule.joined(session, room)
            else -> membershipRule.left(session, room)
        }
        if (play) playMembershipCue(join)
    }
    private fun playMembershipCue(join: Boolean) {
        val s = state.value
        // LiveKit membership events contain remote participants only, never the local participant.
        if (shouldPlayMembershipCue(s.membershipSounds, s.deafened, s.volume, membershipCues.playing, s.phase)) {
            runCatching { membershipCues.play(join, s.volume) }.onFailure { report(IllegalStateException("Could not play voice membership sound")) }
        }
    }
    fun setParticipantVolume(accountId: String, volume: Float) {
        val value = volume.finiteVolume(2f)
        _state.update { it.copy(participantVolumes = it.participantVolumes + (accountId to value)) }
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().putFloat("$it.participantVolume.$accountId", value).apply() }
        subscribe()
    }
    fun resetParticipantVolume(accountId: String) {
        _state.update { it.copy(participantVolumes = it.participantVolumes - accountId) }
        account?.let { app.getSharedPreferences("voice_device_preferences", 0).edit().remove("$it.participantVolume.$accountId").apply() }
        subscribe()
    }
    val hasMicrophonePermission: Boolean get() =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    internal fun updateMedia(value: VoiceMedia) {
        val id = account ?: return
        val old = state.value.media
        if (old.pushToTalk != value.pushToTalk || old.key != value.key) {
            ++captureGeneration; stopCapture()
            if (!state.value.muted) perform { setMuted(true) }
        }
        _state.update { it.copy(media = value) }
        gate.gain = if (state.value.muted || value.pushToTalk && !state.value.talking) 0f else value.input
        value.save(preferences, id)
        if (old.shareVolume != value.shareVolume || old.shareMuted != value.shareMuted || old.mutedAccounts != value.mutedAccounts) subscribe()
    }
    internal fun pressTalk() {
        val s = state.value
        if (!s.media.pushToTalk || !visible || s.muted || s.deafened || s.pending || !capture.active || s.phase != "connected") return
        release?.cancel(); gate.gain = s.media.input
        _state.update { it.copy(talking = true) }
    }
    internal fun releaseTalk(immediate: Boolean) {
        release?.cancel()
        if (!state.value.media.pushToTalk) return
        fun silence() { gate.gain = 0f; _state.update { it.copy(talking = false) } }
        if (immediate || state.value.media.delayMs == 0) silence()
        else release = scope.launch { delay(state.value.media.delayMs.toLong()); silence() }
    }
    internal val testsAllowed get() = (state.value.phase == "disconnected" || state.value.phase == "connected") &&
        state.value.muted && !state.value.deafened && !state.value.pending && state.value.recovery == null &&
        !transitions.isLocked && !capture.active && !state.value.screenBusy && !state.value.cameraBusy && !state.value.micBusy
    val canTestMicrophone get() = testsAllowed && visible && hasMicrophonePermission
    private fun testFailed() { _state.update { it.copy(testError = "Audio test failed. Check your device and Android permissions, then try again.") } }
    internal suspend fun testMicrophone(monitor: Boolean) {
        val request = ++testRequest; val epoch = generation
        _state.update { it.copy(testError = null) }
        try {
            val allowed = hasMicrophonePermission || requestMicrophone?.invoke() == true
            if (request != testRequest || epoch != generation) return
            check(allowed && canTestMicrophone)
            micTest.start(if (monitor) state.value.volume else 0f, state.value.media.input)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { testFailed() }
    }
    fun stopMicrophoneTest() { ++testRequest; micTest.stop() }
    internal fun diagnostics(show: (String) -> Unit) {
        val live = room ?: return show("Join voice to see connection statistics.")
        val policy = VoiceAudioPolicy.policy(state.value.profile)
        val input = if (capture.active) gate.format else "Mic off"
        live.getSubscriberRTCStats { report ->
            val stats = report.statsMap
            val result = buildString {
                appendLine("$input · echo cancellation: "+policy.echoCancellation+" · noise suppression: "+policy.noiseSuppression+" · auto gain: "+policy.autoGainControl)
                stats.values.forEach { stat ->
                    val m = stat.members
                    if (stat.type == "inbound-rtp" && m["kind"] == "audio") {
                        val codec = stats[m["codecId"]?.toString()]?.members
                        appendLine(listOfNotNull(codec?.get("mimeType"), codec?.get("clockRate"), codec?.get("channels")?.let { if (it.toString() == "1") "mono" else "$it ch" }).joinToString(" · "))
                        for (key in listOf("packetsLost", "jitter", "concealedSamples", "fecPacketsReceived")) m[key]?.let { appendLine("$key: $it") }
                    }
                    if (stat.type == "candidate-pair" && m["nominated"] == true) {
                        val candidate = stats[m["localCandidateId"]?.toString()]?.members
                        appendLine(if (candidate?.get("candidateType") == "relay") "Relay" else "Direct")
                        appendLine("Transport: "+candidate?.get("protocol")+" · RTT (s): "+m["currentRoundTripTime"])
                        m["availableOutgoingBitrate"]?.let { appendLine("Available bitrate: $it bps") }
                    }
                }
            }
            scope.launch { if (room === live) show(result) }
        }
    }
    internal fun moderate(roomId: String, accountId: String, action: String) = perform {
        val target = state.value.snapshot?.rooms?.firstOrNull { it.id == roomId && it.canModerate }
        check(accountId != account && target != null && !state.value.moderationPending) { "Moderation is unavailable." }
        val participant = target.participants?.firstOrNull { it.accountId == accountId }
        check(when (action) {
            "stop_camera" -> participant?.camera == true
            "stop_screen_share" -> participant?.screenShare == true
            "unban" -> participant == null
            else -> participant != null
        }) { "The participant or media changed. Check the room again." }
        _state.update { it.copy(moderationPending = true) }
        try { controlApi.moderate(roomId, accountId, action); refreshNow() }
        finally { _state.update { it.copy(moderationPending = false) } }
    }
}
