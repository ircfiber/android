package com.kevinpostal.fiberirc.ui.actions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcMember
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton

/**
 * IRCCloud's user sheet (ports `ios/UI/Actions/UserActionSheet.swift`): what you can do with a channel member —
 * Whois, Send a Message, Mention, Invite to Channel…, Ignore/Unignore, reviewed live channel moderation.
 *
 * Usage: `val users = rememberUserActionsState()`, `users.open(member, channel, client)` from a tap, and one
 * [UserActionsHost] in the same screen (it also shows the follow-up picker and Kick/Ban prompts).
 */
@Stable
class UserActionsState {
    internal data class Target(val member: IrcMember, val channel: IrcBuffer, val client: IrcClient,
                               val epoch: Long = client.connectionEpoch, val actor: String = client.nick)

    internal sealed interface Step {
        data object Sheet : Step
        data class Invite(val channels: List<IrcBuffer>) : Step
        data object Kick : Step
        data class Review(val operation: String, val initialRank: String? = null) : Step
        data class Access(val action: String) : Step
        data object Avatar : Step
        data class Service(val section: String, val room: IrcBuffer) : Step
        data class Ban(val mask: String) : Step
    }

    internal var target: Target? by mutableStateOf(null)
    internal var step: Step? by mutableStateOf(null)

    /** Presents the sheet for [member] of [channel]. */
    fun open(member: IrcMember, channel: IrcBuffer, client: IrcClient) {
        target = Target(member, channel, client)
        step = Step.Sheet
    }

    fun dismiss() {
        step = null
        target = null
    }
}

@Composable
fun rememberUserActionsState(): UserActionsState = remember { UserActionsState() }

/**
 * Hosts [state]'s sheet. [onSendMessage] and [onMention] are null outside a session (iOS shows them only when the
 * presenter sits inside `SessionViewController`); [onMention] should also close the drawer.
 */
