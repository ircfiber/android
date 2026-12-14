package com.kevinpostal.fiberirc.data.activity

import android.content.Context
import android.content.SharedPreferences
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.mentions
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One remembered mention: a highlight in a channel (server-time ms), read or not. */
@Serializable
data class MentionRecord(
    val networkId: String,
    val buffer: String,
    val t: Long,
    val msgid: String? = null,
    val nick: String,
    val text: String,
)

/** Storage for one account's mentions (production: `SharedPreferences`, tests: in-memory). */
interface MentionStorage {
    fun load(): List<MentionRecord>
    fun save(records: List<MentionRecord>)
    fun clear()
}

class PrefsMentionStorage(context: Context, accountId: String) : MentionStorage {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("activity_mentions_$accountId", 0)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): List<MentionRecord> {
        val raw = prefs.getString("history", null) ?: return emptyList()
        return runCatching {
            json.decodeFromJsonElement(ListSerializer(MentionRecord.serializer()), json.parseToJsonElement(raw))
        }.getOrDefault(emptyList())
    }

    override fun save(records: List<MentionRecord>) {
        prefs.edit().putString(
            "history",
            json.encodeToString(ListSerializer(MentionRecord.serializer()), records),
        ).apply()
    }

    override fun clear() {
        prefs.edit().remove("history").apply()
    }
}

/**
 * 30-day on-device mention history for one account (cap 500, dedupe `networkId:buffer:t`). Records when a
 * line is appended to a channel buffer that is not own, not from an ignored nick, and a highlight.
 * Clear the store on sign-out.
 */
class MentionHistory(
    private val storage: MentionStorage,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val MAX_RECORDS = 500
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }

    /** Like the chat: someone else's line naming our nick or a highlight word. */
    var isHighlight: (com.kevinpostal.fiberirc.data.irc.IrcLine, String) -> Boolean =
        { line, nick -> line.mentions(nick) }
    var isIgnored: (String) -> Boolean = { false }

    private var records: ArrayList<MentionRecord> = ArrayList(storage.load())
    private val listeners = HashMap<IrcClient, IrcClientListener>()

    val all: List<MentionRecord> get() = records.toList()

    fun observe(client: IrcClient) {
        if (listeners.containsKey(client)) return
        val listener = object : IrcClientListener {
            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                maybeRecord(client, buffer, line)
            }
        }
        listeners[client] = listener
        client.addObserver(listener)
    }

    fun unobserve(client: IrcClient) {
        listeners.remove(client)?.let { client.removeObserver(it) }
    }

    fun clear() {
        for ((client, listener) in listeners) client.removeObserver(listener)
        listeners.clear()
        records.clear()
        storage.clear()
    }

    private fun maybeRecord(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
        if (buffer.kind != IrcBufferKind.CHANNEL) return
        val sender = line.sender ?: return
        if (sender.equals(client.nick, ignoreCase = true)) return
        if (isIgnored(sender)) return
        if (line.kind != com.kevinpostal.fiberirc.data.irc.IrcLineKind.MESSAGE &&
            line.kind != com.kevinpostal.fiberirc.data.irc.IrcLineKind.ACTION &&
            line.kind != com.kevinpostal.fiberirc.data.irc.IrcLineKind.NOTICE
        ) return
        if (!isHighlight(line, client.nick)) return
        record(
            MentionRecord(
                networkId = client.settings.networkId,
                buffer = buffer.name,
                t = line.time.toEpochMilli(),
                msgid = line.msgid,
                nick = sender,
                text = line.text,
            ),
        )
    }

    fun record(entry: MentionRecord) {
        val cutoff = clock() - RETENTION_MS
        records.removeAll { it.networkId == entry.networkId && it.buffer == entry.buffer && it.t == entry.t }
        records.add(entry)
        records.removeAll { it.t < cutoff }
        records.sortByDescending { it.t }
        while (records.size > MAX_RECORDS) records.removeAt(records.size - 1)
        storage.save(records)
    }
}
