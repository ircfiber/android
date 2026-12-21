package com.kevinpostal.fiberirc.data.e2ee

import com.kevinpostal.fiberirc.data.api.originOf
import com.kevinpostal.fiberirc.data.diagnostics.AppLog as Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** The MLS control-plane frame types the runtime's `handleWsEvent` accepts; every other `/ws` frame is ignored. */
val MLS_EVENT_TYPES: Set<String> = setOf(
    "mls_commit",
    "mls_welcome",
    "mls_join_request",
    "mls_device_removed",
    "mls_device_reset",
    "mls_link",
    "mls_peers",
)

/** The server-to-client frame marking this socket as peer-push capable (never forwarded to the runtime). */
const val PEER_PUSH_READY_TYPE = "mls_peer_push_ready"

/** Most channels the runtime may watch for peer push on one network (`transport.watchPeers`). */
const val MAX_PEERS_WATCH_CHANNELS = 256

/** Largest `/ws` frame accepted: the server's 12 MiB MLS handshake limit plus JSON overhead. */
const val E2EE_EVENTS_MAX_FRAME_BYTES = 16 * 1024 * 1024

/** Reconnect delays after a failed/closed events socket, reset by a successful connection. */
val E2EE_EVENTS_BACKOFF_MS: List<Long> = listOf(1_000, 3_000, 8_000, 15_000, 30_000)

/** The delay before reconnect attempt [failures] (1-based count of consecutive failures). */
fun e2eeEventsBackoff(failures: Int): Long = E2EE_EVENTS_BACKOFF_MS[(failures - 1).coerceIn(0, E2EE_EVENTS_BACKOFF_MS.lastIndex)]

/**
 * The MLS events of one `/ws` text frame: `type` among [MLS_EVENT_TYPES]. The gateway batches queued frames as
 * `{"batch":[{...},{...}]}`, so each element of a batch (or of a bare array frame) counts like a standalone frame,
 * in order. Non-MLS frames (the initial state dump, chat backlog, settings) are skipped without parsing when they
 * can't contain one. Pure: unit-tested on the JVM.
 */
