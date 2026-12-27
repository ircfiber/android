package com.kevinpostal.fiberirc.ui.management

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcEventKind
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.data.irc.ModeListEntry
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** Wording of a channel's list modes (IRCCloud's ban, exception and invite lists), kept pure for tests. */
object ChannelModeList {
    enum class Kind {
        BANS, EXCEPTIONS, INVITES;

        /** Channel Info's row. */
        val listName: String
            get() = when (this) {
                BANS -> "Ban List"
                EXCEPTIONS -> "Exception List"
                INVITES -> "Invite List"
            }

        fun title(channel: String): String = when (this) {
            BANS -> "Bans for $channel"
            EXCEPTIONS -> "Exception list for $channel"
            INVITES -> "Invite list for $channel"
        }

        val emptyText: String
            get() = when (this) {
                BANS -> "No bans"
                EXCEPTIONS -> "No exceptions"
                INVITES -> "No invite exceptions"
            }

        companion object {
            /** `b` is the ban list; the server's EXCEPTS letter the exception list, anything else the invite list. */
            fun of(mode: Char, excepts: Char?, @Suppress("UNUSED_PARAMETER") invex: Char?): Kind = when (mode) {
                'b' -> BANS
                excepts -> EXCEPTIONS
                else -> INVITES
            }
        }
    }

    /** "Set by X · <date>", either half alone when the other is unknown, null when neither is. */
    fun subtitle(e: ModeListEntry): String? {
        val date = e.setAt?.let { mediumDateTime(it) }
        val setter = e.setter
        if (setter.isNullOrEmpty()) return date
        if (date == null) return "Set by $setter"
        return "Set by $setter · $date"
    }
}

/**
 * A channel's ban (`b`), exception (EXCEPTS) or invite-exception (INVEX) list (ports
 * `ChannelModeListViewController`): each mask in mono with who set it and when. Half-ops and above remove an entry
 * with its trailing delete button (`MODE <chan> -<m> <mask>`) and add one with the bar's "+" (`+<m>`); the list
 * reloads when a MODE line changes it. The row stays until the server's MODE echo reloads the list, so a refused
 * change leaves it in place.
 */
@Composable
fun ChannelModeListScreen(client: IrcClient, buffer: IrcBuffer, mode: Char, onBack: () -> Unit) {
    val kind = remember(mode) { ChannelModeList.Kind.of(mode, client.exceptsMode, client.invexMode) }
    var entries by remember { mutableStateOf<List<ModeListEntry>?>(null) }
    var reloads by remember { mutableIntStateOf(0) }
    var membersRevision by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<ModeListEntry?>(null) }
    var error by remember { mutableStateOf("") }
    var epoch by remember { mutableStateOf(client.connectionEpoch) }

    val listener = remember(buffer, mode) {
        val target = buffer
        object : IrcClientListener {
            override fun onLineAppended(client: IrcClient, buffer: IrcBuffer, line: IrcLine) {
                val e = line.event ?: return
                if (buffer === target && e.kind == IrcEventKind.MODE && e.modes.any { it.mode == mode }) reloads++
            }

            override fun onMembersUpdated(client: IrcClient, buffer: IrcBuffer) {
                if (buffer === target) membersRevision++
            }
        }
    }
    ObserveClient(client, listener)
    LaunchedEffect(reloads) {
        val requestEpoch = client.connectionEpoch
        error = ""
        client.requestModeList(mode, buffer) { result ->
            if (requestEpoch == client.connectionEpoch) {
                epoch = requestEpoch
                entries = result
            } else error = "Connection changed. Refresh the list."
        }
    }

    val colors = LocalFiberIrcColors.current
    val canChange = remember(membersRevision) { (buffer.member(client.nick)?.rank ?: 0) >= 2 }

    SettingsScaffold(
        title = kind.title(buffer.name),
        onBack = onBack,
        navigation = { NavBackButton(onBack) },
        actions = {
            TextButton(onClick = { entries = null; reloads++ }) { Text("Refresh") }
            if (canChange) NavButton(Icons.Rounded.Add, "Add", onClick = { adding = true }, modifier = Modifier.testTag("modeList.add"))
        },
        message = error.ifEmpty { entries?.takeIf { it.isEmpty() }?.let { kind.emptyText }.orEmpty() }.ifEmpty { null },
    ) {
        val list = entries
        if (list == null) {
            settingsSection(
                key = "loading",
                rows = listOf(
                    {
                        Box(Modifier.fillMaxWidth().padding(vertical = Grid.section), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    },
                ),
            )
        }
        if (list != null && list.isNotEmpty()) {
            settingsSection(
                key = "entries",
                rows = list.map { entry ->
                    {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .padding(horizontal = Grid.margin, vertical = Grid.gutter),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.mask,
                                    color = colors.chatText,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                ChannelModeList.subtitle(entry)?.let { s ->
                                    Text(s, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (canChange) {
                                IconButton(onClick = { remove = entry }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Remove", tint = colors.error)
                                }
                            }
                        }
                    }
                },
            )
        }
    }

    remove?.let { entry ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove ${entry.mask}?") },
            text = { Text("${buffer.name} · ${ChannelModeList.subtitle(entry).orEmpty()}") },
            confirmButton = { TextButton(onClick = {
                if (remove !== entry) return@TextButton
                remove = null
                error = "Checking current list…"
                client.requestModeList(mode, buffer) { fresh ->
                    entries = fresh
                    if (epoch == client.connectionEpoch && client.activeChannel(buffer) &&
                        (buffer.member(client.nick)?.rank ?: 0) >= 2 && fresh.singleOrNull { it.mask == entry.mask } == entry) {
                        client.setMode("-$mode", listOf(entry.mask), buffer)
                        error = ""
                    } else error = "List or permissions changed. Refresh before removing."
                }
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } })
    }
    if (adding) {
        var mask by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(kind.listName) },
            text = {
                AlertMessage("Mask to add, such as nick!user@host. * and ? match anything.")
                OutlinedTextField(
                    value = mask,
                    onValueChange = { mask = it },
                    placeholder = { Text("*!*@host", fontFamily = FontFamily.Monospace) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    adding = false
                    val m = mask.trim(' ')
                    if (epoch == client.connectionEpoch && client.activeChannel(buffer) && (buffer.member(client.nick)?.rank ?: 0) >= 2 &&
                        m.isNotEmpty() && m.none { it.isWhitespace() || it.isISOControl() }) client.setMode("+$mode", listOf(m), buffer)
                    else error = "Check the mask, connection and channel permissions."
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
        )
    }
}