@Composable
fun UserActionsHost(
    state: UserActionsState,
    moderation: ModerationController,
    onWhois: (client: IrcClient, nick: String) -> Unit,
    onSendMessage: ((client: IrcClient, nick: String) -> Unit)?,
    onMention: ((nick: String) -> Unit)?,
    onEncryption: ((client: IrcClient, nick: String) -> Unit)? = null,
) {
    val target = state.target ?: return
    val (member, channel, client) = target
    val nick = member.nick
    when (val step = state.step) {
        null -> Unit
        UserActionsState.Step.Sheet -> {
            val masks by moderation.blockList.masks.collectAsState()
            val blocked = remember(masks, nick) { moderation.blockList.isBlocked(nick) }
            val context = LocalContext.current
            val hostmask = hostmask(member)
            val dial = com.kevinpostal.fiberirc.ui.voice.contactAction(client, nick, blocked, host = member.host)
            val hub = com.kevinpostal.fiberirc.ui.shell.LocalHubPeople.current
            val actions = userActions(
                member = member,
                channel = channel,
                client = client,
                blocked = blocked,
                onWhois = { onWhois(client, nick) },
                onSendMessage = onSendMessage?.let { f -> { f(client, nick) } },
                onMention = onMention?.let { f -> { f(nick) } },
                onInvite = { others -> state.step = UserActionsState.Step.Invite(others) },
                onIgnore = { if (hub != null) hub.shell.card = Triple(client, channel, nick) else moderation.confirmBlock(nick) },
                onUnignore = { moderation.unblock(nick) },
                onKick = { state.step = UserActionsState.Step.Kick },
                onReview = { operation, rank ->
                    if (target.epoch != client.connectionEpoch || target.actor != client.nick ||
                        !client.canReview(channel, member, operation, rank)) {
                        moderation.showError("Channel changed", IllegalStateException("Check the member and your permissions again."))
                    } else state.step = UserActionsState.Step.Review(operation, rank)
                },
                onAccess = { state.step = UserActionsState.Step.Access(it) },
                onService = { state.step = UserActionsState.Step.Service(it, channel) },
                onCopyNick = { copyText(context, "Nickname", nick) },
                onAvatar = { state.step = UserActionsState.Step.Avatar },
                onBan = { mask -> state.step = UserActionsState.Step.Ban(mask) },
                onCopyHostmask = { copyText(context, "Hostmask", it) },
                onEncryption = onEncryption?.let { f -> { state.dismiss(); f(client, nick) } },
            )
            ActionSheet(
                title = if (hostmask != null) member.realname.ifEmpty { nick } else nick,
                subtitle = listOfNotNull(hostmask, if (client.activeChannel(channel) && channel.member(nick) != null)
                    liveRoleLabel(member.prefixes) else null).joinToString("\n").ifEmpty { null },
                actions = buildList {
                    if (hub != null) {
                        add(SheetAction(if (nick.equals(client.nick, true)) "My profile & status" else "Profile & quick message") {
                            hub.shell.card = Triple(client, channel, nick)
                        })
                        add(SheetAction("Find messages from this person") { hub.shell.navigation.findSender?.invoke(client, channel, nick) })
                    }
                    if (dial != null) add(SheetAction(dial.first) { dial.second() })
                    addAll(actions)
                },
                // A row that moves on to a follow-up step has already replaced `step`; only a plain dismiss clears.
                onDismiss = { if (state.step == UserActionsState.Step.Sheet) state.dismiss() },
            )
        }
        is UserActionsState.Step.Invite -> ActionSheet(
            title = "Invite $nick to",
            subtitle = null,
            actions = step.channels.map { b -> SheetAction(b.name) {
                if (!client.activeChannel(b) || b.member(nick) != null || client.serviceIdentity(nick, member.host)) {
                    moderation.showError("Invite", IllegalStateException("Review this member and channel again."))
                } else if (client.services?.trusted("chanserv") != null) {
                    state.step = UserActionsState.Step.Service("invite", b)
                } else if (!client.settings.viaBouncer && client.settings.networkId.isBlank()) client.invite(nick, b)
                else moderation.showError("Invite", IllegalStateException("Approve ChanServ before inviting this member."))
            } },
            onDismiss = { if (state.step === step) state.dismiss() },
        )
        is UserActionsState.Step.Review -> ChannelReview(moderation.api, client, channel, member, step.operation, step.initialRank, state::dismiss)
        is UserActionsState.Step.Service -> ServiceDialog(moderation.api, client, step.section, step.room, nick, state::dismiss)
        UserActionsState.Step.Avatar -> com.kevinpostal.fiberirc.ui.settings.AvatarSettings(
            moderation.api, client.settings.networkId, state::dismiss,
        )
        is UserActionsState.Step.Access -> SavedAccess(
            moderation.api, client, channel, if (step.action == "access") listOf(nick) else emptyList(),
            step.action, false, state::dismiss,
        )
        UserActionsState.Step.Kick -> KickDialog(
            nick = nick,
            channel = channel.name,
            onKick = { reason ->
                state.dismiss()
                if (client.canModerate(channel, member)) client.kick(nick, channel, reason)
                else moderation.showError("Kick", IllegalStateException("Channel or member changed. Review again."))
            },
            onDismiss = state::dismiss,
        )
        is UserActionsState.Step.Ban -> ConfirmDialog(
            title = "Ban ${step.mask} from ${channel.name}?",
            action = "Ban",
            onConfirm = {
                state.dismiss()
                if (client.canModerate(channel, member)) client.setMode("+b", listOf(step.mask), channel)
                else moderation.showError("Ban", IllegalStateException("Channel or member changed. Review again."))
            },
            onDismiss = state::dismiss,
        )
    }
}

/** `nick!user@host` (`*` for an unknown user) when the host is known. */
internal fun hostmask(member: IrcMember): String? =
    if (member.host.isEmpty()) null else "${member.nick}!${member.user.ifEmpty { "*" }}@${member.host}"

/**
 * The current joined roster, not saved access, grants live channel controls.
 * Invite to Channel… needs another joined channel; Ignore/Unignore is never offered for yourself.
 */
