package com.kevinpostal.fiberirc.support

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy

/**
 * The site's encryption API in memory: who is where, their devices and key packages, and each group's commits and
 * Welcome. Several accounts share one, as on the site; each account's [FakeSiteServer] hands its calls to [answer]
 * (web server threads). Ports iOS's `ScriptedKeyServer.swift`.
 */
class ScriptedKeyServer {
    /** An account's connection to the network: its address, and when it was made. */
    class Connection(val prefix: String, val generation: Long)

    private class Group {
        var epoch = 0L
        var members: JsonElement = NONE
        val commits = ArrayList<JsonObject>()
        var welcome: JsonObject? = null
    }

    val connections = ConcurrentHashMap<String, Connection>()

    /** The questions who in a channel can read, in order. */
    val lookups = CopyOnWriteArrayList<JsonObject>()
    private val devices = HashMap<String, LinkedHashMap<String, JsonObject>>()

    /** By device. */
    private val packages = HashMap<String, ArrayDeque<JsonElement>>()
    private val groups = HashMap<String, Group>()

    /** Whether [account] registered a device others can encrypt to. */
    @Synchronized
    fun knows(account: String): Boolean = devices[account].orEmpty().keys.any { !packages[it].isNullOrEmpty() }

    /**
     * The calls the runtime makes to register a device, find a channel's readers and found, join and follow their
     * group. Any other encryption call fails as without a connection; null for calls that aren't about encryption.
     */
    @Synchronized
    fun answer(account: String, request: RecordedRequest): MockResponse? {
        val url = request.requestUrl ?: return null
        val route = url.pathSegments.drop(1).toMutableList()
        if (route.firstOrNull() != "mls" && route.firstOrNull() != "kt") return null
        val body = request.body.clone().readUtf8().let { if (it.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(it) as JsonObject }
        val gid = if (route.size == 4 && route[1] == "groups") route[2].also { route[2] = "*" } else ""
        fun query(name: String) = url.queryParameter(name).orEmpty()

        return when ("${request.method} ${route.joinToString("/")}") {
            // Asked for with every reconnect. What changes in the meantime must reach the runtime all the same.
            "GET mls/policy" -> reply {}.setHeadersDelay(1, TimeUnit.SECONDS)
            "POST mls/groups/*/fanout", "POST mls/groups/*/request-join" -> reply {}
            "POST mls/devices" -> {
                val id = body.text("deviceId")
                devices.getOrPut(account) { LinkedHashMap() }[id] = buildJsonObject {
                    put("deviceId", id)
                    put("credential", body["credential"] ?: JsonNull)
                    put("suite", body["suite"] ?: JsonNull)
                    put("ktSeq", 1)
                    put("service", false)
                    put("lastUpdateAt", 1)
                }
                reply {}
            }
            "POST mls/keypackages" -> {
                packages.getOrPut(body.text("deviceId")) { ArrayDeque() } += body.list("keyPackages").mapNotNull { (it as? JsonObject)?.get("kp") }
                reply { put("retiredRefs", NONE) }
            }
            "GET mls/keypackages/count" -> reply {
                put("remaining", 100)
                put("lastResort", true)
            }
            "GET kt/lookup" -> {
                val name = accountOf(query("account"))
                reply {
                    put("account", name)
                    put("devices", JsonArray(devices[name].orEmpty().values.toList()))
                }
            }
            "POST mls/peers/channel" -> reply { readers(body, account) }
            "POST mls/groups/resolve" -> {
                val audience = body.list("audience").map { (it as JsonPrimitive).content }.sorted().joinToString(",")
                val id = MessageDigest.getInstance("SHA-256").digest("${body.text("target")} $audience".toByteArray())
                    .joinToString("") { "%02x".format(it) }
                reply {
                    put("gid", id)
                    put("epoch", groups[id]?.epoch ?: 0)
                    put("suite", devices[account]?.values?.firstOrNull()?.get("suite") ?: JsonNull)
                    put("archiverRequired", false)
                }
            }
            "GET mls/groups/*/info" -> reply {
                put("epoch", groups[gid]?.epoch ?: 0)
                put("members", groups[gid]?.members ?: NONE)
                put("staleDevices", NONE)
            }
            "GET mls/groups/*/welcome" -> groups[gid]?.welcome?.let { MockResponse().setBody(it.toString()) }
                ?: reply(403) { put("error", "not_a_member") }
            "GET mls/groups/*/handshakes" -> {
                val since = query("since").toLongOrNull() ?: 0
                reply { put("commits", JsonArray(groups[gid]?.commits.orEmpty().filter { it.number("epoch") >= since })) }
            }
            "POST mls/groups/*/bootstrap" -> reply {
                put("acquired", true)
                put("token", "t")
            }
            "POST mls/keypackages/claim" -> reply { claim(body) }
            "POST mls/groups/*/commit" -> {
                commit(body, gid)
                reply { put("epoch", groups[gid]?.epoch ?: 0) }
            }
            else -> MockResponse().apply { socketPolicy = SocketPolicy.DISCONNECT_AFTER_REQUEST }
        }
    }

    /** Those asked about who are signed in to the site from that address, with their devices. */
    private fun JsonObjectBuilder.readers(asked: JsonObject, account: String) {
        lookups += asked
        val own = connections[account]
        put("ownPrefix", own?.prefix.orEmpty())
        put("generation", own?.generation ?: 0)
        put("channel", asked["channel"] ?: JsonNull)
        put("expiresAt", System.currentTimeMillis() + 30_000)
        val peers = asked.list("prefixes").mapNotNull { prefix ->
            val (name, there) = connections.entries.firstOrNull { it.value.prefix == (prefix as JsonPrimitive).content } ?: return@mapNotNull null
            buildJsonObject {
                put("prefix", prefix)
                put("connectedAtMs", there.generation)
                put("usingIrcFiber", true)
                put("hasActiveDevices", devices[name] != null)
                devices[name]?.let {
                    put("account", name)
                    put("devices", JsonArray(it.values.toList()))
                }
            }
        }
        put("peers", JsonArray(peers))
    }

    private fun JsonObjectBuilder.claim(body: JsonObject) {
        val members = LinkedHashMap<String, JsonElement>()
        val resolved = LinkedHashMap<String, JsonElement>()
        for (address in body.list("accounts").map { (it as JsonPrimitive).content }) {
            val name = accountOf(address)
            resolved[address] = JsonPrimitive(name)
            val given = LinkedHashMap<String, JsonElement>()
            for (id in devices[name].orEmpty().keys) {
                if (id != body.text("excludeDeviceId")) packages[id]?.removeFirstOrNull()?.let { given[id] = it }
            }
            members[name] = JsonObject(given)
        }
        put("members", JsonObject(members))
        put("resolved", JsonObject(resolved))
    }

    private fun commit(body: JsonObject, gid: String) {
        val group = groups.getOrPut(gid) { Group() }
        val epoch = body.number("epoch")
        group.epoch = epoch + 1
        group.members = (body["memberDelta"] as? JsonObject)?.get("roster") ?: NONE
        group.commits += buildJsonObject {
            put("epoch", epoch)
            put("commit", body["commit"] ?: JsonNull)
        }
        val welcome = body["welcome"]
        if (welcome != null && welcome !is JsonNull) {
            group.welcome = buildJsonObject {
                put("epoch", group.epoch)
                put("welcome", welcome)
                put("ratchetTree", body["ratchetTree"] ?: JsonNull)
            }
        }
    }

    private fun reply(code: Int = 200, body: JsonObjectBuilder.() -> Unit): MockResponse =
        MockResponse().setResponseCode(code).setBody(buildJsonObject(body).toString())

    private companion object {
        val NONE = JsonArray(emptyList())

        /** Accounts are addressed as `site:<name>`, or by their bare name. */
        fun accountOf(address: String) = address.removePrefix("site:")

        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.longOrNull ?: 0
        fun JsonObject.list(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()
    }
}
