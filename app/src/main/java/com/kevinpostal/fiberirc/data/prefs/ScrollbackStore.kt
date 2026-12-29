package com.kevinpostal.fiberirc.data.prefs

import android.content.Context
import android.util.AtomicFile
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.e2ee.KeystoreDraftSealer
import com.kevinpostal.fiberirc.data.e2ee.sha256Hex
import com.kevinpostal.fiberirc.data.irc.*
import java.io.File
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Stores authenticated wire pages only. A cache hit is not permission to display it: both a fresh
 * account header and the exact server validator are required even after an offline restart. */
class ScrollbackStore(context: Context, private val api: SiteApi) : IrcClientListener {
    data class Consent(val owner: String = "", val mode: String = "off", val recent: Boolean = false,
                       val warm: Boolean = false, val error: String? = null)
    private val dir = File(context.noBackupFilesDir, "history-v1")
    private val prefs = context.getSharedPreferences("history-consent-v1", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Consent())
    val consent = state.asStateFlow()
    private val io = Mutex()
    private val scope = MainScope()
    private var manager: IrcSessionManager? = null
    private var preload: Job? = null
    private val visits = LinkedHashSet<String>()
    private val manifestCursors = mutableMapOf<String, String>()
    private var pins: PinListStore? = null
    @Volatile private var epoch = 0L
    private data class Visit(val generation: Long, val connection: Long, val chat: String, val revision: Long)
    private val inFlight = mutableMapOf<IrcBuffer, Visit>()
    private val origin = api.url("api").toString()

    fun bind(me: Me?, session: IrcSessionManager?, pinList: PinListStore?) {
        manager?.removeListener(this)
        manager = session
        pins = pinList
        preload?.cancel()
        visits.clear()
        manifestCursors.clear()
        epoch++
        val id = me?.takeUnless { it.impersonating }?.id.orEmpty()
        val same = id.isNotBlank() && prefs.getString("owner", null) == sha256Hex("$origin|$id")
        state.value = Consent(id, mode(me), same && prefs.getBoolean("recent", false), same && prefs.getBoolean("warm", false))
        session?.addListener(this)
        if (!same) prefs.edit().clear().apply()
        val generation = epoch
        scope.launch {
            try { disk { if (generation == epoch) prune(purge = !same, revokeWarm = state.value.mode !in WARM_MODES) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == epoch) storageFailure() }
        }
        schedule()
    }

    private fun mode(me: Me?) = (me?.capabilities?.get("historyWarm") as? JsonPrimitive)?.content
        ?.takeIf { it in setOf("priority", "all", "shadow") } ?: "off"

