package com.kevinpostal.fiberirc.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.attempt
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.media.*
import com.kevinpostal.fiberirc.ui.components.*
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.*

@Composable
internal fun ArtLibrary(media: MediaApi, client: IrcClient, buffer: IrcBuffer, insert: (String) -> Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalFiberIrcColors.current
    var offset by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<ArtPage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ArtSave?>(null) }
    var editing by remember { mutableStateOf<ArtSave?>(null) }
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(offset, reload) {
        page = null; error = null
        media.library.artPage(offset).onSuccess {
            if (offset > 0 && it.ircArtSaves.isEmpty()) offset -= 12 else page = it
        }.onFailure { error = it.message }
    }
    PageSheet(onDismiss = close) {
        Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
            NavBar("IRC Art saves", leading = { NavCloseButton(close, label = "Close") })
            error?.let {
                Text(it, Modifier.padding(Grid.margin), color = c.offlineError)
                TextButton(onClick = { reload++ }) { Text("Retry") }
            }
            val current = page
            if (current == null && error == null) CircularProgressIndicator(Modifier.size(24.dp))
            if (current != null) {
                if (current.total == 0) Text("No saved art yet.", Modifier.padding(Grid.margin))
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(Grid.margin)) {
                    items(current.ircArtSaves, key = { it.id }) { save ->
                        var expanded by remember { mutableStateOf(false) }
                        TextButton(onClick = { expanded = !expanded }) { Text("${save.name} · ${if (expanded) "Collapse" else "Expand"}") }
                        ArtPreview(if (expanded) save.art else remember(save) { save.art.lineSequence().take(8).joinToString("\n") })
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { copyMedia(context, save.art) }) { Text("Copy") }
                            TextButton(onClick = {
                                if (!insert(save.art)) copyMedia(context, save.art, "Chat changed. Copied the art instead.")
                                close()
                            }) { Text("Insert") }
                            TextButton(enabled = !sending, onClick = {
                                sending = true
                                scope.launch {
                                    sendArt(client, buffer, save.art).onSuccess { close() }.onFailure { error = it.message }
                                    sending = false
                                }
                            }) { Text("Send to ${buffer.name}") }
                            TextButton(onClick = { editing = save }) { Text("Edit") }
                            TextButton(onClick = { deleting = save }, destructive = true) { Text("Delete") }
                        }
                    }
                }
                PageControls(offset, current.total, 12) { offset = it }
            }
        }
    }
    deleting?.let { save ->
        ConfirmMediaDelete(save.name, { deleting = null }) {
            deleting = null
            scope.launch { media.library.deleteArt(save.id).onSuccess { reload++ }.onFailure { error = it.message } }
        }
    }
    editing?.let { save ->
        var source by remember(save) { mutableStateOf<UploadPayload?>(null) }
        var loading by remember(save) { mutableStateOf(true) }
        DisposableEffect(save) { onDispose { source?.file?.delete() } }
        LaunchedEffect(save) {
            if (save.originalUrl.isNotBlank()) {
                val file = UploadFile.cacheFile(context, "img")
                try {
                    source = attempt {
                        media.library.original(save.originalUrl, file).getOrThrow()
                        withContext(Dispatchers.IO) {
                            UploadPayload(file, save.originalFilename, save.originalMime, checkNotNull(UploadFile.decodeScaled(file, 120)))
                        }
                    }.getOrNull()
                } finally { if (source == null) file.delete() }
            }
            loading = false
        }
        if (loading) PageSheet(onDismiss = { editing = null }) { Text("Loading original…", Modifier.padding(Grid.margin)) }
        else ArtEditor(media, client, buffer, source, save, { editing = null }, { editing = null }, { reload++ })
    }
}
