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
    }, ::report)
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
            if (state.value.session?.camera == true) perform { turnCameraOff() }
        } else refresh()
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
            override suspend fun join(roomId: String) {
                refreshNow()
                this@VoiceRoomOwner.join(roomId, replacing = state.value.session?.id)
                // The admitted session reads `joining` (cannot speak) until the SFU activation lands:
                // poll the snapshot up to 5 s, then unmute. A refusal leaves the call up, muted.
                var tries = 0
                while (tries++ < 10) {
                    val s = state.value.session
                    if (s?.status == VoiceSessionStatus.CONNECTED && s.canSpeak) break
                    delay(500)
                    refreshNow()
                }
                runCatching { setMuted(false) }
                    .onFailure { android.util.Log.w("FiberIRC/voice", "call unmute failed: ${it.javaClass.simpleName}") }
            }
            override suspend fun leave(roomId: String) {
                leave()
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
            onOpen = { onSocketOpen?.invoke() }).also { it.start() }
        reconcile = scope.launch { while (account == accountId) { refreshNow(); delay(5_000) } }
    }
    /** Immediate local hardware/output stop precedes every account/cookie teardown await. */
    fun unbind() {
        val oldApi = api; val id = _state.value.session?.takeIf { it.ownedByThisClient }?.id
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
            if (authoritative?.serverMuted == true || authoritative?.canSpeak == false ||
                (authoritative?.muted == true && capture.active)) {
                ++captureGeneration; stopCapture()
            }
            val session = if (current?.ownedByThisClient == true && authoritative?.id == current.id) authoritative else if (room == null) authoritative else current
            val joined = session?.takeIf { it.ownedByThisClient }?.let { owned -> snapshot.rooms.firstOrNull { it.id == owned.roomId } }
            _state.update { it.copy(snapshot = snapshot, session = session,
                muted = it.muted || authoritative?.muted == true || authoritative?.serverMuted == true,
                deafened = it.deafened || authoritative?.deafened == true,
                // Every snapshot restarts the clock: `watch.nowMs` is the server's time when this one was built.
                watchArrivedAt = if (joined?.watch != null) arrived else 0) }
            if (joined != null && membershipRule.settle(joined)) playMembershipCue(true)
            micTest.updateEligibility(canTestMicrophone)
            if (state.value.deafened) membershipCues.stop()
            room?.setSpeakerMute(state.value.deafened)
            subscribe()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (epoch == generation && a === api) report(e) }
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
                _state.update { it.copy(phase = "connected", muted = true) }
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
    suspend fun setMuted(value: Boolean) {
        micTest.stop()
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
                check(voiceMayUnmute(state.value.phase == "connected", state.value.deafened, s.serverMuted, s.canSpeak)) { "Speaking is not permitted right now" }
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
                            check(!result.muted && !result.deafened && !result.serverMuted && result.canSpeak) { "Speaking was not authorized" }
                            allowed = result
                            _state.update { it.copy(session = result) }
                        },
                        create = {
                            micTest.stop()
                            r.setMicrophoneMute(false)
                            OwnedTrack(r, r.localParticipant.createAudioTrack("microphone", policy.captureOptions()))
                        },
                        publish = { owned ->
                            owned.track.start()
                            check(r.localParticipant.publishAudioTrack(owned.track, policy.publishOptions())) { "Microphone publication failed" }
                        },
                        current = { epoch == generation && a === api && room === r && intent == captureGeneration },
                    )
                    _state.update { it.copy(session = checkNotNull(allowed), muted = false, error = null, errorCode = null) }
                } catch (e: Exception) {
                    if (epoch == generation && a === api) {
                        stopCapture()
                        allowed?.let { granted -> _state.update { it.copy(session = granted, muted = true) } }
                        perform { setMuted(true) }
                    }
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
        try { a.putWatch(roomId, videoId, playing, positionMs.coerceIn(0, VOICE_WATCH_MAX_POSITION_MS)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return }
        refresh()
    }
    suspend fun stopWatch() { controlApi.deleteWatch(sharedRoom().id); refresh() }
    suspend fun stopBrowser() { controlApi.stopBrowser(sharedRoom().id); refresh() }
    /**
     * Input for the room's server browser. Commands collect here and leave every 50 ms, in order and at most 16
     * a request ([takeBrowserBatch]); a refused request drops what is still waiting.
     */
    fun queueBrowser(command: JsonObject) {
        val a = api ?: return
        val roomId = state.value.session?.takeIf { it.ownedByThisClient }?.roomId ?: return
        browserQueue += command
        if (browserSender?.isActive == true) return
        browserSender = scope.launch {
            while (browserQueue.isNotEmpty()) {
                delay(BROWSER_SEND_INTERVAL_MS)
                try { a.browserCommands(roomId, JsonArray(takeBrowserBatch(browserQueue))) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { browserQueue.clear(); report(e) }
            }
        }
    }

    /**
     * True while the room screen or mini player is visible. Remote camera/screen-share subscribes only
     * then (autosubscribe stays off); screen share is view-only.
     */
    fun setVideoVisible(visibleVideo: Boolean) {
        if (state.value.videoVisible == visibleVideo) return
        _state.update { it.copy(videoVisible = visibleVideo) }
        subscribe()
    }

    /**
     * Camera-on order (mirrors the mic's server-first rule): CAMERA runtime permission, then PATCH
     * `control {camera:true}` with the current muted/deafened/controlRevision, then wait up to 5 s for
     * the LiveKit participant permission to include CAMERA, then publish the front camera. Off is
     * unpublish, then PATCH `{camera:false}`. Failures unwind (unpublish + PATCH false).
     */
    suspend fun setCameraEnabled(on: Boolean) {
        if (!on) {
            turnCameraOff()
            return
        }
        micTest.stop()
        val epoch = generation; val a = controlApi
        transitions.withLock {
            checkCurrent(epoch, a)
            val owned = state.value.session?.takeIf { it.ownedByThisClient }
                ?: error("Join a voice room before turning the camera on")
            val voiceRoom = state.value.snapshot?.rooms?.firstOrNull { it.id == owned.roomId }
                ?: error("This voice room is unavailable")
            check(voiceRoom.cameraAllowed) { "Camera is off in this room" }
            check(visible) { "Open the app to turn the camera on" }
            _state.update { it.copy(cameraBusy = true, error = null, errorCode = null) }
            try {
                val gates = object : CameraOrderGates {
                    override suspend fun ensurePermission(): Boolean {
                        if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED) return true
                        check(visible) { "Open the app to allow camera access" }
                        return requestCamera?.invoke() == true
                    }
                    override suspend fun patchCameraOn(): VoiceSession {
                        checkCurrent(epoch, a)
                        val current = checkNotNull(state.value.session).also { check(it.ownedByThisClient) }
                        val result = a.control(current, state.value.muted, state.value.deafened, camera = true)
                        checkCurrent(epoch, a)
                        _state.update { it.copy(session = result) }
                        return result
                    }
                    override suspend fun awaitPublishPermission(): Boolean {
                        return withTimeoutOrNull(5_000) {
                            while (true) {
                                val live = room
                                if (live == null || epoch != generation || api !== a) return@withTimeoutOrNull false
                                if (live.localParticipant.permissions?.canPublishSources
                                    ?.contains(Track.Source.CAMERA) == true) return@withTimeoutOrNull true
                                delay(200)
                            }
                            @Suppress("UNREACHABLE_CODE") true
                        } == true
                    }
                    override suspend fun publish(): Boolean {
                        val live = room ?: return false
                        if (epoch != generation || api !== a) return false
                        return live.localParticipant.setCameraEnabled(true)
                    }
                    override suspend fun patchCameraOff() {
                        if (epoch != generation || api !== a) return
                        val current = state.value.session?.takeIf { it.ownedByThisClient } ?: return
                        val result = a.control(current, state.value.muted, state.value.deafened, camera = false)
                        if (epoch == generation && api === a) _state.update { it.copy(session = result) }
                    }
                    override suspend fun unpublish() {
                        runCatching { room?.localParticipant?.setCameraEnabled(false) }
                    }
                }
                cameraTurnOn(gates)
                checkCurrent(epoch, a)
                _state.update { it.copy(frontCamera = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == generation && api === a) report(e)
                throw e
            } finally {
                if (epoch == generation && api === a) _state.update { it.copy(cameraBusy = false) }
            }
        }
        service?.update()
    }

    private suspend fun turnCameraOff() {
        val a = api ?: return
        val epoch = generation
        transitions.withLock {
            runCatching { room?.localParticipant?.setCameraEnabled(false) }
            if (epoch != generation || api !== a) return
            val owned = state.value.session?.takeIf { it.ownedByThisClient } ?: return
            if (!owned.camera) return
            try {
                val result = a.control(owned, state.value.muted, state.value.deafened, camera = false)
                if (epoch == generation && api === a) _state.update { it.copy(session = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == generation && api === a) report(e)
            }
        }
    }

    /** Flips the published camera between front and back. */
    suspend fun switchCamera() {
        val epoch = generation; val a = controlApi
        transitions.withLock {
            checkCurrent(epoch, a)
            val live = room ?: error("Join a voice room before switching cameras")
            val video = live.localParticipant.videoTrackPublications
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
            out += VoiceVideoTrackInfo(selfId, source, local = true, live = session.camera && !publication.muted, track = videoTrackId(track))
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
        _state.update { if (it.videoTracks == out) it else it.copy(videoTracks = out) }
    }
    /** Stop locally now; logout must not wait indefinitely for a remote removal operation. */
    fun stopBeforeCredentialLoss() { scope.launch(start = CoroutineStart.UNDISPATCHED) { leave() } }
    suspend fun leave() {
        val a = api; val s = state.value.session?.takeIf { it.ownedByThisClient }
        ++captureGeneration; ++generation; val epoch = generation
        closeRoom(); serviceReady?.cancel(); serviceReady = null
        service?.finish(); service = null; micQualified = false
        _state.update { it.copy(session = null, phase = "disconnected", pending = s != null, muted = true, deafened = false, speakers = emptySet()) }
        // Rebuild account event callbacks after a connection generation changes; the instance stays in memory.
        restartEvents()
        try { if (s != null && a != null) a.leave(s.id) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (epoch == generation) report(e) }
        finally { if (epoch == generation) { _state.update { it.copy(pending = false) }; refresh() } }
    }
    private fun restartEvents() {
        events?.close()
        if (api != null) events = VoiceEvents(http, baseUrl, deviceId, { refresh() }, { unbind() },
            onCallEvent = { event, call -> onCallFrame?.invoke(event, call) },
            onOpen = { onSocketOpen?.invoke() }).also { it.start() }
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
    private fun stopCapture() { runCatching { room?.setMicrophoneMute(true) }; capture.stop() }
    private fun closeRoom() {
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
        _state.update { it.copy(devices = emptyList(), route = null, videoTracks = emptyList(), cameraBusy = false) }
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
                // screen or mini player is visible. Screen share is view-only.
                remote.setSubscribed(showVideo && participantAccount != null &&
                    (remote.source == Track.Source.CAMERA || remote.source == Track.Source.SCREEN_SHARE))
            } else {
                val receive = voiceMayReceive(state.value.deafened, participantAccount != null) && remote.kind == Track.Kind.AUDIO
                remote.setSubscribed(receive)
                (remote.track as? RemoteAudioTrack)?.setVolume(if (!receive) 0.0 else effectiveVoiceVolume(
                    state.value.volume, state.value.participantVolumes[participantAccount] ?: 1f).toDouble())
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
                if (!state.value.pending) scope.launch { leave() }
            }
            is RoomEvent.TrackMuted -> if (event.participant === r.localParticipant) interrupt(state.value.phase) else refreshVideoTracks()
            is RoomEvent.ParticipantPermissionsChanged -> if (event.participant === r.localParticipant) refresh()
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
    val canTestMicrophone: Boolean get() = state.value.session?.ownedByThisClient == true &&
        micTestEligible(state.value.phase == "connected", state.value.muted, state.value.deafened, hasMicrophonePermission, visible,
            busy = transitions.isLocked || state.value.pending || capture.active)
    fun testMicrophone() {
        if (!hasMicrophonePermission) {
            _state.update { it.copy(error = "Microphone permission denied. You can keep listening; allow it in Android app settings to speak.") }
            return
        }
        if (!canTestMicrophone) return
        runCatching { micTest.start() }.onFailure { report(IllegalStateException(it.message ?: "Microphone test failed")) }
    }
    fun stopMicrophoneTest() { micTest.stop() }
}
