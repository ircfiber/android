package com.kevinpostal.fiberirc.ui.voice

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinpostal.fiberirc.data.irc.*
import com.kevinpostal.fiberirc.data.media.UploadFile
import com.kevinpostal.fiberirc.data.voice.*
import com.kevinpostal.fiberirc.ui.chat.Completion
import com.kevinpostal.fiberirc.ui.chat.applyCompletion
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.*
import java.time.Instant

internal class VoiceChannel(val manager: IrcSessionManager, val open: (String) -> Unit) {
    val invites = mutableStateMapOf<String, Long>()
    val events = mutableStateListOf<IrcLine>()
    val drafts = mutableMapOf<String, String>()
    var restoreVideo by mutableIntStateOf(0)
}
internal val LocalChannel = staticCompositionLocalOf<VoiceChannel?> { null }


private fun IrcClient.readyForVoiceChat() = state == IrcState.CONNECTED &&
    (!settings.viaBouncer || upstreamConnected && attachSynced)

internal fun IrcClient.writable(buffer: IrcBuffer): Boolean = activeChannel(buffer) &&
    lockDecision(buffer.name) == IrcLockDecision.OFF && ('m' !in buffer.channelModes || (buffer.member(nick)?.rank ?: 0) > 0)

/** Track one admission across navigation. Never post for a foreign session, a call, or to a fallback network. */
@Composable
internal fun VoiceChannelLink(link: VoiceChannel, owner: VoiceRoomOwner, baseUrl: String) {
    val s by owner.state.collectAsState()
    val session = s.session?.takeIf { it.ownedByThisClient }
    val room = s.snapshot?.rooms?.firstOrNull { it.id == session?.roomId && it.kind != VoiceRoomKind.CALL }
    val channel = validVoiceChannel(room?.textChannel.orEmpty())
    link.manager.revision.collectAsState().value
    val client = fiberVoiceClient(link.manager)
    val buffer = client?.buffer(channel)
    var announced by remember { mutableStateOf<Triple<String, IrcClient, IrcBuffer>?>(null) }
    val ready = client?.readyForVoiceChat() == true
    LaunchedEffect(session?.id, channel, s.phase, client, ready) {
        val old = announced
        if (old != null && (old.first != session?.id || old.third.name != channel || s.phase == "disconnected")) {
            announced = null
            if (old.second === client && old.second.writable(old.third)) old.second.sendMessage("left voice", old.third, true)
        }
        if (s.phase == "connected" && client != null && ready && channel.isNotBlank() &&
            room?.joinTextChannel == true && buffer?.joined != true) client.joinChannel(channel)
    }
    LaunchedEffect(session?.id, channel, room?.announceVoiceActivity, buffer?.let { client?.writable(it) }, s.phase) {
        if (session != null && room?.announceVoiceActivity == true && channel.isNotBlank() && client != null &&
            buffer != null && client.writable(buffer) && s.phase == "connected" && announced == null) {
            announced = Triple(session.id, client, buffer)
            client.sendMessage("joined voice in ${room.name} · ${voiceRoomInviteUrl(baseUrl)}", buffer, true)
        }
    }
    var previous by remember(session?.id) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(session?.id, room?.participants) {
        val names = room?.humans()?.map { it.username }?.toSet()
        val before = previous
        previous = names
        if (names == null || before == null) { link.events.clear(); return@LaunchedEffect }
        for (name in names - before) link.events += IrcLine(Instant.now(), name, "joined voice", IrcLineKind.ACTION)
        for (name in before - names) link.events += IrcLine(Instant.now(), name, "left voice", IrcLineKind.ACTION)
        while (link.events.size > 100) link.events.removeAt(0)
    }
}

@Composable
internal fun VoiceBanner(client: IrcClient, buffer: IrcBuffer) {
    val link = LocalChannel.current ?: return
    if (fiberVoiceClient(link.manager) !== client || buffer.kind != IrcBufferKind.CHANNEL) return
    val owner = LocalVoiceDeps.current?.voice ?: return
    val s by owner.state.collectAsState()
    val room = listedVoiceRooms(s.snapshot?.rooms.orEmpty()).firstOrNull { it.textChannel.equals(buffer.name, true) &&
        ((it.participantCount ?: 0) > 0 || it.watch != null) } ?: return
    val joined = s.session?.let { it.ownedByThisClient && it.roomId == room.id } == true
    val video = room.watch != null || room.participants.orEmpty().any { it.camera || it.screenShare }
    VoiceJoin(owner, room.id) { join ->
        LinkButton(room.name+" · "+(room.humanCount() ?: 0)+" in voice · "+if (video) "Watch" else if (joined) "Open voice" else "Join voice",
            enabled = joined || voiceRoomJoinBlockedReason(s.snapshot, room.id, s.session, s.pending) == null) {
            if (video) link.restoreVideo++
            if (!joined) join() else if (!video) link.open(room.id)
        }
    }
}

