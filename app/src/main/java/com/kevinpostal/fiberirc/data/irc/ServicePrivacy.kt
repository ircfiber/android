package com.kevinpostal.fiberirc.data.irc

/** Privacy applies to a service-shaped credential even before approval. This is not bot detection. */
private val privateTargets = setOf("nickserv", "chanserv", "operserv", "memoserv", "botserv", "global", "groupserv")
private val words = Regex("\\s+")
private val privateNickVerbs = setOf("IDENTIFY", "ID", "LOGIN", "REGISTER", "GROUP", "RECOVER", "GHOST", "RELEASE",
    "CONFIRM", "RESETPASS", "REGAIN", "VERIFY", "SETPASS", "TAXONOMY", "DROP", "LOGOUT", "SET", "SASET", "AJOIN")
private val privateMemoVerbs = setOf("SEND", "READ", "RSEND", "SENDALL", "STAFF", "SENDOPS", "SENDGROUP", "CHECK", "CANCEL")
private val privateChannelVerbs = setOf("IDENTIFY", "GETKEY", "ENTRYMSG", "SEEN", "TAXONOMY", "WHY", "SET", "MODE", "REGISTER")

internal fun IrcClient.privateWireTarget(raw: IrcMessage): Boolean =
    (raw.command == "PRIVMSG" || raw.command == "NOTICE" || raw.command == "SQUERY") &&
        raw.params.size >= 2 && raw.params[0].split(',').any { privateService(it, raw.params[1]) != null }

internal fun IrcClient.privateService(target: String, body: String): String? {
    if (target.isEmpty() || target.first() in "#&+!" || body.isBlank()) return null
    val name = target.substringBefore('@')
    val kind = services?.pins?.entries?.firstOrNull { it.value.nick.equals(name, true) }?.key
        ?: name.lowercase().takeIf { it in privateTargets } ?: return null
    if (kind == "groupserv" && services?.trusted(kind) == null) return null
    val verb = IrcFormatting.strip(body).trimStart().trimStart('/').substringBeforeSpace().uppercase()
    val protect = when (kind) {
        "nickserv" -> verb in privateNickVerbs
        "chanserv" -> verb in privateChannelVerbs
        "memoserv" -> verb in privateMemoVerbs
        "operserv" -> verb == "LOGIN" || verb == "IDENTIFY"
        "global" -> verb == "GLOBAL" || verb == "QUEUE"
        "botserv" -> verb == "SAY" || verb == "ACT"
        "groupserv" -> verb == "INFO" || verb == "FLAGS" || verb == "SET"
        else -> false
    }
    return kind.takeIf { protect }
}

private fun String.substringBeforeSpace(): String = words.find(this)?.let { substring(0, it.range.first) } ?: this

internal fun requiresMemoReview(body: String): Boolean {
    val tokens = IrcFormatting.strip(body).trimStart().trimStart('/').split(words, limit = 3)
    return when (tokens.first().uppercase()) {
        "SENDOPS", "SENDGROUP" -> true
        "SEND" -> tokens.getOrNull(1)?.startsWith('!') == true
        else -> false
    }
}
