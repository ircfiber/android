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
     * The People tab badge (web `hubCounts.ts` parity): the DM badge plus unseen missed incoming calls.
     */
    fun peopleBadge(buffers: List<HubBuffer>, unseenMissedCalls: Int): Int =
        dmBadge(buffers) + unseenMissedCalls

    /**
     * The Activity tab badge (ports `activityBadge`): channel mentions only, for non-muted buffers. Mute
     * rides on [KeyedHubBuffer.muted] (muted buffers never count highlights), not on `showsUnread` (the
     * show-unread pref can hide plain unreads while mentions still badge, as on the web).
     */
    fun activityBadge(flags: List<KeyedHubBuffer>): Int {
        var count = 0
        for ((_, buffer, muted) in flags) {
            if (buffer.archived || buffer.isServer || buffer.isQuery || muted) continue
            if (buffer.highlights > 0) count += buffer.highlights
        }
        return count
    }

    /** What a badge shows: nothing when empty, capped at 99+ (the pitch tiles cap the same way). */
    fun format(count: Int): String? = if (count <= 0) null else if (count > 99) "99+" else count.toString()

    /**
     * Folds background-push counts ([pending]) into live [base] flags for the roll-ups above: a noted buffer
     * with a live row adds to it (muted and server rows stay quiet, as live), while a noted buffer with no
     * live row yet (a new channel mention before the sync lands) joins when it carries highlights. Query
     * notes are dropped (DMs badge from the live conversation once the sync lands) and muted notes never
     * synthesize. The gateway recount replaces all of this on the next sync.
     */
    fun withPending(base: List<KeyedHubBuffer>, pending: Map<BufferKey, PendingCounts>): List<KeyedHubBuffer> {
        if (pending.isEmpty()) return base
        val mentions = pending.filter { (key, p) ->
            !key.buffer.startsWith("#") && !key.buffer.startsWith("&") || p.highlights <= 0
        }.keys.let { pending - it }
        if (mentions.isEmpty()) return base
        val used = HashSet<BufferKey>()
        val out = base.map { (key, flag, muted) ->
            val p = mentions.entries.firstOrNull { it.key.matches(key) }
            if (p == null || muted || flag.isServer) KeyedHubBuffer(key, flag, muted)
            else {
                used += p.key
                KeyedHubBuffer(key, flag.copy(unread = flag.unread + p.value.unread, highlights = flag.highlights + p.value.highlights), muted)
            }
        }
        // Muted and server notes never synthesize rows either.
        val liveMutedOrServer = { key: BufferKey ->
            base.any { (k, flag, muted) -> muted && key.matches(k) || flag.isServer && key.matches(k) }
        }
        return out + mentions.filterKeys { it !in used && !liveMutedOrServer(it) }.map { (key, p) ->
            KeyedHubBuffer(
                key,
                HubBuffer(
                    isServer = false,
                    isQuery = false,
                    unread = p.unread,
                    highlights = p.highlights,
                    // The show-unread pref is unknown off-sync; the recount honors it within seconds.
                    showsUnread = true,
                    archived = false,
                ),
                false,
            )
        }
    }
}
