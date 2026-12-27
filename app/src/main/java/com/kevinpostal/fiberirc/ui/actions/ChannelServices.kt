package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

@Composable internal fun Panel.ChannelPages(buffer: IrcBuffer?) {
    val room = fields("channel" to channel)
    if (buffer == null) Text("Channel Central · $channel")
    when (view.inquiry) {
        Inquiry.channelInfo -> {
            if (data.flag("registered")) {
                Text("Founder: ${data.str("founder")} · ${data.str("description")}")
                if (buffer != null) ServiceButton("Saved access") { open(buffer, "access") }
                else ServiceButton("Saved access") { openRecordedAccess(channel) }
                link("Auto-kick", Inquiry.channelAkickList, room)
                link("Mode locks", Inquiry.channelModeLockList, room)
                link("Settings", Inquiry.channelOptionList, room)
                link("Entry messages", Inquiry.channelEntryMessageList, room)
                link("Channel bot", Inquiry.botInfo, room)
                if (data.str("provider") == "atheme") {
                    action("Recover control of $channel", Change.channelRecover)
                    if (client.services?.trusted("memoserv") != null)
                        link("Write a memo to operators…", Inquiry.memoOpsInfo, room)
                    else Text("Approve MemoServ to send a memo to operators.")
                } else if (buffer != null) ServiceButton("Write a memo…") { open(buffer, "channelMemo") }
                val topic = serviceInput("Saved topic", data.str("topic"))
                action("Save topic", Change.channelTopicSet, fields("topic" to topic), topic != data.str("topic"))
                for ((key, change) in mapOf("keepTopic" to Change.channelKeepTopic, "topicLocked" to Change.channelTopicLock)) {
                    if (key in data) action("${if (data.flag(key)) "Disable" else "Enable"} $key", change, fields("enabled" to !data.flag(key)))
                }
                action("Apply saved roles", Change.channelSync)
                if (data.str("founder").equals(actor, true)) {
                    val other = serviceInput("Copy to channel")
                    if (other.startsWith('#') && !other.equals(channel, true)) for (part in listOf("access", "akick", "levels")) {
                        link("Preview copy: $part", Inquiry.channelClonePreview,
                            fields("channel" to channel, "targetChannel" to other, "section" to part))
                    }
                }
            } else {
                Text("Not registered. Live topic and modes remain available in Channel Info.")
                val description = if (data.str("provider") != "atheme") serviceInput("Description (optional)") else ""
                action("Register channel", Change.channelRegister, fields("description" to description.ifBlank { null }))
            }
        }
        Inquiry.channelClonePreview -> {
            val other = data.str("targetChannel")
            Text("Copy ${data.str("section")} from $channel to $other. This changes the destination's saved settings.")
            action("Copy to $other", Change.channelClone, enabled = serviceInput("Type $other to confirm") == other)
        }
        Inquiry.channelOptionList -> for ((key, value) in data.obj("options")) {
            val native = data.str("provider") == "atheme"
            val options = when {
                key in listOf("restricted", "secureOps", "privateChannel") -> listOf("on", "off")
                native && key in listOf("guard", "pubAcl") -> listOf("on", "off")
                native && key == "verbose" -> listOf("on", "ops", "off")
                native && key == "antiflood" -> listOf("quiet", "kickBan", "off")
                !native && key == "signKick" -> listOf("on", "off", "level")
                !native && key in listOf("peace", "persist") -> listOf("on", "off")
                else -> continue
            }
            val label = when (key) {
                "secureOps" -> if (native) "Secure" else "Secure ops"
                "pubAcl" -> "Public access list"
                "privateChannel" -> "Private channel"
                "antiflood" -> "Flood protection"
                else -> key
            }
            Text("$label: ${data.obj("options").str(key)}")
            for (option in options) {
                if (value != JsonPrimitive(option)) action("Set $label $option", Change.channelOptionSet, fields("option" to key, "value" to option))
            }
        }
        Inquiry.channelEntryMessageList -> {
            for (item in data.rows("messages")) {
                Text(item.str("text")); action("Remove message ${item["number"]}", Change.channelEntryMessageRemove, fields("number" to item["number"]))
            }
            val text = serviceInput("Greeting")
            action("Add entry message", Change.channelEntryMessageAdd, fields("text" to text), text.isNotBlank())
        }
        Inquiry.channelAkickList -> {
            Text("Persistent exclusions are separate from live bans.")
            for (entry in data.rows("entries")) {
                Text("${entry.str("mask")} · ${entry.str("reason")}")
                action("Remove ${entry.str("mask")}", Change.channelAkickRemove, fields("entry" to entry.str("mask")))
            }
            val mask = serviceInput("Mask")
            val reason = serviceInput("Reason (optional)")
            action("Add auto-kick", Change.channelAkickAdd, fields("mask" to mask, "reason" to reason), mask.isNotBlank())
        }
        Inquiry.channelModeLockList -> {
            var reveal by remember { mutableStateOf(false) }
            ServiceButton(if (reveal) "Hide parameters" else "Show parameters") { reveal = !reveal }
            for (entry in data.rows("locks")) {
                val mode = (if (entry.flag("adding")) "+" else "-") + entry.str("mode")
                Text("$mode ${if (entry.flag("sensitive") && !reveal) "hidden" else entry.str("parameter")}")
                val types = client.isupport["CHANMODES"]?.split(',').orEmpty()
                val type = types.indexOfFirst { entry.str("mode") in it }
                val mask = entry.str("parameter").takeUnless { entry.flag("sensitive") }.orEmpty()
                if (type > 0 || type == 0 && mask.isNotEmpty()) action("Remove $mode lock", Change.channelModeLockChange,
                    fields("change" to "remove", "modes" to if (type == 0) "$mode $mask" else mode))
            }
            val modes = serviceInput("Keep on/off (+nt-i)", secret = !reveal)
            for (change in listOf("add", "set", "remove")) action(if (change == "set") "Replace locks" else "$change locks",
                Change.channelModeLockChange, fields("change" to change, "modes" to modes), modes.isNotBlank())
        }
        Inquiry.botInfo -> {
            var bots by remember { mutableStateOf(emptyList<JsonObject>()) }
            var failure by remember { mutableStateOf("") }
            LaunchedEffect(view) {
                try { bots = view.session.read(Inquiry.botList).data.rows("entries") }
                catch (e: ServiceFailure) { failure = e.message.orEmpty() }
            }
            if (failure.isNotEmpty()) Text(failure)
            val main = data.str("assignedBot")
            Text("Main bot: ${main.ifEmpty { "none" }}")
            val present = data.rows("otherBots").associate { it.str("nick") to it.str("presence") }
            for (bot in bots) {
                val nick = bot.str("nick")
                val p = fields("bot" to nick)
                Text("$nick · ${bot.str("description")} ${present[nick].orEmpty()}")
                if (nick != main) action("Assign $nick", Change.botAssign, p)
                if (nick !in present || present[nick] in listOf("kicked", "absent")) action("Add or bring back $nick", Change.botAdd, p)
                if (nick in present) {
                    action("Make $nick main", Change.botMain, p); action("Remove $nick", Change.botRemove, p)
                }
            }
            if (main.isNotBlank()) action("Unassign $main", Change.botUnassign)
            for ((key, change) in mapOf("greet" to Change.botGreet, "fantasy" to Change.botFantasy)) if (key in data)
                action("${if (data.flag(key)) "Disable" else "Enable"} $key", change, fields("enabled" to !data.flag(key)))
            val text = serviceInput("Speak as bot")
            action("Say", Change.botSay, fields("text" to text), text.isNotBlank())
            action("Act", Change.botAct, fields("text" to text), text.isNotBlank())
            if (data.flag("registered") && "relay" in data) link("Signal / Discord relay", Inquiry.relayStatus, room)
        }
        Inquiry.relayStatus -> {
            val state = data.str("state")
            val network = data.str("network")
            Text("$network · $state · ${data.str("room")} · ${data.str("direction")}")
            Text("${data.str("contact")} ${data.str("problem")} ${data.str("pairedBy")} ${data.str("approvedHere")} ${data.str("approvedThere")}")
            val uri = LocalUriHandler.current
            val url = data.str("inviteLink")
            if (url.startsWith("https://discord.com/")) ServiceButton("Add to Discord") { uri.openUri(url) }
            if (state == "code") {
                val clipboard = LocalClipboardManager.current
                var seconds by remember { mutableIntStateOf((data["codeSeconds"] as? JsonPrimitive)?.intOrNull ?: 0) }
                LaunchedEffect(view) { while (seconds > 0) { delay(1000); seconds-- } }
                if (seconds > 0 && data.str("code").isNotEmpty()) {
                    val command = (if (network == "signal") "/pair " else "") + data.str("code")
                    Text("$command · $seconds seconds")
                    ServiceButton("Copy pairing code") { clipboard.setText(AnnotatedString(command)) }
                } else Text("Code expired. Renew to continue.")
            }
            for (direction in if (data.flag("replies")) listOf("in", "both") else listOf("in")) {
                val label = if (direction == "in") "inbound only" else "both directions"
                if (state in listOf("code", "unlinked")) action(if (state == "code") "Renew · $label" else "Pair · $label",
                    Change.relayPair, fields("direction" to direction))
                else if (direction != data.str("direction")) action("Change to $label", Change.relayDirection, fields("direction" to direction))
            }
            if (state == "approval") action("Approve here · confirm in the other room too", Change.relayApprove)
            if (state == "on") action("Pause", Change.relayPause)
            if (state == "paused") action("Resume", Change.relayResume)
            if (state != "unlinked") action(if (state in listOf("approval", "code")) "Cancel pairing" else "Disconnect relay", Change.relayDisconnect)
        }
        else -> Unit
    }
}