internal fun userActions(
    member: IrcMember,
    channel: IrcBuffer,
    client: IrcClient,
    blocked: Boolean,
    onWhois: () -> Unit,
    onSendMessage: (() -> Unit)?,
    onMention: (() -> Unit)?,
    onInvite: (List<IrcBuffer>) -> Unit,
    onIgnore: () -> Unit,
    onUnignore: () -> Unit,
    onKick: () -> Unit,
    onBan: (mask: String) -> Unit,
    onCopyHostmask: (String) -> Unit,
    onEncryption: (() -> Unit)? = null,
    onReview: ((String, String?) -> Unit)? = null,
    onAccess: ((String) -> Unit)? = null,
    onService: ((String) -> Unit)? = null,
    onCopyNick: (() -> Unit)? = null,
    onAvatar: (() -> Unit)? = null,
): List<SheetAction> {
    val nick = member.nick
    val out = ArrayList<SheetAction>()
    out += SheetAction("Whois", onClick = onWhois)
    if (onCopyNick != null) out += SheetAction("Copy nickname", onClick = onCopyNick)
    if (onAvatar != null && nick.equals(client.nick, true) && client.settings.viaBouncer) {
        out += SheetAction("Change avatar…", onClick = onAvatar)
    }
    if (client.activeChannel(channel) && channel.member(nick) != null && !client.serviceIdentity(nick, member.host)) {
        if (!nick.equals(client.nick, true) && onCopyNick != null) {
            out += SheetAction("Ping") { client.requestCtcp(channel, nick, "PING") }
            out += SheetAction("Request time") { client.requestCtcp(channel, nick, "TIME") }
            out += SheetAction("Request version") { client.requestCtcp(channel, nick, "VERSION") }
            out += SheetAction("Slap") { client.sendInput("/slap $nick", channel) }
        }
        if (onAccess != null && client.services?.trusted("chanserv") != null) {
            if (nick.equals(client.nick, true)) {
                out += SheetAction("Step up") { onAccess("channelUp") }
                out += SheetAction("Step down") { onAccess("channelDown") }
            } else out += SheetAction("Give services access…") { onAccess("access") }
        }
    }
    if (onSendMessage != null) out += SheetAction("Send a Message", onClick = onSendMessage)
    if (onMention != null) out += SheetAction("Mention", onClick = onMention)
    if (onEncryption != null && !nick.equals(client.nick, ignoreCase = true)) {
        out += SheetAction("Encryption & Safety Number", onClick = onEncryption)
    }
    val person = !nick.equals(client.nick, true) && !client.serviceIdentity(nick, member.host)
    if (onService != null && person && client.state == com.kevinpostal.fiberirc.data.irc.IrcState.CONNECTED) {
        if (client.services?.trusted("nickserv") != null) out += SheetAction("Registered account info") { onService("account") }
        if (client.services?.trusted("memoserv") != null) out += SheetAction("Send memo…") { onService("memos") }
    }
    val others = client.buffers.filter { person && it.kind == IrcBufferKind.CHANNEL && it.joined && it !== channel && it.member(nick) == null }
    if (others.isNotEmpty() && (client.services?.trusted("chanserv") != null ||
        !client.settings.viaBouncer && client.settings.networkId.isBlank())) {
        out += SheetAction("Invite to Channel…") { onInvite(others) }
    }
    if (!nick.equals(client.nick, ignoreCase = true)) {
        out += if (blocked) SheetAction("Unignore", onClick = onUnignore) else SheetAction("Ignore", onClick = onIgnore)
    }
    if (client.settings.networkId.isNotBlank()) {
        if (onReview != null) {
            val modes = client.liveRoleModes(channel, member)
            if (modes.isNotEmpty()) for ((key, label) in liveRoles) {
                if (key != "none" && key !in modes) continue
                val choice = if (key == "none") "Remove live role" else "$label (+$key)"
                out += SheetAction("$choice until they leave…") { onReview("rank", key) }
            }
            if (client.canModerate(channel, member)) {
                if (client.services?.trusted("chanserv") != null) out += SheetAction("Mute…") { onReview("mute", null) }
                out += SheetAction("Kick…") { onReview("kick", null) }
                out += SheetAction("Ban…") { onReview("ban", null) }
                out += SheetAction("Remove ban…") { onReview("unban", null) }
            }
        }
    } else if (!client.settings.viaBouncer && client.canModerate(channel, member)) {
        for ((prefix, mode, label) in listOf(Triple('@', 'o', "Op"), Triple('%', 'h', "Halfop"), Triple('+', 'v', "Voice"))) {
            val remove = prefix in member.prefixes
            out += SheetAction(if (remove) "De" + label.lowercase() else label) {
                if (client.canModerate(channel, member)) client.setMode((if (remove) "-" else "+") + mode, listOf(nick), channel)
            }
        }
        out += SheetAction("Kick…", onClick = onKick)
        out += SheetAction("Ban…") { onBan(IrcClient.banMask(nick, member.host)) }
    }
    hostmask(member)?.let { mask -> out += SheetAction("Copy Hostmask") { onCopyHostmask(mask) } }
    return out
}

/** "Kick <nick> from <channel>?" with an optional reason; [onKick] gets it trimmed. */
@Composable
private fun KickDialog(nick: String, channel: String, onKick: (reason: String) -> Unit, onDismiss: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kick $nick from $channel?") },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                placeholder = { Text("Reason (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onKick(reason.trim()) }, destructive = true) { Text("Kick") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Puts [text] on the system clipboard. */
internal fun copyText(context: Context, label: String, text: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    } catch (_: RuntimeException) {
        android.widget.Toast.makeText(context, "Couldn't copy $label", android.widget.Toast.LENGTH_SHORT).show()
    }
}
