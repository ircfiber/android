package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.voice.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

@Composable
internal fun SharedAudio(owner: VoiceRoomOwner, modifier: Modifier) {
    val state by owner.state.collectAsState()
    val pref = state.media
    var expanded by remember { mutableStateOf(false) }
    Column(modifier.background(Color.Black.copy(alpha = .78f)).widthIn(max = 180.dp)) {
        TextButton(onClick = { expanded = !expanded }) { Text("Shared audio · "+if (pref.shareMuted) "Muted" else "${(pref.shareVolume * 100).toInt()}%", color = Color.White) }
        if (expanded) {
            Slider(pref.shareVolume, { owner.updateMedia(pref.copy(shareVolume = it)) }, valueRange = 0f..2f)
            TextButton(onClick = { owner.updateMedia(pref.copy(shareMuted = !pref.shareMuted)) }) {
                Text(if (pref.shareMuted) "Unmute shared audio" else "Mute shared audio", color = Color.White)
            }
        }
    }
}

@Composable
internal fun BrowserAddress(owner: VoiceRoomOwner, browser: VoiceBrowserState, send: (JsonObject) -> Unit) {
    var editing by remember(browser.id) { mutableStateOf(false) }
    var draft by remember(browser.id) { mutableStateOf(browser.url) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun navigate() {
        if (busy || draft.isBlank()) return
        scope.launch {
            busy = true; error = null
            try { owner.shareLink(draft); editing = false }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = (e as? VoiceApiError)?.message ?: "Navigation failed. Check the address and retry." }
            finally { busy = false }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { draft = browser.url; error = null; editing = true }) { Text("Address") }
        for (key in listOf("PageUp", "PageDown", "Home", "End", "Tab", "Escape")) {
            TextButton(onClick = { send(BrowserCommands.key(key)) }) { Text(key) }
        }
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Address") }, text = {
        Column {
            OutlinedTextField(draft, { draft = it }, singleLine = true, enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { navigate() }))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = ::navigate, enabled = !busy && draft.isNotBlank()) { Text("Go") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}