@Composable
internal fun ChannelInvites(room: VoiceRoom, client: IrcClient, baseUrl: String, owner: VoiceRoomOwner, liveNicks: Map<String, String>) {
    val link = LocalChannel.current ?: return
    link.manager.revision.collectAsState().value
    val channel = validVoiceChannel(room.textChannel)
    val buffer = client.buffer(channel) ?: return
    if (room.kind == VoiceRoomKind.CALL || !client.writable(buffer) || owner.state.value.phase != "connected") return
    val humans = room.humans()
    val candidates = buffer.members.asSequence().filter { member ->
        !member.nick.equals(client.nick, true) && !client.serviceIdentity(member.nick, member.host) && humans.none { person ->
            liveNicks[person.sessionId]?.equals(member.nick, true)
                ?: (person.username.equals(member.account, true) || person.username.equals(member.nick, true))
        }
    }.take(50).toList()
    if (candidates.isEmpty()) return
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(link) { while (true) { delay(1000); now = SystemClock.elapsedRealtime() } }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(12.dp)) {
        Text("In $channel, not in voice", color = LocalFiberIrcColors.current.heading)
        error?.let { Text(it, color = LocalFiberIrcColors.current.error) }
        for (member in candidates) {
            val nick = member.nick; val key = nick.lowercase()
            val until = link.invites[key] ?: 0L
            LinkButton(if (until > now) "Invited $nick" else "Invite $nick", enabled = until <= now) {
                val current = owner.state.value
                if (current.phase != "connected" || current.session?.takeIf { it.ownedByThisClient }?.roomId != room.id ||
                    !client.writable(buffer) || buffer.member(nick) !== member) {
                    error = "Invitation not sent. Check the room and channel membership."
                } else if ((link.invites[key] ?: 0) <= SystemClock.elapsedRealtime()) {
                    val text = "${client.nick} invited you to ${room.name} · ${voiceRoomInviteUrl(baseUrl)}"
                    val sent = client.sendWire(nick, "NOTICE", listOf(text), emptyMap(), null)
                    if (sent == IrcWireResult.SENT) { link.invites[key] = SystemClock.elapsedRealtime() + 600_000; error = null }
                    else error = "Invitation not sent. Check the connection and encryption settings."
                }
            }
        }
    }
}

@Composable
internal fun VoiceBubbles(room: VoiceRoom, client: IrcClient?, open: () -> Unit) {
    if (!room.chatBubbles || client == null || room.textChannel.isEmpty()) return
    LocalChannel.current?.manager?.revision?.collectAsState()?.value
    val buffer = client.buffer(room.textChannel) ?: return
    if (!buffer.joined || client.lockDecision(buffer.name) != IrcLockDecision.OFF) return
    val since = remember(buffer) { Instant.now() }
    val last = buffer.lines.lastOrNull()
    var visible by remember(buffer) { mutableStateOf(emptyList<IrcLine>()) }
    LaunchedEffect(last) {
        while (true) {
            val cutoff = Instant.now().minusSeconds(6)
            visible = buffer.lines.asReversed().asSequence().takeWhile { it.time > since && it.time > cutoff }
                .filter { it.sender != client.nick && it.e2e == null && it.kind in listOf(IrcLineKind.MESSAGE, IrcLineKind.ACTION) }.take(2).toList()
            if (visible.isEmpty()) break
            delay(500)
        }
    }
    Column(Modifier.background(LocalFiberIrcColors.current.groupedCell).clickable(onClick = open)) {
        visible.forEach { Text(it.sender.orEmpty()+": "+it.text, Modifier.padding(8.dp), color = LocalFiberIrcColors.current.textPrimary, maxLines = 2) }
    }
}

