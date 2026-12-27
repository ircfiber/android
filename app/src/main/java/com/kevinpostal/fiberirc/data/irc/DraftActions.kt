package com.kevinpostal.fiberirc.data.irc

/** Draft-only actions. Never feed the selected row back through the command dispatcher. */
object DraftActions {
    private val spaces = Regex("[\\s\\p{Z}\\p{Cc}]+")
    private val newline = Regex("\\r\\n?|[\\n\\u000b\\u000c\\u0085\\u2028\\u2029]")
    private val sensitive = Regex("(?i)(^|\\s)(?:/?(?:ns|cs|hs|ms|nickserv|chanserv|hostserv|memoserv|operserv|pass|identify|register|recover|password|auth|login|sasl)|!?MLS1:|!?PGP1:)(?:\\s|$|:)")

    internal fun recallable(text: String) = text.isNotBlank() && text.length <= 4096 &&
        !text.trimStart().startsWith('/') && !sensitive.containsMatchIn(text) && !newline.containsMatchIn(text)

    fun quote(line: IrcLine, draft: String, editing: Boolean): String? {
        if (editing || draft.lineSequence().any { it.trimStart().startsWith('/') } || sensitive.containsMatchIn(draft)) return null
        val nick = line.sender ?: return null
        if (line.redacted || line.text.isBlank() || line.send != null || line.kind == IrcLineKind.EVENT) return null
        return "> $nick: " + line.text.replace(newline, "\n> ") + "\n" + draft
    }

    fun privateReply(client: IrcClient, channel: IrcBuffer, opened: IrcLine): Pair<String, String>? {
        if (!client.activeChannel(channel) || opened.msgid.isNullOrBlank()) return null
        val row = channel.lineByMsgid(opened.msgid) ?: return null
        val nick = row.sender ?: return null
        if (nick != opened.sender || nick.equals(client.nick, true) || nick.isBlank() || nick.any { it.isWhitespace() || it in ",:!@#&*?" }) return null
        if (!row.originalTarget.equals(channel.name, true) || row.redacted || row.e2e != null || row.send != null) return null
        if (row.kind != IrcLineKind.MESSAGE && row.kind != IrcLineKind.ACTION) return null
        val member = channel.member(nick) ?: return null
        if (client.serviceIdentity(nick, member.host) || client.ignored(nick, row.senderMask)) return null
        val account = row.senderAccount?.takeUnless { it.isEmpty() || it == "*" }
        if (account != null) {
            if (!account.equals(member.account, true)) return null
        } else if (member.user.isEmpty() || member.host.isEmpty() || !row.senderMask.equals("${member.user}@${member.host}", true)) return null
        val draft = privateText(nick, row.text, row.kind == IrcLineKind.ACTION) ?: return null
        return nick to draft
    }

    internal fun privateText(nick: String, text: String, action: Boolean): String? {
        if (text.any { it == '\u0003' || it == '\u0004' || it == '\u001b' || it == '\u0001' }) return null
        val plain = IrcFormatting.strip(text).replace(spaces, " ").trim()
        if (plain.isEmpty() || sensitive.containsMatchIn(plain) || plain.startsWith("!MLS1:") || plain.startsWith("!PGP1:")) return null
        val short = if (plain.length <= 240) plain else plain.take(240).dropLastWhile { it.isHighSurrogate() }.trimEnd() + "…"
        return (if (action) "* $nick" else "<$nick>") + " $short — "
    }
}