fun mlsEventsOf(frame: String): List<JsonObject> {
    if (!frame.contains("\"mls_")) return emptyList()
    val root = try {
        Json.parseToJsonElement(frame)
    } catch (_: SerializationException) {
        return emptyList()
    }
    fun one(e: JsonElement): JsonObject? {
        val o = e as? JsonObject ?: return null
        val type = (o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return o.takeIf { type in MLS_EVENT_TYPES }
    }
    fun many(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.mapNotNull(::one)
        is JsonObject -> {
            val batch = e["batch"]
            if (batch is JsonArray) batch.mapNotNull(::one) else listOfNotNull(one(e))
        }
        else -> emptyList()
    }
    return many(root)
}

/**
 * Whether one `/ws` text frame marks this socket as peer-push capable (`{"type":"mls_peer_push_ready"}`,
 * standalone or inside a batch). Never forwarded to the runtime: it flips the socket's push-ready transport state
 * instead. Pure: unit-tested on the JVM.
 */
fun isPeerPushReady(frame: String): Boolean {
    if (!frame.contains(PEER_PUSH_READY_TYPE)) return false
    val root = try {
        Json.parseToJsonElement(frame)
    } catch (_: SerializationException) {
        return false
    }
    fun one(e: JsonElement): Boolean {
        val o = e as? JsonObject ?: return false
        return (o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content == PEER_PUSH_READY_TYPE
    }
    return when (root) {
        is JsonArray -> root.any(::one)
        is JsonObject -> {
            val batch = root["batch"]
            if (batch is JsonArray) batch.any(::one) else one(root)
        }
        else -> false
    }
}

/** A validated `transport.watchPeers` request: the peer-push watch set of one network on this socket. */
data class PeersWatch(val networkId: String, val channels: List<String>)

/**
 * Validates the runtime's `transport.watchPeers` args (`{networkId: non-empty string, channels: string[0..256]}`),
 * or null when the shape is bad. Pure: unit-tested on the JVM.
 */
fun peersWatchOf(args: JsonObject): PeersWatch? {
    val networkId = (args["networkId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.isNotEmpty() } ?: return null
    val channels = (args["channels"] as? JsonArray ?: return null).map { e ->
        (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    }.takeIf { it.size <= MAX_PEERS_WATCH_CHANNELS } ?: return null
    return PeersWatch(networkId, channels)
}

/** The exact `mls_peers_watch` text frame for this watch set (key order is the wire contract's). */
fun PeersWatch.frame(): String = buildJsonObject {
    put("cmd", "mls_peers_watch")
    put("v", 1)
    put("network", networkId)
    put("channels", JsonArray(channels.map(::JsonPrimitive)))
}.toString()

/** `<api base>/ws?device=<settings device id>`, `https→wss`/`http→ws` (OkHttp upgrades the HTTP(S) URL itself). */
fun e2eeEventsUrl(baseUrl: String, settingsDeviceId: String): HttpUrl =
    baseUrl.toHttpUrl().newBuilder().addPathSegment("ws").addQueryParameter("device", settingsDeviceId).build()

/**
 * The account's cookie-authenticated MLS event stream: the gateway's `/ws` WebSocket over the app's shared
 * ircfiber.com client (its cookie jar and `X-IRCFiber-Device*` headers), with the matching `Origin` on the
 * handshake. IRC chat stays on the bouncer connection: only [MLS_EVENT_TYPES] frames reach [Listener.onEvents].
 * These are Redis pub/sub, not a replayable stream: after every (re)connect [Listener.onOpen] is the cue to
 * reconcile from durable state. Reconnects back off 1/3/8/15/30 s, reset after a successful open; a 401 stops for
 * good ([Listener.onUnauthorized]). Frames over [E2EE_EVENTS_MAX_FRAME_BYTES] close the socket (1009) and
 * reconnect. Foreground-only: the service [start]s it on foreground and [stop]s it on background/sign-out.
 *
 * Callbacks arrive on the main thread, in frame order.
 */
class E2eeEvents(
    httpClient: OkHttpClient,
    private val baseUrl: String,
    private val settingsDeviceId: () -> String,
    private val listener: Listener,
) {
    interface Listener {
        /** Connected (first time or again): reconcile state, since events in between are lost. */
        fun onOpen()

        /** MLS events of one frame, in order. */
        fun onEvents(events: List<JsonObject>)

        /**
         * The peer-push transport state of one events socket: [open] with its [epoch] when the socket opens (then
         * [pushReady] is false) and when `mls_peer_push_ready` arrives on it (then [pushReady] is true); not open
         * when the socket closes, fails or the client stops. The runtime is told through the `transport` op.
         */
        fun onTransport(epoch: Long, open: Boolean, pushReady: Boolean)

        /** The handshake was refused with 401: the site session is gone. No more retries. */
        fun onUnauthorized()
    }

    private val client = httpClient.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
    private val origin = originOf(baseUrl.toHttpUrl())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var running = false
    private var socket: WebSocket? = null
    private var failures = 0
    private var retry: Job? = null
    private var unauthorized = false

    /**
     * This socket's peer-push transport epoch: +1 for every new events socket, never reused within the process;
     * 0 until the first socket. Read beside [isOpen]/[transportPushReady] for the `transport` report after
     * bootstraps.
     */
    var transportEpoch: Long = 0
        private set

    /** Whether this socket has received `mls_peer_push_ready` (false until then and once it closes). */
    var transportPushReady: Boolean = false
        private set

    val isRunning: Boolean get() = running

    /**
     * Whether a socket is currently open: true only from `onOpen` until it closes, fails or stops. Handshakes in
     * flight still read closed, so bootstrap reports and `send` never see a half-open socket (main thread).
     */
    val isOpen: Boolean get() = socketOpen
    private var socketOpen = false

    /**
     * Writes one text frame (the runtime's `mls_peers_watch`) on the current open socket. Returns whether it was
     * written: false when no socket is open. Never queued for a later socket; the runtime re-sends after the next
     * ready. Any thread.
     */
    fun send(text: String): Boolean = socketOpen && socket?.send(text) == true

    /** Connects (main thread); no-op when running or after a 401. */
    fun start() {
        if (running || unauthorized) return
        running = true
        failures = 0
        connect()
    }

    /** Closes the socket and cancels retries (main thread). Restartable. */
    fun stop() {
        val wasOpen = socketOpen
        val epoch = transportEpoch
        running = false
        retry?.cancel()
        retry = null
        socket?.close(1000, null)
        socket = null
        socketOpen = false
        transportPushReady = false
        if (wasOpen) listener.onTransport(epoch, open = false, pushReady = false)
    }

    /** Terminal: [stop] and release the scope. */
    fun dispose() {
        stop()
        scope.cancel()
    }

    private fun connect() {
        transportEpoch = epochs.incrementAndGet()
        transportPushReady = false
        val epoch = transportEpoch
        val request = Request.Builder()
            .url(e2eeEventsUrl(baseUrl, settingsDeviceId()))
            .header("Origin", origin)
            .build()
        // Callbacks post to the main thread; by the time they run, `socket` holds this socket (assigned right here).
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onMain(webSocket) {
                failures = 0
                socketOpen = true
                listener.onOpen()
                listener.onTransport(epoch, open = true, pushReady = false)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // Character count ≤ UTF-8 size; the exact size is computed only for frames that could exceed.
                if (text.length > E2EE_EVENTS_MAX_FRAME_BYTES ||
                    (text.length > E2EE_EVENTS_MAX_FRAME_BYTES / 3 && text.encodeToByteArray().size > E2EE_EVENTS_MAX_FRAME_BYTES)
                ) {
                    webSocket.close(1009, "frame too large")
                    return
                }
                val ready = isPeerPushReady(text)
                val events = mlsEventsOf(text)
                if (events.isNotEmpty()) onMain(webSocket) { listener.onEvents(events) }
                if (ready) onMain(webSocket) {
                    transportPushReady = true
                    listener.onTransport(epoch, open = true, pushReady = true)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onMain(webSocket) { scheduleRetry() }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                response?.close()
                onMain(webSocket) {
                    if (code == 401) {
                        unauthorized = true
                        running = false
                        socket = null
                        socketOpen = false
                        transportPushReady = false
                        Log.w(TAG, "events handshake refused: 401")
                        listener.onTransport(epoch, open = false, pushReady = false)
                        listener.onUnauthorized()
                    } else {
                        Log.w(TAG, "events socket failed: ${code ?: t.javaClass.simpleName}")
                        scheduleRetry()
                    }
                }
            }
        })
    }

    /** Runs [block] on the main thread if [ws] is still this stream's live socket. */
    private fun onMain(ws: WebSocket, block: () -> Unit) {
        scope.launch { if (running && socket === ws) block() }
    }

    private fun scheduleRetry() {
        val epoch = transportEpoch
        socket = null
        socketOpen = false
        transportPushReady = false
        listener.onTransport(epoch, open = false, pushReady = false)
        if (!running) return
        failures += 1
        val wait = e2eeEventsBackoff(failures)
        retry?.cancel()
        retry = scope.launch {
            delay(wait)
            if (running && socket == null) connect()
        }
    }

    companion object {
        private const val TAG = "E2eeEvents"

        /** Peer-push transport epochs process-wide: every new events socket takes the next one, starting at 1. */
        private val epochs = AtomicLong(0)
    }
}
