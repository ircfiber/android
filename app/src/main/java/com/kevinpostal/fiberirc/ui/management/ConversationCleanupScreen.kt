package com.kevinpostal.fiberirc.ui.management

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * Delete Active Conversations… (ports `ConversationCleanupViewController`): every conversation on every network (a
 * section each), tapped to check. "Delete (N)" closes the checked ones the way closing a conversation does anywhere
 * else ([IrcClient.close]) and closes the screen.
 */
@Composable
fun ConversationCleanupScreen(clients: List<IrcClient>, onClose: () -> Unit) {
    val sections = remember(clients) {
        clients.mapNotNull { c ->
            val queries = c.buffers.filter { it.kind == IrcBufferKind.QUERY }
            if (queries.isEmpty()) null else c to queries
        }
    }
    var checked by remember { mutableStateOf(emptySet<IrcBuffer>()) }
    val colors = LocalFiberIrcColors.current

    SettingsScaffold(
        title = "Delete Conversations",
        onBack = onClose,
        navigation = { NavCloseButton(onClose) },
        actions = {
            TextButton(
                onClick = {
                    for ((client, queries) in sections) {
                        for (b in queries) if (b in checked) client.close(b)
                    }
                    onClose()
                },
                modifier = Modifier.testTag("deleteConversationsButton"),
                enabled = checked.isNotEmpty(),
                destructive = true,
            ) { Text("Delete (${checked.size})") }
        },
        message = sections.takeIf { it.isEmpty() }?.let { "No conversations" },
    ) {
        for ((index, entry) in sections.withIndex()) {
            val (client, queries) = entry
            settingsSection(
                key = "net$index",
                header = client.settings.networkName,
                rows = queries.map { b ->
                    {
                        val on = b in checked
                        SettingsRow(
                            b.name,
                            titleColor = colors.chatText,
                            modifier = Modifier.semantics { selected = on },
                            onClick = { checked = if (on) checked - b else checked + b },
                            trailing = if (on) {
                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.accent) }
                            } else null,
                        )
                    }
                },
            )
        }
    }
}
