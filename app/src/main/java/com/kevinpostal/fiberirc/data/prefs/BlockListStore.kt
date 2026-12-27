package com.kevinpostal.fiberirc.data.prefs

import com.kevinpostal.fiberirc.data.api.SiteApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The account's ignore list (`prefs.ignores`). Only nick masks apply where a user@host is unavailable.
 * In memory only; edits apply after the server accepts them.
 */
class BlockListStore(private val save: suspend (List<String>) -> Unit) {
    constructor(api: SiteApi) : this({ masks ->
        api.postJson("api/me/ignores", buildJsonObject { put("ignores", JsonArray(masks.map(::JsonPrimitive))) }).getOrThrow()
    })

    private val _masks = MutableStateFlow<List<String>>(emptyList())
    val masks: StateFlow<List<String>> = _masks.asStateFlow()

    private var generation = 0L
    private var saving = false

    fun load(masks: List<String>?) {
        generation++
        saving = false
        _masks.value = masks ?: emptyList()
    }

    internal fun refresh(masks: List<String>) {
        if (!saving) _masks.value = masks
    }

    fun isBlocked(nick: String): Boolean = _masks.value.any { mask -> nickPattern(mask)?.let { glob(it, nick) } ?: false }

    fun matchesIdentity(nick: String, userHost: String?): Boolean = isBlocked(nick) ||
        (!userHost.isNullOrBlank() && _masks.value.any { glob(it, "$nick!$userHost") })

    /** Nicks blocked by app-applicable masks, in list order. */
    val blockedNicks: List<String> get() = _masks.value.mapNotNull(::nickPattern)

    suspend fun block(nick: String) {
        if (isBlocked(nick)) return
        commit(_masks.value + "$nick!*@*")
    }

    suspend fun unblock(nick: String) {
        val kept = _masks.value.filter { mask -> nickPattern(mask)?.let { !it.equals(nick, ignoreCase = true) } ?: true }
        if (kept.size == _masks.value.size) return
        commit(kept)
    }

    suspend fun changeMask(input: String, remove: Boolean) {
        val raw = input.trim()
        require(raw.isNotEmpty() && raw.length <= 200 && raw.none { it.isWhitespace() || it.isISOControl() || it in ",:" }) {
            "Use a nickname or nick!user@host mask."
        }
        val mask = when {
            '!' in raw -> raw
            '@' in raw -> "*!$raw"
            else -> "$raw!*@*"
        }
        val old = _masks.value
        val present = old.firstOrNull { it.equals(raw, true) || it.equals(mask, true) }
        if (remove) {
            require(present != null) { "That mask is not on the ignore list." }
            commit(old - present)
        } else {
            require(mask.matches(Regex("[^!@]+![^!@]+@[^!@]+")) && mask.any { it !in "!*?@" }) {
                "Use a specific nickname or nick!user@host mask."
            }
            require(present == null) { "That mask is already ignored." }
            commit(old + mask)
        }
    }

    internal suspend fun updateMasks(remove: List<String>, restore: List<String>) {
        commit((_masks.value - remove.toSet() + restore).distinct())
    }

    private suspend fun commit(next: List<String>) {
        check(!saving) { "Wait for the current ignore change to finish, then try again." }
        val session = generation
        saving = true
        try {
            save(next)
            if (session == generation) _masks.value = next
        } finally {
            if (session == generation) saving = false
        }
    }

    companion object {
        /** The nick part of a mask the app can apply, or null for user/host-specific masks. */
        fun nickPattern(mask: String): String? {
            val bang = mask.indexOf('!')
            val nick = if (bang < 0) mask else mask.substring(0, bang)
            if (nick.isEmpty()) return null
            if (bang < 0) return nick
            val rest = mask.substring(bang + 1)
            val at = rest.indexOf('@')
            val user = if (at < 0) rest else rest.substring(0, at)
            val host = if (at < 0) "" else rest.substring(at + 1)
            if (user != "*" || (host.isNotEmpty() && host != "*")) return null
            return nick
        }

        /** Case-insensitive glob: `*` any run, `?` one character. */
        fun glob(pattern: String, text: String): Boolean {
            val p = pattern.lowercase()
            val t = text.lowercase()
            var pi = 0
            var ti = 0
            var star = -1
            var mark = 0
            while (ti < t.length) {
                if (pi < p.length && (p[pi] == '?' || p[pi] == t[ti])) {
                    pi++; ti++
                } else if (pi < p.length && p[pi] == '*') {
                    star = pi; mark = ti; pi++
                } else if (star >= 0) {
                    pi = star + 1; mark++; ti = mark
                } else {
                    return false
                }
            }
            while (pi < p.length && p[pi] == '*') pi++
            return pi == p.length
        }
    }
}
