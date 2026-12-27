package com.kevinpostal.fiberirc.ui.media

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.kevinpostal.fiberirc.data.media.*
import com.kevinpostal.fiberirc.ui.components.*
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun copyMedia(context: Context, value: String, notice: String? = null) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("IRC Fiber", value))
    if (notice != null) Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
}

@Composable
internal fun ConfirmMediaDelete(name: String, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("Delete $name?") },
        text = { AlertMessage("This can’t be undone.") },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = confirm, destructive = true) { Text("Yup, trash it") } })
}

@Composable
internal fun PageControls(offset: Int, total: Int, size: Int, go: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = offset > 0, onClick = { go((offset - size).coerceAtLeast(0)) }) { Text("Previous") }
        Text(if (total == 0) "0" else "${offset + 1}–${minOf(offset + size, total)} of $total")
        TextButton(enabled = offset + size < total, onClick = { go(offset + size) }) { Text("Next") }
    }
}

private val filters = mapOf("all" to "ALL", "video" to "Video", "image" to "Images", "text" to "Text Snippets")
private const val PAGE_SIZE = 25

@Composable
internal fun UploadsScreen(media: MediaApi, onBack: () -> Unit, insert: (String) -> Boolean, initialText: Boolean) {
    val c = LocalFiberIrcColors.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    var type by remember { mutableStateOf(if (initialText) "text" else "all") }
    var query by remember { mutableStateOf("") }
    var offset by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<LibraryPage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var grid by remember { mutableStateOf(true) }
    var selection by remember { mutableStateOf(emptySet<LibraryItem>()) }
    var deleting by remember { mutableStateOf(false) }
    var inspect by remember { mutableStateOf<LibraryItem?>(null) }
    val removing = remember { mutableStateListOf<LibraryItem>() }
    LaunchedEffect(type, query, offset, refresh) {
        selection = emptySet(); page = null; error = null
        if (query.isNotEmpty()) delay(250)
        media.library.page(type, query, offset, PAGE_SIZE).onSuccess {
            if (offset > 0 && it.entries.isEmpty()) offset -= PAGE_SIZE else page = it
        }.onFailure { error = it.message ?: "Couldn't load uploads" }
    }
    fun remove(items: Collection<LibraryItem>) {
        selection = emptySet()
        removing.addAll(items)
        scope.launch {
            val deleted = mutableSetOf<LibraryItem>()
            for (item in items) {
                val result = if (item.paste) media.deletePastebin(item.id) else media.deleteUpload(item.id)
                result.onSuccess { deleted += item }.onFailure { error = "Couldn't delete ${item.name}: ${it.message}" }
            }
            removing.removeAll(items.toSet())
            if (deleted.size == items.size) refresh++ else page = page?.let { current ->
                current.copy(entries = current.entries.filterNot { it in deleted }, total = current.total - deleted.size)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
        NavBar("File Uploads", leading = { NavCloseButton(onBack, label = "Close") }, trailing = {
            if (selection.isEmpty()) NavTextButton(if (grid) "List" else "Grid", { grid = !grid })
            else NavTextButton("Delete (${selection.size})", { deleting = true })
        })
        OutlinedTextField(query, { query = it; offset = 0 }, Modifier.padding(horizontal = Grid.margin).fillMaxWidth(),
            placeholder = { Text("Search filenames") }, singleLine = true,
            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = ""; offset = 0 }) { Text("Clear search") } })
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for ((filter, label) in filters) TextButton(enabled = filter != type, onClick = { offset = 0; type = filter }) {
                Text(label + (page?.counts?.get(filter)?.let { " ($it)" } ?: ""))
            }
        }
        error?.let { Text(it, Modifier.padding(Grid.gutter), color = c.offlineError); TextButton(onClick = { refresh++ }) { Text("Retry") } }
        val current = page
        if (current == null && error == null) CircularProgressIndicator(Modifier.size(24.dp))
        if (current != null) {
            if (current.total == 0) Text(if (query.isEmpty()) "No uploads here yet." else "No matching files.", Modifier.padding(Grid.margin))
            LazyVerticalGrid(if (grid) GridCells.Adaptive(148.dp) else GridCells.Fixed(1), Modifier.weight(1f),
                contentPadding = PaddingValues(Grid.gutter), horizontalArrangement = Arrangement.spacedBy(Grid.gutter)) {
                items(current.entries.filterNot { it in removing }, key = { it.kind + it.id }) { item ->
                    val selected = item in selection
                    val name = item.name.ifBlank { Snippet.DEFAULT_NAME }
                    val url = if (item.local) item.url?.let { localUpload(media.siteBase, it) } else null
                    val thumb = if (url == null) null else item.thumbUrl?.let { localUpload(media.siteBase, it) }
                    fun toggle() { selection = if (selected) selection - item else selection + item }
                    fun tap() { if (selection.isNotEmpty()) toggle() else inspect = item }
                    Column {
                        if (grid && url != null && !item.text) {
                            UploadTile(Upload(item.id, thumb ?: url, name, item.mimeType, item.size, "", "", item.createdAt),
                                selected, selection.isNotEmpty(), density, ::tap, ::toggle)
                        } else {
                            Column(Modifier.fillMaxWidth().background(if (selected) c.fillStrong else c.panel)
                                .combinedClickable(onClick = ::tap, onLongClick = ::toggle)
                                .semantics { contentDescription = name }.padding(Grid.gutter)) {
                                if (thumb != null) {
                                    AsyncImage(thumb, null, Modifier.fillMaxWidth().height(90.dp))
                                } else if (url == null && item.category == "image") {
                                    Text("Preview unavailable", color = c.textSecondary)
                                }
                                Text(name, color = c.heading, maxLines = 2)
                                var summary by remember(item) { mutableStateOf<TextSummary?>(null) }
                                if (item.text && !item.paste && url != null && item.excerpt == null) {
                                    LaunchedEffect(item) { summary = media.library.summary(item.id).getOrNull() }
                                }
                                (item.lines ?: summary?.lines)?.let { Text("$it lines", color = c.textSecondary) }
                                (item.excerpt ?: summary?.excerpt)?.let { Text(it, color = c.textSecondary, maxLines = 4) }
                            }
                        }
                        TextButton(onClick = { remove(listOf(item)) }, destructive = true) { Text("DEL") }
                    }
                }
            }
            PageControls(offset, current.total, PAGE_SIZE) { offset = it }
        }
    }
    if (deleting) ConfirmMediaDelete("${selection.size} items", { deleting = false }) { deleting = false; remove(selection) }
    inspect?.let { item ->
        UploadPreviewScreen(media, item, onClose = { inspect = null }, changed = { refresh++ },
            insert = { if (insert(it)) { inspect = null; onBack(); true } else false })
    }
}
