package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.prefs.WelcomeProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val guide = listOf(
    "Your IRC Fiber workspace" to "This short tour introduces chat, voice and privacy. Continue at your own pace.",
    "Your networks" to "A network is an IRC community with its own people and channels. You can connect to more than one.",
    "Channels live inside networks" to "Channels are shared chat rooms, usually starting with #. Find channels and conversations below their network.",
    "Sending a message" to "Choose a channel or conversation, type and tap Send. Everyone in the channel can read what you share.",
    "Pick up where you left off" to "The bouncer keeps your connection online when you close the app, so conversations carry on while you’re away.",
    "Talk in voice rooms" to "Use Voice to talk live with other IRC Fiber users. Some rooms also allow cameras and screen sharing.",
    "Privacy on your terms" to "End-to-end encryption is available for supported conversations, not ordinary public channels. An optional key backup helps restore your encryption identity.",
    "You’re ready" to "Connect to a network, join a channel and start chatting. Replay this tour from Settings → Getting started.",
)

@Composable
internal fun GettingStarted(api: SiteApi, progress: WelcomeProgress, onNetwork: () -> Unit, onVoice: () -> Unit, onEncryption: (() -> Unit)?) {
    val shown by progress.step.collectAsState()
    val index = shown ?: return
    val (title, text) = guide[index]
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<Pair<Int, String>?>(null) }
    fun advance(next: Int, status: String = "pending") {
        if (saving) return
        saving = true
        failed = null
        scope.launch {
            try { progress.advance(api, next, status) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = next to status } finally { saving = false }
        }
    }
    var collapsed by remember(progress) { mutableStateOf(false) }
    Popup(alignment = Alignment.TopEnd, properties = PopupProperties(focusable = false, dismissOnClickOutside = false)) {
        Surface(Modifier.safeDrawingPadding().padding(8.dp).widthIn(max = 360.dp).heightIn(max = 330.dp),
            shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 8.dp) {
            if (collapsed) {
                TextButton(onClick = { collapsed = false }) { Text("Resume tour · ${index + 1}/${guide.size}") }
                return@Surface
            }
            Column(Modifier.verticalScroll(key(index) { rememberScrollState() }).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1} of ${guide.size} · $title", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { collapsed = true }) { Text("Minimize") }
            }
            Text(text)
            if (index in 1..2) Text("Open the sidebar to see your networks and chats. Minimize this guide to explore.")
            if (index == 1 || index == 7) TextButton(enabled = !saving, onClick = { progress.dismiss(); onNetwork() }) { Text("Add network") }
            if (index == 5) TextButton(enabled = !saving, onClick = { progress.dismiss(); onVoice() }) { Text("Open Voice") }
            if (index == 6 && onEncryption != null) TextButton(enabled = !saving, onClick = { progress.dismiss(); onEncryption() }) { Text("Encryption settings") }
            failed?.let { (step, status) ->
                Text("Couldn’t save your progress.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { advance(step, status) }) { Text("Retry") }
                TextButton(onClick = { failed = null; progress.continueLocally(step, status) }) { Text("Continue without saving") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (index > 0) TextButton(enabled = !saving, onClick = { advance(index - 1) }) { Text("Back") }
                Button(enabled = !saving, onClick = {
                    if (index == guide.lastIndex) advance(index, "completed") else advance(index + 1)
                }) { Text(if (saving) "Saving…" else if (index == guide.lastIndex) "Done" else "Next") }
            }
            if (index > 0) TextButton(enabled = !saving, onClick = { advance(0) }) { Text("Restart tour") }
            if (index < guide.lastIndex) {
                TextButton(enabled = !saving, onClick = { advance(index + 1) }) { Text("Skip step") }
                TextButton(enabled = !saving, onClick = { advance(index, "skipped") }) { Text("Skip tour") }
            }
            }
        }
    }
}
