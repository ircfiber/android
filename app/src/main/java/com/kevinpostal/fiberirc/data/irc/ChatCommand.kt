package com.kevinpostal.fiberirc.data.irc

/** The composer and IRC path must agree on aliases, particularly private and destructive commands. */
internal class ChatCommand private constructor(val name: String, val arg: String) {
    val words = arg.split(' ').filter(String::isNotEmpty)
    val first get() = words.firstOrNull().orEmpty()
    val remove get() = first == "-r"
    val targets get() = (if (remove) words.drop(1) else words).distinctBy { it.lowercase() }
    val role get() = roles[name]
    val renameReason get() = if (words.size <= 2) "" else words.subList(2, words.size).joinToString(" ")
    val explicitChannel get() = first.startsWith('#') || first.startsWith('&')
    val mask get() = first.contains('!') && first.contains('@')

    fun problem(client: IrcClient, b: IrcBuffer): String? {
        val usage = syntax[name] ?: return "Unknown command: /$name. See /help. Use /raw only for a trusted IRC line."
        val n = words.size
        val syntaxOk = when (name) {
            "join" -> n in 1..2 && first.none { it in ",:" || it.isISOControl() } && first != "#"
            "cycle" -> n <= if (explicitChannel) 2 else 1
            "whois", "nick", "slap" -> n == 1 && IrcClient.isValidNick(first)
            "query" -> IrcClient.isValidNick(first)
            "msg", "notice" -> n >= 2 && (IrcClient.isValidNick(first) || explicitChannel && ',' !in first)
            "invite" -> n in 1..2 && IrcClient.isValidNick(first)
            "back", "clear", "banlist", "reconnect" -> n == 0
            "close", "delete", "channel", "ignore", "unignore" -> n <= 1
            "op", "deop", "voice", "devoice" -> n in 1..12 && words.all(IrcClient::isValidNick)
            "kick", "kickban" -> IrcClient.isValidNick(first)
            "ban", "unban" -> n == 1 && (IrcClient.isValidNick(first) || mask && first.none { it in ",:" })
            "rename" -> n >= 2 && explicitChannel && words[1].startsWith(first.first()) && words.take(2).none { ',' in it }
            "access", "aop", "avoice", "halfop", "sop" -> (name == "access" && !remove || targets.isNotEmpty()) &&
                targets.all { IrcClient.isValidNick(it) && !it.startsWith('-') }
            "monitor" -> when (first.uppercase()) {
                "+", "-" -> n > 1 && monitorNames().all(IrcClient::isValidNick)
                "C", "L", "S" -> n == 1
                else -> false
            }
            "me", "say", "raw", "setname" -> n > 0
            else -> true
        }
        if (!syntaxOk || arg.any { it == '\u0000' || it == '\r' || it == '\n' }) return "Usage: /$name $usage"
        if (name in local) return null
        if (client.state != IrcState.CONNECTED) return "Not connected. Your draft is still here."
        if (name in channelOnly && !client.activeChannel(b)) return "Join the channel first."
        if (name in moderation) {
            if (b.member(client.nick)?.prefixes?.none { it in "~&@" } != false) return "Channel operator access required."
            val people = when (name) {
                "kick", "kickban" -> listOf(first)
                "unban", "ban" -> if (mask) emptyList() else words
                else -> words
            }
            if (people.any { b.member(it)?.let { member -> client.canModerate(b, member) } != true }) {
                return "Review the current member list and your permissions."
            }
        }
        return when {
            role != null && client.services?.trusted("chanserv") == null -> "Verified ChanServ unavailable."
            name == "setname" && !client.supportsCommand("setname") -> "SETNAME isn't available."
            name == "rename" && !client.canRequestRename(first, words[1], renameReason) ->
                "Check the channel names, reason and your operator access."
            name == "monitor" && client.monitorLimit == null -> "MONITOR isn't available."
            name == "cycle" && !explicitChannel && b.kind != IrcBufferKind.CHANNEL -> "Usage: /cycle #channel [key]"
            name in setOf("say", "me", "slap", "gif") && b.kind == IrcBufferKind.SERVER -> "Choose a chat first."
            name == "slap" && !client.canContact(b, first) -> "Choose a current member."
            else -> null
        }
    }

    fun monitorNames() = words.drop(1).flatMap { it.split(',') }

    companion object {
        private val roles = mapOf("aop" to "op", "avoice" to "voice", "halfop" to "halfop", "sop" to "manager", "access" to "access")
        private val moderation = setOf("kick", "kickban", "ban", "unban", "op", "deop", "voice", "devoice")
        private val channelOnly = moderation + roles.keys + setOf("topic", "banlist")
        private val local = setOf("help", "clear", "close", "delete", "reconnect", "quit", "ignore", "unignore", "highlight", "unhighlight", "paste")
        private val aliases = mapOf(
            "j" to "join", "leave" to "part", "pa" to "part", "p" to "part", "l" to "part", "hop" to "cycle", "rejoin" to "cycle",
            "disconnect" to "quit", "wc" to "close", "a" to "close", "wd" to "delete", "rm" to "delete", "quote" to "raw",
            "wi" to "whois", "bans" to "banlist", "kb" to "kickban", "vop" to "avoice", "hilight" to "highlight",
            "unhilight" to "unhighlight", "dehighlight" to "unhighlight", "dehilight" to "unhighlight",
            "nickserv" to "ns", "chanserv" to "cs", "memoserv" to "ms", "hostserv" to "hs",
        )
        val syntax = mapOf(
            "help" to "[command]", "join" to "#channel [key]", "cycle" to "[#channel] [key]", "part" to "[#channel] [message]",
            "quit" to "[message]", "reconnect" to "", "close" to "[chat]", "delete" to "[chat]", "clear" to "", "list" to "[filter]",
            "msg" to "target text", "query" to "nick [text]", "notice" to "target text", "me" to "action", "say" to "text", "slap" to "nick",
            "nick" to "name", "topic" to "[text]", "invite" to "nick [#channel]", "away" to "[message]", "back" to "", "raw" to "line",
            "whois" to "nick", "monitor" to "+|- nick… or L|S|C", "setname" to "real name", "rename" to "#old #new [reason]",
            "channel" to "[#channel]", "banlist" to "", "kick" to "nick [reason]", "kickban" to "nick [reason]", "ban" to "nick or mask",
            "unban" to "nick or mask", "mode" to "[target] [modes]", "umode" to "[modes]", "gif" to "[search]", "paste" to "[text]",
            "highlight" to "[word]", "unhighlight" to "[word]", "ignore" to "[nick or mask]", "unignore" to "[nick or mask]",
        ) + roles.keys.associateWith { "[-r] nick…" } + listOf("op", "deop", "voice", "devoice").associateWith { "nick [nick…]" } +
            listOf("ns", "cs", "ms", "hs").associateWith { "command [arguments]" }
        fun help(name: String) = buildString {
            append('/').append(name).append(' ').append(syntax.getValue(name))
            aliases.forEach { (alias, target) -> if (name == target) append("  /$alias") }
        }
        fun parse(text: String): ChatCommand? {
            if (!text.startsWith('/') || text.startsWith("//")) return null
            val body = text.substring(1).trimEnd(' ')
            val verb = body.substringBefore(' ')
            val name = verb.lowercase()
            val canonical = aliases[name] ?: name
            if (canonical !in syntax && verb.isNotEmpty() && verb.all { it in 'A'..'Z' || it in 'a'..'z' }) {
                return ChatCommand("raw", body)
            }
            return ChatCommand(canonical, body.substringAfter(' ', "").trim())
        }
    }
}