@Composable
internal fun VoiceChat(room: VoiceRoom, client: IrcClient?, close: () -> Unit, open: () -> Unit) {
    val link = LocalChannel.current ?: return
    val deps = LocalVoiceDeps.current ?: return
    val name = validVoiceChannel(room.textChannel)
    val revision = link.manager.revision.collectAsState().value
    val buffer = client?.buffer(name)
    val c = LocalFiberIrcColors.current
    var joining by remember(name) { mutableStateOf(false) }
    LaunchedEffect(joining) { if (joining) { delay(10_000); joining = false } }
    Column(Modifier.fillMaxSize().imePadding().background(c.groupedBackground).padding(12.dp)) {
        Row { TextButton(onClick = close) { Text("Close") }; TextButton(onClick = open, enabled = client != null) { Text("Open $name in IRC") } }
        if (client == null || name.isBlank() || !client.readyForVoiceChat()) { Text("IRC Fiber is offline.", color = c.error); return@Column }
        if (buffer?.joined != true) {
            LinkButton(if (joining) "Joining…" else "Join $name", enabled = !joining) { joining = true; client.joinChannel(name) }; return@Column
        }
        if (!client.activeChannel(buffer)) { Text("Waiting to join $name…", color = c.textPrimary); return@Column }
        if (client.lockDecision(name) != IrcLockDecision.OFF) { Text("Open encrypted chat in IRC.", color = c.textPrimary); return@Column }
        val foreground by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val latest = buffer.lines.lastOrNull()
        LaunchedEffect(buffer, latest, foreground) { if (foreground == Lifecycle.State.RESUMED) client.markRead(buffer) }
        val rows = remember(buffer, latest, link.events.lastOrNull(), revision) {
            (buffer.lines.takeLast(100).filter { it.e2e == null } + link.events).sortedByDescending { it.time }
        }
        LazyColumn(Modifier.weight(1f), reverseLayout = true) {
            items(rows) { line -> Text(line.sender.orEmpty()+"  "+line.text, Modifier.padding(vertical = 4.dp), color = c.textPrimary) }
        }
        if (!client.writable(buffer)) { Text("This channel is moderated. You need permission to speak.", color = c.error); return@Column }
        val id = client.settings.networkId+":"+name
        var draft by remember(id) { mutableStateOf(TextFieldValue(link.drafts[id].orEmpty())) }
        var error by remember(id) { mutableStateOf<String?>(null) }
        var upload by remember { mutableStateOf(false) }
        fun edit(value: TextFieldValue) { draft = value; link.drafts[id] = value.text }
        fun send() {
            val text = draft.text.trim()
            val action = text.startsWith("/me ", true)
            if (text.isBlank()) return
            if ((text.startsWith('/') && !action) || text.any { it == '\r' || it == '\n' || it == '\u0000' || it == '\u0001' }) {
                error = "Only single-line messages and /me are available here."; return
            }
            if (!client.writable(buffer)) { error = "Cannot send right now. Your draft is saved."; return }
            val before = buffer.lines.lastOrNull()
            client.sendMessage(if (action) text.drop(4) else text, buffer, action)
            val last = buffer.lines.lastOrNull()
            if (last !== before && last?.kind == IrcLineKind.ERROR) error = last.text
            else { edit(TextFieldValue()); error = null }
        }
        val word = Completion.word(draft.text, draft.selection.end)
        val suggestions = word?.let { Completion.suggestions(it, buffer, emptyList(), client.nick, Completion.recentSenders(buffer.lines)) }.orEmpty()
        fun complete(choice: com.kevinpostal.fiberirc.ui.chat.CompletionSuggestion) = edit(applyCompletion(draft, choice.replaceRange, choice.insertText))
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            suggestions.take(8).forEach { item -> TextButton(onClick = { complete(item) }) { Text(item.label) } }
        }
        error?.let { Text(it, color = c.error) }
        OutlinedTextField(draft, ::edit, Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
            if (e.key == Key.Tab && e.type == KeyEventType.KeyDown && suggestions.isNotEmpty()) { complete(suggestions.first()); true } else false
        }, singleLine = true, label = { Text("Message $name") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }))
        val scope = rememberCoroutineScope(); val context = LocalContext.current
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null && client.writable(buffer)) scope.launch {
                upload = true
                try {
                    val result = withContext(Dispatchers.IO) {
                        val file = UploadFile.documentPayload(context, uri)
                        try { deps.media.upload(file.file, file.filename, file.mime, client.settings.networkId, name).getOrThrow() }
                        finally { file.file.delete() }
                    }
                    val text = UploadFile.message(draft.text, result.url)
                    edit(TextFieldValue(text, TextRange(text.length)))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Upload failed. Try again." }
                finally { upload = false }
            }
        }
        Row {
            TextButton(onClick = { picker.launch("*/*") }, enabled = !upload) { Text(if (upload) "Uploading…" else "Upload") }
            TextButton(onClick = ::send, enabled = !upload && draft.text.isNotBlank()) { Text("Send") }
        }
    }
}
