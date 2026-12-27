package com.kevinpostal.fiberirc.ui.shell

import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.data.calls.callLabel
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.people.ContactRef
import com.kevinpostal.fiberirc.data.prefs.BlockListStore
import java.time.Instant

internal class LinkedTimeline(val lines: List<IrcLine>, val sources: Map<String, ShownBuffer>)

/** Only the selected route is read or paged. Never dispatch a sibling's msgid to the selected network. */
internal fun linkedTimeline(controller: ShellController, selected: ShownBuffer, linked: List<ContactRef>, calls: List<CallView>, block: BlockListStore): LinkedTimeline? {
    val sources = HashMap<String, ShownBuffer>()
    val other = ArrayList<IrcLine>()
    for (member in linked) {
        val cl = controller.manager.client(member.networkId) ?: continue
        if (block.isBlocked(member.nick)) continue
        val b = cl.buffer(member.nick)
        if (b != null && selected.buffer !== b && b.kind == IrcBufferKind.QUERY && !controller.hidden(cl, b)) {
            val source = ShownBuffer(cl, b, null)
            for (line in b.lines) {
                sources[line.id] = source
                other.add(line.copy(sender = line.sender?.let { "$it · ${cl.settings.networkName}" },
                    msgid = null, replyTo = null))
            }
        }
        for (call in calls) if (call.networkId == member.networkId && call.nick.equals(member.nick, true)) {
            other.add(IrcLine(Instant.ofEpochMilli(call.createdAt), null,
                "${callLabel(call, member.nick).text} · ${cl.settings.networkName}", IrcLineKind.EVENT, id = "call:${call.id}"))
        }
    }
    if (other.isEmpty()) return null
    other.addAll(selected.buffer.lines)
    other.sortBy { it.time }
    return LinkedTimeline(other, sources)
}
