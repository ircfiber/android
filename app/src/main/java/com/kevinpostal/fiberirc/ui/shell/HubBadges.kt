package com.kevinpostal.fiberirc.ui.shell

import com.kevinpostal.fiberirc.data.push.PendingCounts

/**
 * One buffer as the hub badges see it (ports `Buffer`'s unseen fields in `hubCounts.ts`, via iOS
 * `HubBadge.Buffer`).
 */
data class HubBuffer(
    val isServer: Boolean,
    val isQuery: Boolean,
    val unread: Int,
    val highlights: Int,
    /**
     * Web `showsUnreadCount` (the show-unread pref is on and the buffer is not muted). Mute needs no separate
     * badge check: clients never count highlights in muted buffers, and callers fold mute into this flag.
     */
    val showsUnread: Boolean,
    val archived: Boolean,
)

/**
 * A live hub flag with its routing key and mute state, for folding background-push counts in. Mute rides
 * along because the [HubBuffer.showsUnread] fold already lost whether it was the pref or the mute that hid
 * the unread count (muted buffers drop noted highlights too).
 */
data class KeyedHubBuffer(val key: BufferKey, val buffer: HubBuffer, val muted: Boolean)

/**
 * The hub's badge roll-ups, mirroring the web client's `hubCounts.ts` (`networkBadge`, `dmBadge`,
 * `activityBadge`) via the iOS `HubBadge` port: mentions outrank unreads (a highlights sum wins over an
 * unseen-count sum), the server buffer never counts, archived rows stay out of the DM/Activity feeds, and the
 * display caps at 99+.
 */
object HubBadges {

    /**
     * One buffer's badge (ports `bufferBadge`): its highlights, else its unseen count when it shows unread
     * counts. The server buffer is not a conversation.
     */
    fun bufferBadge(unread: Int, highlights: Int, showsUnread: Boolean, isServer: Boolean = false): Int {
        if (isServer) return 0
        if (highlights > 0) return highlights
        return if (showsUnread) unread else 0
    }

    /**
     * A network tile's badge (ports `networkBadge`): the highlights sum while any buffer is both unread and
     * mentioning, else the unseen-count sum over buffers that show unread counts (mute folded into
     * [HubBuffer.showsUnread] by the caller).
     */
    fun networkBadge(buffers: List<HubBuffer>): Int {
        var highlights = 0
        for (b in buffers) {
            if (b.isServer) continue
            if (b.unread > 0) highlights += b.highlights
        }
        if (highlights > 0) return highlights
        var count = 0
        for (b in buffers) {
            if (b.isServer || !b.showsUnread) continue
            count += b.unread
        }
        return count
    }

    /** The DMs tab badge (ports `dmBadge`): every visible conversation's badge. */
    fun dmBadge(buffers: List<HubBuffer>): Int =
        buffers.filter { it.isQuery && !it.archived }.sumOf {
            bufferBadge(it.unread, it.highlights, it.showsUnread)
        }

    /**
     * The Activity tab badge (ports `activityBadge` via `scanUnread`): channel mentions plus every visible
     * conversation's badge (plain channel unreads are not activity; archived rows stay quiet).
     */
    fun activityBadge(buffers: List<HubBuffer>): Int {
        var count = 0
        for (b in buffers) {
            if (b.archived || b.isServer) continue
            val mention = !b.isQuery && b.highlights > 0
            if (!mention && !b.isQuery) continue
            count += bufferBadge(b.unread, b.highlights, b.showsUnread)
        }
        return count
    }

    /** What a badge shows: nothing when empty, capped at 99+ (the pitch tiles cap the same way). */
    fun format(count: Int): String? = if (count <= 0) null else if (count > 99) "99+" else count.toString()

    /**
     * Folds background-push counts ([pending]) into live [base] flags for the roll-ups above: a noted buffer
     * with a live row adds to it (muted and server rows stay quiet, as live), while a noted buffer with no
     * live row yet (a new conversation before the sync lands) joins as a visible conversation. Muted notes
     * are dropped, never synthesized. The gateway recount replaces all of this on the next sync.
     */
    fun withPending(base: List<KeyedHubBuffer>, pending: Map<BufferKey, PendingCounts>): List<HubBuffer> {
        if (pending.isEmpty()) return base.map { it.buffer }
        val used = HashSet<BufferKey>()
        val out = base.map { (key, flag, muted) ->
            val p = pending.entries.firstOrNull { it.key.matches(key) }
            if (p == null || muted || flag.isServer) flag
            else {
                used += p.key
                flag.copy(unread = flag.unread + p.value.unread, highlights = flag.highlights + p.value.highlights)
            }
        }
        // Muted and server notes never synthesize rows either.
        val liveMutedOrServer = { key: BufferKey ->
            base.any { (k, flag, muted) -> muted && key.matches(k) || flag.isServer && key.matches(k) }
        }
        return out + pending.filterKeys { it !in used && !liveMutedOrServer(it) }.map { (key, p) ->
            HubBuffer(
                isServer = false,
                isQuery = !key.buffer.startsWith("#") && !key.buffer.startsWith("&"),
                unread = p.unread,
                highlights = p.highlights,
                // The show-unread pref is unknown off-sync; the recount honors it within seconds.
                showsUnread = true,
                archived = false,
            )
        }
    }
}
