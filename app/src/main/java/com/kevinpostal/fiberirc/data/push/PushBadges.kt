package com.kevinpostal.fiberirc.data.push

import com.kevinpostal.fiberirc.ui.shell.BufferKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Background pushes' not-yet-synced counts for one buffer: folded into the hub badges until the gateway recounts. */
data class PendingCounts(val unread: Int, val highlights: Int)

/** Word edges for [mentionsNick] (the account highlight rule's edge class, `HighlightMatcher.EDGE`). */
private const val MENTION_EDGE = "[A-Za-z0-9_\\[\\]{}]"

/** Whether [text] names [nick] at a word edge, case-insensitively (the session's `isHighlight` nick rule). */
internal fun mentionsNick(text: String, nick: String): Boolean {
    if (nick.isEmpty()) return false
    return Regex("(?i)(?<!$MENTION_EDGE)${Regex.escape(nick)}(?!$MENTION_EDGE)").containsMatchIn(text)
}

/**
 * Whether [PushPayload] counts as a mention for hub badges: an invite, or a channel message naming our nick.
 * The payload carries no notify class, so this is an approximation the gateway recount corrects once the
 * line arrives (a plain channel push — possibly a notify-all message — counts unread only).
 */
internal fun PushPayload.isMentionLike(): Boolean = when {
    silent -> false
    category == PushPayload.CATEGORY_CHANNEL_INVITE -> true
    !isChannel || ownNick.isEmpty() -> false
    else -> mentionsNick(messageText, ownNick)
}

/**
 * Per-server unread counts from pushes (the hub badges' bridge across a background delivery): every posted,
 * non-silent push counts unread for its buffer, plus a highlight when it is mention-like. The gateway recount
 * supersedes these within seconds of the foreground sync, so inference errors are transient by construction.
 *
 * Only background pushes are noted (the caller guards on the app's foreground state): foreground lines count
 * through the live buffers, and noting them here too would double-badge until the buffer is shown.
 */
class PushBadges {
    private val _pending = MutableStateFlow(emptyMap<BufferKey, PendingCounts>())

    /** The noted counts, keyed by network with a lower-cased buffer (matches [BufferKey.matches]). */
    val pending: StateFlow<Map<BufferKey, PendingCounts>> = _pending.asStateFlow()

    /** Notes [p] unless it is silent (a suppressed shown-buffer push never reaches here). */
    fun note(p: PushPayload) {
        if (p.silent) return
        val key = BufferKey(p.networkId, p.buffer.lowercase())
        val cur = _pending.value[key] ?: PendingCounts(0, 0)
        val bump = if (p.isMentionLike()) PendingCounts(1, 1) else PendingCounts(1, 0)
        _pending.value = _pending.value + (key to PendingCounts(cur.unread + bump.unread, cur.highlights + bump.highlights))
    }

    /** The buffer is on screen (read): its noted counts no longer badge. */
    fun shown(key: BufferKey) {
        if (_pending.value.keys.none { key.matches(it) }) return
        _pending.value = _pending.value.filterKeys { !key.matches(it) }
    }

    /** The foreground sync recounts every buffer from the gateway: noted counts are spent. */
    fun clear() {
        _pending.value = emptyMap()
    }
}
