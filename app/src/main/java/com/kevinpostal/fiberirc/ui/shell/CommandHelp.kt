package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.ChatCommand
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton

private val shortcuts = listOf(
    "Cmd also works wherever Ctrl is shown", "Ctrl / — Keyboard shortcuts and commands",
    "Ctrl Shift K — Jump to chat", "Ctrl K — Find a member or jump to chat", "Ctrl Shift M — Toggle members",
    "/ in Members — Find a nick", "Ctrl \\ — Toggle chat list", "Ctrl Enter — Apply text style",
    "Alt ↑ / ↓ — Previous / next chat", "Alt Shift ↑ / ↓ — Previous / next unread",
    "Ctrl R — Mark chat read", "Ctrl Shift R — Mark all read", "Ctrl , — Settings",
    "↑ / ↓ — Recall sent lines", "Ctrl ↑ — Edit last message", "Esc — Cancel edit, reply or completion",
    "Tab / Shift Tab — Cycle completions", "/ then Tab — Command help", "Shift Enter — New line", "Ctrl B / I / U — Bold / italic / underline",
    "/ns INFO, IDENTIFY, REGISTER, CONFIRM, GROUP, RECOVER, LOGOUT, ALIST, GROUPS, AJOIN, CERT, SET",
    "/cs INFO, REGISTER, TOPIC, SYNC, UP, DOWN, ACCESS, AKICK, MLOCK, SET, ENTRYMSG",
    "/ms LIST, READ, SEND, IGNORE, SET", "/ms SENDGROUP !group message · SENDOPS #channel message (Atheme)",
    "/hs INFO, ON, OFF, REQUEST",
    "// — Send a literal slash",
) + ChatCommand.syntax.keys.sorted().map(ChatCommand::help)

@Composable
internal fun CommandHelp(initial: String, close: () -> Unit) {
    var search by remember { mutableStateOf(initial) }
    val rows = remember(search) { shortcuts.filter { it.contains(search.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Keyboard shortcuts and commands") },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, label = { Text("Search shortcuts") }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    if (rows.isEmpty()) item { Text("No matching command or shortcut.") }
                    items(rows) { Text(it) }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}
