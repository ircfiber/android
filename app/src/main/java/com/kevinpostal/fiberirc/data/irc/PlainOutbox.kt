package com.kevinpostal.fiberirc.data.irc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Pending plaintext never survives this client. Only a write known not to have happened is retryable. */
internal class PlainOutbox(
    private val client: IrcClient,
    private val scope: CoroutineScope,
    private val insert: (IrcLine, IrcBuffer) -> Unit,
    private val changed: (IrcBuffer) -> Unit,
    private val transmit: (String) -> Boolean,
) {
    private class Pending(val buffer: IrcBuffer, val row: IrcLine, val identity: String) {
        var expiry: Job? = null
    }
    private val queued = LinkedHashMap<String, Pending>()
    private val sent = LinkedHashMap<String, Pending>()
    private val joinedBeforeDrop = mutableSetOf<IrcBuffer>()
    private var drain: Job? = null
    val full get() = queued.size >= 500

    private fun safe(b: IrcBuffer) = client.buffer(b.name) === b && b.kind != IrcBufferKind.SERVER &&
        !client.serviceIdentity(b.name, "") && client.lockDecision(b.name) == IrcLockDecision.OFF

    fun enqueue(b: IrcBuffer, text: String): Boolean {
        if (!client.settings.viaBouncer || b !in joinedBeforeDrop || full || !safe(b) ||
            client.privateService(b.name, text) != null || !DraftActions.recallable(text) || text.encodeToByteArray().size > 400) return false
        val pending = Pending(b, IrcLine(java.time.Instant.now(), client.nick, text, IrcLineKind.MESSAGE,
            send = IrcSendState.Sending), client.nick)
        val id = pending.row.id
        queued[id] = pending
        insert(pending.row, b)
        pending.expiry = scope.launch {
            delay(60_000)
            queued.remove(id)?.let { settle(it, IrcSendState.Failed("Offline for more than one minute")) }
        }
        return true
    }

    fun disconnected(automatic: Boolean) {
        val interrupted = drain?.isActive == true
        drain?.cancel()
        drain = null
        if (automatic) joinedBeforeDrop += client.buffers.filter { it.kind == IrcBufferKind.CHANNEL && it.joined }
        else joinedBeforeDrop.clear()
        if (!automatic || interrupted) {
            for (pending in queued.values) settle(pending, IrcSendState.Failed("Disconnected"))
            queued.clear()
        }
        for (pending in sent.values) settle(pending, IrcSendState.Uncertain("Disconnected before confirmation"))
        sent.clear()
    }

    fun attached() {
        joinedBeforeDrop.clear()
        if (queued.isEmpty() || drain?.isActive == true) return
        // The one-minute limit applies to time offline, not pacing after a successful attach.
        queued.values.forEach { it.expiry?.cancel() }
        drain = scope.launch {
            while (queued.isNotEmpty() && client.state == IrcState.CONNECTED) {
                val item = queued.entries.first()
                val pending = item.value
                queued.remove(item.key)
                val b = pending.buffer
                if (b.line(pending.row.id)?.send != IrcSendState.Sending) continue
                if (pending.identity != client.nick || !client.activeChannel(b) || !safe(b)) {
                    settle(pending, IrcSendState.Failed("Check your identity, channel membership and lock"))
                } else {
                    b.removeLine(pending.row.id)
                    changed(b)
                    client.sendMessage(pending.row.text, b, action = false)
                    if (queued.isNotEmpty()) delay(250)
                }
            }
        }
    }

    fun held(row: IrcLine) = row.id in queued

    fun discard(b: IrcBuffer, row: IrcLine): Boolean {
        val latest = b.line(row.id) ?: return false
        if (latest.send == null || latest.e2e != null) return false
        if (latest.send == IrcSendState.Sending && !held(latest)) return false
        queued.remove(row.id)?.expiry?.cancel()
        b.removeLine(row.id)
        changed(b)
        return true
    }

    fun retry(b: IrcBuffer, row: IrcLine): Boolean {
        val latest = b.line(row.id) ?: return false
        if (latest.e2e != null || latest.send !is IrcSendState.Failed || client.state != IrcState.CONNECTED || !safe(b) ||
            latest.sender != client.nick || b.kind == IrcBufferKind.CHANNEL && !client.activeChannel(b) ||
            client.settings.viaBouncer && !client.upstreamConnected) return false
        b.removeLine(latest.id)
        changed(b)
        client.sendMessage(latest.text, b, latest.kind == IrcLineKind.ACTION)
        return true
    }

    /** True when the ordinary local echo should be skipped. */
    fun write(b: IrcBuffer, row: IrcLine, tags: MutableMap<String, String>, text: String): Boolean {
        val labelled = "labeled-response" in client.capsAcked && "echo-message" in client.capsAcked &&
            "message-tags" in client.capsAcked
        if (labelled && sent.size >= 500) {
            insert(row.copy(send = IrcSendState.Failed("Too many unconfirmed messages")), b)
            return true
        }
        val label = if (labelled) UUID.randomUUID().toString() else null
        if (label != null) tags["label"] = label
        val wire = IrcMessage.line(tags, "PRIVMSG", listOf(b.name, text))
        if (!transmit(wire)) {
            insert(row.copy(send = IrcSendState.Failed("Connection refused the message")), b)
            return true
        }
        if (label == null) return false
        val pending = Pending(b, row.copy(send = IrcSendState.Sending), client.nick)
        sent[label] = pending
        insert(pending.row, b)
        pending.expiry = scope.launch {
            delay(30_000)
            sent.remove(label)?.let { settle(it, IrcSendState.Uncertain("No server confirmation")) }
        }
        return true
    }

    fun receive(message: IrcMessage, eid: Long?): Boolean {
        val label = message.tags["label"] ?: return false
        val pending = sent[label] ?: return false
        val b = pending.buffer
        val cmd = message.command
        if (cmd == "FAIL" || (cmd.toIntOrNull() ?: 0) in 400..599) {
            sent.remove(label)
            settle(pending, IrcSendState.Failed("Server refused the message ($cmd)"))
            return true
        }
        if (cmd != "PRIVMSG" || !message.nick.equals(pending.identity, true) ||
            !message.params.firstOrNull().equals(b.name, true) || message.params.size < 2) return false
        sent.remove(label)
        pending.expiry?.cancel()
        val row = pending.row
        val msgid = message.tags["msgid"]
        if (msgid != null && b.lineByMsgid(msgid) != null || eid != null && b.containsEvent(eid, message.time)) b.removeLine(row.id)
        else if (b.updateLine(row.id) { it.copy(send = null, time = message.time, msgid = msgid, eid = eid,
                text = message.ctcpActionText ?: message.params[1], senderAccount = message.tags["account"]) } == null) return false
        changed(b)
        return true
    }

    private fun settle(pending: Pending, result: IrcSendState) {
        pending.expiry?.cancel()
        pending.buffer.updateLine(pending.row.id) { it.copy(send = result) }
        changed(pending.buffer)
    }
}
