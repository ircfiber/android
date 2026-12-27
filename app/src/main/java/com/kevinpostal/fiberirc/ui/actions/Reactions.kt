package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcLine
import com.kevinpostal.fiberirc.ui.chat.EmojiCodes
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

private val quick = listOf("\uD83D\uDC4D", "\u2705", "\uD83D\uDE02", "\u2764\uFE0F", "\uD83D\uDC40")

@Composable
internal fun QuickReactions(row: IrcLine, nick: String, onToggle: (String) -> Unit, onMore: () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (emoji in quick) {
            val mine = row.reactions[emoji]?.any { it.equals(nick, true) } == true
            TextButton(onClick = { onToggle(emoji) }, modifier = Modifier.semantics { selected = mine },
                contentPadding = PaddingValues(2.dp)) { Text(if (mine) "✓ $emoji" else emoji) }
        }
    }
    TextButton(onClick = onMore) { Text("More reactions…") }
}

@Composable
internal fun EmojiPicker(title: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val choices = remember(query) { EmojiCodes.map.filter { (key, value) -> key.contains(query.trim(), true) || value == query }.values.distinct() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column {
            OutlinedTextField(query, { query = it }, label = { Text("Search emoji") }, singleLine = true)
            LazyVerticalGrid(columns = GridCells.Adaptive(48.dp), modifier = Modifier.heightIn(max = 300.dp)) {
                items(choices) { emoji -> TextButton(onClick = { onPick(emoji) }, contentPadding = PaddingValues(2.dp)) { Text(emoji) } }
            }
            if (choices.isEmpty()) Text("No matching emoji")
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
internal fun ReactionChips(client: IrcClient, buffer: IrcBuffer, row: IrcLine) {
    var selectedEmoji by remember(row.id) { mutableStateOf<String?>(null) }
    val available = client.canReact(buffer, row)
    val colors = LocalFiberIrcColors.current
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        for ((emoji, names) in row.reactions) {
            val mine = names.any { it.equals(client.nick, true) }
            Text("$emoji ${names.size}" + if (mine) " · You" else "", color = if (mine) colors.accent else colors.textSecondary,
                modifier = Modifier.semantics { selected = mine }.combinedClickable(
                    onClickLabel = if (available) "Toggle reaction" else "View participants",
                    onClick = { if (available) client.toggleReaction(buffer, checkNotNull(row.msgid), emoji) else selectedEmoji = emoji },
                    onLongClickLabel = "View participants", onLongClick = { selectedEmoji = emoji },
                ).padding(12.dp))
        }
    }
    selectedEmoji?.let { emoji ->
        AlertDialog(onDismissRequest = { selectedEmoji = null }, title = { Text("Reacted with $emoji") },
            text = { Text(row.reactions[emoji].orEmpty().joinToString(", ")) },
            confirmButton = { TextButton(onClick = { selectedEmoji = null }) { Text("Close") } })
    }
}