@Composable internal fun StaffLinks(go: (Inquiry) -> Unit) {
    for ((label, read) in mapOf("Status" to Inquiry.operStats, "Restrictions" to Inquiry.akillList,
        "Hostname requests" to Inquiry.hostWaiting, "Announcements" to Inquiry.globalQueue)) ServiceButton(label) { go(read) }
}

@Composable internal fun Panel.StaffPages() {
    StaffLinks { go(ServicePage(it)) }
    when (view.inquiry) {
        Inquiry.operStats -> for (field in data.rows("fields")) Text("${field.str("name")}: ${field.str("value")}")
        Inquiry.akillList, Inquiry.akillView -> {
            var limit by remember { mutableIntStateOf(25) }
            val entries = data.rows("entries")
            for (e in entries.take(limit)) {
                Text("${e.str("mask")} · ${e.str("creator")} · ${e.str("expires")} · ${e.str("reason")}")
                if (view.inquiry == Inquiry.akillList) {
                    link("Inspect", Inquiry.akillView, fields("entry" to e.str("id")))
                    action("Remove ${e.str("mask")}", Change.akillRemove, fields("entry" to e.str("id")))
                }
            }
            if (entries.size > limit) ServiceButton("Show more") { limit += 25 }
            if (view.inquiry == Inquiry.akillList && view.allows(Change.akillAdd)) {
                val mask = serviceInput("user@host")
                val seconds = serviceInput("Expiry (seconds)", "3600").toIntOrNull() ?: 0
                val reason = serviceInput("Reason")
                val host = mask.substringAfter('@')
                val broad = if ('/' in host) (host.substringAfter('/').toIntOrNull() ?: 0) < (if (':' in host) 48 else 24)
                    else host.any { it == '*' || it == '?' } && host.split('.').count { it.isNotEmpty() && '*' !in it && '?' !in it } < 2
                val typed = !broad || serviceInput("Type the broad mask again") == mask
                action("Add AKILL", Change.akillAdd, fields("mask" to mask, "expirySeconds" to seconds, "reason" to reason,
                    "broadMaskConfirmed" to broad), typed && seconds >= 60 && reason.isNotBlank() && mask.indexOf('@') > 0 &&
                    host.isNotEmpty() && entries.none { it.str("mask").equals(mask, true) })
            }
        }
        Inquiry.hostWaiting -> {
            val reason = serviceInput("Optional rejection reason")
            for (e in data.rows("entries")) {
                val nick = e.str("nick")
                Text("$nick · ${e.str("host")} · ${e.str("requestedAt")}")
                action("Activate ${e.str("host")}", Change.hostActivate, fields("nick" to nick))
                action("Reject $nick", Change.hostReject, fields("nick" to nick, "reason" to reason.ifBlank { null }))
            }
        }
        Inquiry.globalQueue -> {
            Text("Private queue · read only")
            for (message in data.strings("messages")) Text(message)
            val text = serviceInput("New announcement")
            action("Broadcast one message", Change.globalSend, fields("text" to text), text.isNotBlank() && data.flag("empty"))
        }
        else -> Unit
    }
}
