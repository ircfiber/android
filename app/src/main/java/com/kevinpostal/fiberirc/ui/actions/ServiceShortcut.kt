package com.kevinpostal.fiberirc.ui.actions

import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.ChatCommand
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import kotlinx.serialization.json.*

/** A shortcut can open a read or prepare one review. Never forward unparsed service text. */
internal class ServiceShortcut(
    val section: String,
    val page: ServicePage,
    val channel: IrcBuffer? = null,
    val target: String = "",
    val browseAccess: Boolean = false,
    val review: (suspend (ServiceView) -> Proposal)? = null,
)

internal fun serviceShortcut(command: ChatCommand, client: IrcClient, current: IrcBuffer): ServiceShortcut {
    fun usage(): Nothing = throw ServiceFailure("Use /${command.name} HELP for available service controls. No command was sent.")
    val verb = command.first.uppercase()
    val args = command.words.drop(1)
    val name = args.firstOrNull().orEmpty()
    fun size(range: IntRange) { if (args.size !in range) usage() }
    fun read(section: String, inquiry: Inquiry) = ServiceShortcut(section, ServicePage(inquiry))
    fun prepare(section: String, title: String, change: Change, params: JsonObject = fields()) =
        ServiceShortcut(section, ServicePage(change.basis)) { Proposal(title, change, params) }
    if (verb.isEmpty()) usage()
    val shortcut = when (command.name) {
        "ns" -> when (verb) {
            "INFO", "HELP" -> {
                size(0..1)
                if (name.isNotEmpty() && !IrcClient.isValidNick(name)) usage()
                ServiceShortcut("account", ServicePage(Inquiry.accountInfo, fields("targetNick" to name.ifEmpty { null })), target = name)
            }
            "IDENTIFY", "ID" -> {
                size(1..2)
                val account = if (args.size == 2) name else client.nick
                prepare("account", "Identify $account", Change.accountIdentify, fields("account" to account, "password" to args.last()))
            }
            "REGISTER" -> {
                size(1..2)
                ServiceShortcut("account", ServicePage(Inquiry.accountInfo)) { view ->
                    val policy = view.response.obj("capabilities").obj("accountRegister").obj("registration")
                    val min = (policy["minPasswordBytes"] as? JsonPrimitive)?.intOrNull ?: 1
                    val max = (policy["maxPasswordBytes"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
                    val email = args.getOrNull(1)
                    ensureServices(name.encodeToByteArray().size in min..max && (!policy.flag("emailRequired") || '@' in email.orEmpty()),
                        "Check password length and email requirements in IRC account.")
                    Proposal("Register ${client.nick}", Change.accountRegister, fields("password" to name, "email" to email))
                }
            }
            "CONFIRM" -> {
                size(1..2)
                ServiceShortcut("account", ServicePage(Inquiry.accountInfo)) { view ->
                    val native = view.response.obj("capabilities").obj("accountConfirm").obj("registration").str("protocol") == "native"
                    val account = if (native || view.data.str("provider") == "atheme") name.takeIf { args.size == 2 } ?: client.nick else null
                    ensureServices(account != null || args.size == 1, "Use /ns confirm code.")
                    Proposal("Confirm registration", Change.accountConfirm, fields("account" to account, "code" to args.last()))
                }
            }
            "RECOVER", "GROUP" -> {
                size(1..2)
                if (!IrcClient.isValidNick(name)) usage()
                val recover = verb == "RECOVER"
                prepare("account", "${if (recover) "Recover" else "Group with"} $name",
                    if (recover) Change.accountRecover else Change.accountGroup,
                    fields((if (recover) "nick" else "account") to name, "password" to args.getOrNull(1)))
            }
            "LOGOUT" -> { size(0..0); prepare("account", "Sign out of this connection", Change.accountLogout) }
            "ALIST" -> read("account", Inquiry.accountAlist)
            "GLIST", "GROUPS" -> read("account", Inquiry.accountGroups)
            "AJOIN" -> read("account", Inquiry.accountAjoinList)
            "CERT" -> read("account", Inquiry.accountCertList)
            "SET" -> read("account", Inquiry.accountSettings)
            else -> usage()
        }
        "cs" -> {
            val explicit = name.startsWith('#') || name.startsWith('&')
            val channel = if (explicit) client.buffer(name) ?: usage() else current
            ensureServices(client.activeChannel(channel), "Choose a joined channel first.")
            val room = fields("channel" to channel.name)
            val rest = args.drop(if (explicit) 1 else 0).joinToString(" ")
            val read = when (verb) {
                "INFO", "HELP", "REGISTER", "TOPIC", "SYNC", "UP", "DOWN", "ACCESS" -> Inquiry.channelInfo
                "AKICK" -> Inquiry.channelAkickList
                "MLOCK", "MODE" -> Inquiry.channelModeLockList
                "SET" -> Inquiry.channelOptionList
                "ENTRYMSG" -> Inquiry.channelEntryMessageList
                else -> usage()
            }
            val page = ServicePage(read, room)
            val proposed = when (verb) {
                "REGISTER" -> Proposal("Register ${channel.name}", Change.channelRegister, JsonObject(room + fields("description" to rest.ifEmpty { null })))
                "TOPIC" -> if (rest.isNotEmpty()) Proposal("Save topic", Change.channelTopicSet, JsonObject(room + fields("topic" to rest))) else null
                "SYNC", "UP", "DOWN" -> {
                    if (rest.isNotEmpty()) usage()
                    val change = when (verb) { "SYNC" -> Change.channelSync; "UP" -> Change.channelUp; else -> Change.channelDown }
                    Proposal("$verb · ${channel.name}", change, room)
                }
                else -> null
            }
            when {
                verb == "ACCESS" -> {
                    if (rest.isNotEmpty() && !rest.equals("LIST", true)) usage()
                    ServiceShortcut("channel", page, channel, browseAccess = true)
                }
                proposed == null -> ServiceShortcut("channel", page, channel)
                else -> ServiceShortcut("channel", page, channel) { proposed }
            }
        }
        "hs" -> when (verb) {
            "HELP", "INFO" -> read("host", Inquiry.hostInfo)
            "ON" -> { size(0..0); prepare("host", "Enable hostname", Change.hostOn) }
            "OFF" -> { size(0..0); prepare("host", "Disable hostname", Change.hostOff) }
            "REQUEST" -> { size(1..1); prepare("host", "Request hostname", Change.hostRequest, fields("host" to name)) }
            else -> usage()
        }
        "ms" -> when (verb) {
            "HELP", "LIST", "READ" -> {
                val channel = name.takeIf { it.startsWith('#') || it.startsWith('&') }
                if (channel != null) ensureServices(client.buffer(channel)?.let(client::activeChannel) == true, "Join this channel first.")
                val params = fields("channel" to channel)
                val page = ServicePage(Inquiry.memoList, params)
                if (verb != "READ") ServiceShortcut("memos", page)
                else {
                    size(if (channel == null) 1..1 else 2..2)
                    val number = args.last().toIntOrNull()?.takeIf { it > 0 } ?: usage()
                    ServiceShortcut("memos", page) { view ->
                        ensureServices(view.data.rows("entries").any { it["number"] == JsonPrimitive(number) }, "Memo not found.")
                        Proposal("Read memo $number", Change.memoRead, JsonObject(params + fields("selection" to number.toString())))
                    }
                }
            }
            "SEND" -> {
                if (args.size < 2) usage()
                val room = name.startsWith('#') || name.startsWith('&')
                if (!room && !IrcClient.isValidNick(name)) usage()
                val channel = if (room) client.buffer(name) else null
                ensureServices(!room || channel?.let(client::activeChannel) == true, "Choose a joined channel first.")
                ServiceShortcut("memos", ServicePage(Inquiry.memoList)) { view ->
                    val proof = if (room) null else view.session.read(Inquiry.accountInfo, fields("targetNick" to name))
                    val account = proof?.data?.str("targetAccount") ?: name
                    ensureServices(account.isNotBlank() && proof?.data?.flag("service") != true, "No verified recipient. Use New memo to enter a known account.")
                    Proposal("Send memo to $account", Change.memoSend, fields("recipient" to account,
                        "targetNick" to name.takeUnless { room }, "text" to args.drop(1).joinToString(" ")), check = {
                        if (channel != null) client.activeChannel(channel) && channel.name.equals(name, true)
                        else proof?.current() == true
                    })
                }
            }
            "SENDGROUP", "SENDOPS" -> {
                if (args.size < 2) usage()
                val group = verb == "SENDGROUP"
                val room = if (group) null else client.buffer(name)
                if (group) ensureServices(isServiceGroup(name), "Use a GroupServ group beginning with !.")
                else ensureServices(room != null && client.activeChannel(room), "Choose a joined channel first.")
                ensureServices(client.services?.trusted("memoserv") != null, "Approve MemoServ in Settings → Services first.")
                val read = if (group) Inquiry.groupInfo else Inquiry.memoOpsInfo
                val change = if (group) Change.memoSendGroup else Change.memoSendOps
                val scope = fields((if (group) "group" else "channel") to name)
                val message = args.drop(1).joinToString(" ")
                ensureServices(message.none(Char::isISOControl), "Use a single line without control characters.")
                ServiceShortcut(if (group) "group" else "memos", ServicePage(read, scope), room) { view ->
                    ensureServices(view.allows(change), "Memo delivery to this audience is not authorized.")
                    val destination = if (group) name else "$name operators"
                    Proposal("Send a plaintext memo to $destination", change, JsonObject(scope + fields("text" to message)), check = {
                        group || room != null && room.name.equals(name, true) && client.activeChannel(room)
                    })
                }
            }
            "IGNORE" -> read("memos", Inquiry.memoIgnoreList)
            "SET" -> read("memos", Inquiry.memoSettings)
            else -> usage()
        }
        else -> usage()
    }
    ensureServices(client.services?.trusted(shortcut.page.read.pin) != null, "Approve ${shortcut.page.read.pin} in Services first.")
    return shortcut
}