    fun refresh(me: Me) {
        val old = state.value
        if (old.owner.isEmpty()) return
        if (me.impersonating || me.id != old.owner) { bind(null, null, null); return }
        val mode = mode(me)
        if (mode != old.mode) {
            val generation = ++epoch
            manifestCursors.clear()
            state.value = old.copy(mode = mode)
            if (mode !in WARM_MODES) scope.launch {
                try { disk { if (generation == epoch) prune(revokeWarm = true) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (epoch == generation) storageFailure() }
            }
            schedule()
        }
    }

    suspend fun change(recent: Boolean, warm: Boolean) {
        val old = state.value
        check(old.owner.isNotBlank() && (!warm || old.mode != "off" || old.warm))
        val generation = ++epoch
        preload?.cancel()
        manifestCursors.clear()
        state.value = old.copy(recent = false, warm = false)
        try {
            disk {
                if (generation != epoch) return@disk
                // Revoke first, so a failed purge or process death cannot restore old consent.
                check(prefs.edit().clear().commit())
                prune(purge = !recent && !warm, revokeRecent = !recent, revokeWarm = !warm || old.mode !in WARM_MODES)
                if (recent || warm) {
                    val aad = "ircfiber-history/v1/probe".encodeToByteArray()
                    val sealed = KeystoreDraftSealer.seal(byteArrayOf(1), aad)
                    check(KeystoreDraftSealer.open(sealed, aad).contentEquals(byteArrayOf(1)))
                    if (generation == epoch) check(prefs.edit().putString("owner", sha256Hex("$origin|${old.owner}"))
                        .putBoolean("recent", recent).putBoolean("warm", warm).commit())
                }
            }
            if (generation == epoch) { state.value = old.copy(recent = recent, warm = warm, error = null); schedule() }
        } catch (e: Exception) {
            if (generation == epoch) storageFailure()
            throw e
        }
    }

    private fun storageFailure() {
        epoch++
        manifestCursors.clear()
        prefs.edit().clear().apply()
        state.value = state.value.copy(recent = false, warm = false, error = "Local history unavailable. Retry removing saved pages.")
        preload?.cancel()
    }

    private suspend fun <T> disk(block: () -> T): T = withContext(Dispatchers.IO) { io.withLock { block() } }

    private fun prune(purge: Boolean = false, revokeRecent: Boolean = false, revokeWarm: Boolean = false) {
        if (!dir.exists()) return
        var warmBytes = 0L; var recentBytes = 0L; var warmCount = 0; var recentCount = 0
        val now = System.currentTimeMillis()
        for (file in checkNotNull(dir.listFiles()).sortedByDescending { it.lastModified() }) {
            val warm = file.name.startsWith("w-")
            val expired = now - file.lastModified() !in 0L until TTL
            val remove = purge || expired || (if (warm) revokeWarm else revokeRecent) || file.name.endsWith(".new")
            val excessive = if (remove) false else if (warm) {
                warmBytes += file.length(); ++warmCount > 96 || warmBytes > 4194304L
            } else { recentBytes += file.length(); ++recentCount > 128 || recentBytes > 8388608L }
            if (remove || excessive) check(file.delete())
        }
    }

    private data class Page(val validator: String, val body: String)
    private fun key(network: String, chat: String, warm: Boolean) =
        (if (warm) "w-" else "r-") + sha256Hex("$origin|${state.value.owner}|$network|$chat")

    private suspend fun read(key: String, generation: Long): Page? = disk {
        if (generation != epoch) return@disk null
        val file = File(dir, key)
        if (!file.exists()) return@disk null
        if (System.currentTimeMillis() - file.lastModified() !in 0L until TTL || file.length() !in 1..MAX_BYTES) {
            check(file.delete()); return@disk null
        }
        val bytes = KeystoreDraftSealer.open(AtomicFile(file).readFully(), "ircfiber-history/v1/$key".encodeToByteArray())
        val page = bytes.decodeToString(throwOnInvalidSequence = true)
        val stamp = page.substringBefore('\n').toLong()
        if (System.currentTimeMillis() - stamp !in 0L until TTL) { check(file.delete()); return@disk null }
        val data = page.substringAfter('\n')
        Page(data.substringBefore('\n'), data.substringAfter('\n'))
    }

    private suspend fun write(key: String, page: Page?, generation: Long) = disk {
        if (generation != epoch) return@disk
        val file = File(dir, key)
        if (page == null) { if (file.exists()) check(file.delete()); return@disk }
        val bytes = "${System.currentTimeMillis()}\n${page.validator}\n${page.body}".encodeToByteArray()
        if (bytes.size + 64 > MAX_BYTES) return@disk
        val sealed = KeystoreDraftSealer.seal(bytes, "ircfiber-history/v1/$key".encodeToByteArray())
        if (generation != epoch) return@disk
        check(dir.isDirectory || dir.mkdirs())
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(sealed); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
        prune()
    }

    fun visit(c: IrcClient, b: IrcBuffer) {
        val settings = state.value
        if (!settings.recent && !settings.warm || !eligible(c, b)) return
        val network = c.settings.networkId
        val chat = b.name
        if (b.kind == IrcBufferKind.CHANNEL) {
            val id = "$network:$chat"
            visits.remove(id); visits.add(id)
            if (visits.size > 48) visits.remove(visits.first())
        }
        val generation = epoch
        val connection = c.connectionEpoch
        val visit = Visit(generation, connection, chat, b.visitRevision)
        if (inFlight[b] == visit) return
        inFlight[b] = visit
        val recentKey = key(network, chat, false)
        val warmKey = key(network, chat, true)
        fun current() = inFlight[b] === visit && epoch == generation && c.connectionEpoch == connection &&
            b.visitRevision == visit.revision && b.name == chat && b.onScreen && eligible(c, b)
        scope.launch {
            try {
                val warm = if (settings.warm && settings.mode in WARM_MODES && b.kind == IrcBufferKind.CHANNEL) read(warmKey, generation) else null
                val recent = if (warm == null && settings.recent) read(recentKey, generation) else null
                if (!current() || warm == null && !settings.recent) return@launch
                val headers = mutableMapOf(OWNER to settings.owner, "Cache-Control" to "no-store")
                if (warm != null) headers[VALIDATOR] = warm.validator
                else {
                    headers["Accept"] = PAGE_TYPE
                    if (recent != null) headers["If-None-Match"] = recent.validator
                }
                val path = api.url("api", "channels", network, chat, "messages").encodedPath.substringAfter("/api")
                val result = api.rawApiRequest("GET", path, "count=200&lite=1", null, headers).getOrNull() ?: return@launch
                if (!current()) return@launch
                if (result.code in setOf(401,403,404,410)) { forget(c, b); return@launch }
                if (result.headers[OWNER] != settings.owner) return@launch
                val etag = result.headers["ETag"]
                val body = when {
                    result.code == 304 && warm != null && result.headers[VALIDATOR] == warm.validator -> warm.body
                    result.code == 304 && recent != null && etag == recent.validator && tag(recent.body) == etag -> recent.body
                    result.code == 200 -> result.body
                    else -> return@launch
                }
                if (body.length > MAX_BYTES) return@launch
                val rows = withContext(Dispatchers.Default) { wireRows(body, chat) } ?: return@launch
                if (!current()) return@launch
                c.mergeRetained(b, rows)
                if (result.code == 200) {
                    if (warm != null) write(warmKey, null, generation)
                    else if (settings.recent && result.headers["Content-Type"]?.substringBefore(';') == PAGE_TYPE) {
                        val page = if (rows.isNotEmpty() && etag != null && tag(body) == etag) Page(etag, body) else null
                        write(recentKey, page, generation)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (current()) storageFailure() }
            finally { if (inFlight[b] === visit) inFlight.remove(b) }
        }
    }

    private fun eligible(c: IrcClient, b: IrcBuffer) = c.settings.viaBouncer && c.isAppActive() &&
        c.state == IrcState.CONNECTED && manager?.client(c.settings.networkId) === c && c.buffer(b.name) === b &&
        (b.kind == IrcBufferKind.QUERY && !c.serviceIdentity(b.name, "") || c.activeChannel(b)) && c.lockDecision(b.name) == IrcLockDecision.OFF

    override fun onAttachReplayFinished(client: IrcClient) {
        client.buffers.firstOrNull { it.onScreen }?.let { visit(client, it) }
        schedule()
    }
    override fun onBufferRemoved(client: IrcClient, buffer: IrcBuffer) = forget(client, buffer)
    override fun onLinesChanged(client: IrcClient, buffer: IrcBuffer) = forget(client, buffer)
    private fun forget(c: IrcClient, b: IrcBuffer) {
        inFlight.remove(b)
        if (!state.value.recent && !state.value.warm) return
        val generation = epoch
        val keys = listOf(key(c.settings.networkId, b.name, true), key(c.settings.networkId, b.name, false))
        scope.launch {
            try { keys.forEach { write(it, null, generation) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == generation) storageFailure() }
        }
    }

    /** Shadow pilots advance one in-memory manifest cursor per pass. Never read or store messages. */
    private suspend fun checkManifest(settings: Consent, client: IrcClient, generation: Long) {
        val network = client.settings.networkId
        val connection = client.connectionEpoch
        val after = manifestCursors[network]
        val params = mutableMapOf("networkId" to network)
        if (after != null) params["after"] = after
        val query = api.url(listOf("api", "history", "warm", "v1", "manifest"), params).encodedQuery
        val response = api.rawApiRequest("GET", "/history/warm/v1/manifest", query, null,
            mapOf(OWNER to settings.owner, "X-IRC-Fiber-History-Warm" to "v1", "Cache-Control" to "no-store")).getOrNull() ?: return
        if (generation != epoch || connection != client.connectionEpoch ||
            client.buffers.none { it.kind == IrcBufferKind.CHANNEL && eligible(client, it) } ||
            response.code != 200 || response.headers[OWNER] != settings.owner ||
            response.headers["Content-Type"]?.substringBefore(';') != "application/json" || response.body.length > 65536) return
        val root = runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull() ?: return
        val channels = root["channels"] as? JsonArray ?: return
        if (channels.size > 64) return
        fun valid(name: String) = name.length in 2..512 && name.first() in "#&+!" &&
            name.none { it.isWhitespace() || it.isISOControl() || it == ',' }
        val checked = mutableSetOf<String>()
        for (row in channels) {
            val item = row as? JsonObject ?: return
            val name = item.text("channel") ?: return
            if (item.text("networkId") != network || !valid(name) || !checked.add(name)) return
        }
        if (root["next"] == JsonNull) manifestCursors.remove(network)
        else {
            val next = root.text("next") ?: return
            if (channels.isEmpty() || next == after || !valid(next)) return
            manifestCursors[network] = next
            if (manifestCursors.size > 64) manifestCursors.remove(manifestCursors.keys.first())
        }
    }

    private fun schedule() {
        preload?.cancel()
        val settings = state.value
        val session = manager ?: return
        if (!settings.warm || settings.owner.isBlank() || settings.mode == "off") return
        val generation = epoch
        preload = scope.launch {
            delay(5000)
            if (settings.mode == "shadow") {
                for (client in session.clients.value) {
                    if (generation != epoch || !client.isAppActive()) break
                    if (client.buffers.none { !it.onScreen && it.kind == IrcBufferKind.CHANNEL && eligible(client, it) }) continue
                    if (session.clients.value.any { it.buffers.any { b -> b.historyLoading } }) break
                    checkManifest(settings, client, generation)
                    delay(1500)
                }
                return@launch
            }
            val visited = visits.toList().asReversed().withIndex().associate { it.value to it.index + 1 }
            val queue = session.clients.value.flatMap { c -> c.buffers.mapNotNull { b ->
                if (b.kind != IrcBufferKind.CHANNEL || b.onScreen || !eligible(c, b)) return@mapNotNull null
                val network = c.settings.networkId
                val priority = when {
                    pins?.isPinned(network, b.name) == true -> 0
                    "$network:${b.name}" in visited -> visited.getValue("$network:${b.name}")
                    settings.mode == "all" -> visited.size + 1
                    else -> return@mapNotNull null
                }
                Triple(priority, c, b)
            } }.sortedBy { it.first }.take(96)
            for ((_, c, b) in queue) {
                if (generation != epoch || !c.isAppActive()) break
                while (session.clients.value.any { it.buffers.any { buf -> buf.historyLoading } }) {
                    delay(1000)
                    if (generation != epoch || !c.isAppActive()) return@launch
                }
                if (b.onScreen || !eligible(c, b)) continue
                val connection = c.connectionEpoch
                val network = c.settings.networkId
                val cacheKey = key(network, b.name, true)
                val item = buildJsonObject { put("networkId", network); put("channel", b.name) }
                val request = buildJsonObject { put("items", JsonArray(listOf(item))) }
                val response = api.rawApiRequest("POST", "/history/warm/v1/pages", null, request,
                    mapOf(OWNER to settings.owner, "X-IRC-Fiber-History-Warm" to "v1")).getOrNull() ?: break
                if (response.code != 200 || response.headers[OWNER] != settings.owner ||
                    response.headers["Content-Type"]?.substringBefore(';') != "application/json" || response.body.length > 262144) break
                if (generation != epoch || b.onScreen || c.connectionEpoch != connection || !eligible(c, b)) continue
                val page = runCatching { Json.parseToJsonElement(response.body).jsonObject["results"]?.jsonArray?.single()?.jsonObject }.getOrNull() ?: break
                val validator = page.text("validator")
                val body = page["messages"]?.toString()
                if (page.text("networkId") == network && page.text("channel").equals(b.name, true) && page.text("status") == "full" &&
                    validator != null && validator.matches(Regex("[a-f0-9]{64}")) && body != null && body.encodeToByteArray().size <= 65536 &&
                    wireRows(body, b.name)?.isNotEmpty() == true) {
                    try { write(cacheKey, Page(validator, body), generation) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { if (generation == epoch) storageFailure(); break }
                }
                delay(1500)
            }
        }
    }

    private companion object {
        const val TTL = 86400000L
        const val MAX_BYTES = 524288L
        const val OWNER = "X-IRC-Fiber-Account"
        const val VALIDATOR = "X-IRC-Fiber-Warm-Validator"
        const val PAGE_TYPE = "application/vnd.ircfiber.scrollback-page+json"
        val WARM_MODES = setOf("priority", "all")
        fun tag(body: String) = "\"${sha256Hex(body)}\""
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

internal fun wireRows(body: String, chat: String): List<IrcMessage>? = runCatching {
    val raw = Json.parseToJsonElement(body)
    val rows = (raw as? JsonArray) ?: raw.jsonObject.getValue("messages").jsonArray
    require(rows.size <= 200)
    rows.mapNotNull { entry ->
        val row = entry.jsonObject
        require(row.keys.none { it in listOf("e2e", "decrypted", "sentences", "pendingState", "attachments") })
        val t = row.getValue("t").jsonPrimitive.long
        require(t in 1..8640000000000000L)
        val cmd = row.text("command") ?: row.text("c") ?: error("Missing command")
        if (cmd != "NOTICE" && cmd != "PRIVMSG") return@mapNotNull null
        val text = row.text("text") ?: row.text("x") ?: return@mapNotNull null
        val nick = row.text("nick") ?: row.text("n") ?: return@mapNotNull null
        val mask = (row.text("hostmask") ?: row.text("hm"))?.substringAfter('!')
        val tags = (row["tags"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }?.toMutableMap() ?: mutableMapOf()
        val msgid = row.text("msgid") ?: row.text("m") ?: row.text("i")
        val account = row.text("account") ?: row.text("a")
        (row.text("editOf") ?: row.text("eo"))?.let { tags["edit_of"] = it }
        val run = row.text("ar") ?: row.text("agentRun") ?: tags["+ircfiber.com/run"]
        if (run != null) {
            // A restored hint must describe the exact retained message. Keep ambiguous rows plain.
            val params = (row["params"] ?: row["p"]) as? JsonArray
            val target = (params?.firstOrNull() as? JsonPrimitive)?.contentOrNull
            val id = msgid ?: tags["msgid"]
            val owner = account ?: tags["account"]
            if (row["edited"] == JsonPrimitive(true) || row["redacted"] == JsonPrimitive(true) ||
                (target != null && target != chat) || row.text("target")?.let { it != chat } == true ||
                row.text("m")?.let { it != id } == true || row.text("a")?.let { it != owner } == true ||
                tags["msgid"]?.let { it != id } == true || tags["account"]?.let { it != owner } == true ||
                tags["+ircfiber.com/run"]?.let { it != run } == true || row.text("agentRun")?.let { it != run } == true
            ) tags.remove("+ircfiber.com/run") else tags["+ircfiber.com/run"] = run
        }
        msgid?.let { tags["msgid"] = it }
        account?.let { tags["account"] = it }
        row.text("eid")?.let { tags["eid"] = it }
        IrcMessage(tags = tags, nick = nick, user = mask?.substringBefore('@'), host = mask?.substringAfter('@'),
            command = cmd, params = listOf(chat, text), time = Instant.ofEpochMilli(t))
    }
}.getOrNull()
