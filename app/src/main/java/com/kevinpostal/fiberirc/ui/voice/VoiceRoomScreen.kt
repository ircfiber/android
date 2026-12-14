package com.kevinpostal.fiberirc.ui.voice

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.voice.VoiceAudioProfile
import com.kevinpostal.fiberirc.data.voice.VoiceParticipant
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomKind
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceVideoSource
import com.kevinpostal.fiberirc.data.voice.VoiceVideoTrackInfo
import com.kevinpostal.fiberirc.data.voice.voiceGridColumns
import com.kevinpostal.fiberirc.data.voice.voiceGridRows
import com.kevinpostal.fiberirc.data.voice.voiceRoomInviteUrl
import com.kevinpostal.fiberirc.data.voice.voiceRoomJoinBlockedReason
import com.kevinpostal.fiberirc.data.voice.voiceStageFocus
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.shell.VoiceAdministration
import com.kevinpostal.fiberirc.ui.shell.VoiceModeration
import com.kevinpostal.fiberirc.ui.shell.voiceUnmuteAllowed
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import io.livekit.android.renderer.TextureViewRenderer
import kotlinx.coroutines.delay

/** IRC channel on the IRC Fiber home network, or '' when none (mirrors `VOICE_CHANNEL_RE`). */
private val VOICE_CHANNEL_RE = Regex("^[#&][^\\s,\\u0007:]{1,49}$")

internal fun validVoiceChannel(value: String): String =
    if (VOICE_CHANNEL_RE.matches(value)) value else ""

/**
 * The client carrying linked channels (web `fiberNetwork`): the `systemManaged` network's client
 * first, else any connected client, else any client.
 */
internal fun fiberVoiceClient(manager: IrcSessionManager): IrcClient? {
    val managed = manager.networkInfos.value.firstOrNull { it.systemManaged == true }
    managed?.let { manager.client(it.id)?.let { client -> return client } }
    val clients = manager.clients.value
    return clients.firstOrNull { it.state == IrcState.CONNECTED } ?: clients.firstOrNull()
}

private const val VOICE_LAYOUT_GRID = "grid"
private const val VOICE_LAYOUT_SPOTLIGHT = "spotlight"

/** A LiveKit video track rendered in a tile (added on attach, removed on dispose). */
@Composable
fun LiveKitVideoRenderer(
    owner: VoiceRoomOwner,
    sessionId: String,
    source: VoiceVideoSource,
    mirror: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val liveSession = owner.state.collectAsState().value.session?.id
    val renderer = remember(context, liveSession) {
        TextureViewRenderer(context).also { owner.initVideoRenderer(it) }
    }
    DisposableEffect(renderer) {
        onDispose { runCatching { renderer.release() } }
    }
    val track = remember(sessionId, source, renderer) { owner.videoTrackFor(sessionId, source) }
    DisposableEffect(renderer, track) {
        if (track != null) track.addRenderer(renderer)
        onDispose { if (track != null) runCatching { track.removeRenderer(renderer) } }
    }
    AndroidView(
        factory = { renderer },
        update = { it.setMirror(mirror) },
        modifier = modifier.fillMaxSize(),
    )
}

private data class StageTile(
    val sessionId: String,
    val source: VoiceVideoSource,
    val username: String,
    val accountId: String?,
    val local: Boolean,
    val showVideo: Boolean,
)

/**
 * The voice room screen (replaces `VoiceAudioScreen`): header, pre-join card, joined stage +
 * control bar. Call rooms show the other party's nick and Leave becomes End call.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun VoiceRoomScreen(
    owner: VoiceRoomOwner,
    baseUrl: String,
    roomId: String,
    fiberClient: IrcClient?,
    calls: CallCenter?,
    onOpenThread: (IrcClient, IrcBuffer) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by owner.state.collectAsState()
    LaunchedEffect(owner) { owner.refresh() }
    val room = state.snapshot?.rooms?.firstOrNull { it.id == roomId }
    var layout by rememberSaveable(roomId) { mutableStateOf(VOICE_LAYOUT_GRID) }
    var pinned by remember(roomId) { mutableStateOf<com.kevinpostal.fiberirc.data.voice.VideoTileKey?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    var routeOpen by remember { mutableStateOf(false) }
    var sheetAccount by remember { mutableStateOf<String?>(null) }
    var confirmMove by remember { mutableStateOf(false) }
    if (managing) {
        VoiceAdministration(owner, roomId, onBack = { managing = false })
        return
    }
    val c = LocalFiberIrcColors.current
    if (room == null) {
        Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.voice_back))
                }
                Text(
                    stringResource(R.string.voice_rooms),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = owner::refresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.voice_refresh))
                }
            }
            Text(stringResource(R.string.voice_missing_room), color = c.error)
        }
        return
    }
    val session = state.session
    val joined = session?.ownedByThisClient == true && session.roomId == roomId
    val isCallRoom = room.kind == VoiceRoomKind.CALL
    val activeCall = calls?.active?.collectAsState()?.value?.takeIf { it.roomId == roomId }
    val title = if (isCallRoom) activeCall?.nick ?: room.name else room.name
    val channel = validVoiceChannel(room.textChannel)
    val selfId = session?.id

    // joinTextChannel: joining voice also JOINs the linked channel when not already joined.
    val fiber = fiberClient
    LaunchedEffect(joined, channel, room.joinTextChannel) {
        if (!joined || channel.isEmpty() || !room.joinTextChannel) return@LaunchedEffect
        val client = fiber ?: return@LaunchedEffect
        val buffer = client.buffer(channel)
        if (buffer == null || !buffer.joined) client.joinChannel(channel)
    }

    val people = room.participants.orEmpty()
    val liveKeys = state.videoTracks.filter { it.live }.map { it.sessionId to it.source }.toSet()
    val youLabel = stringResource(R.string.voice_you)
    val unknownLabel = stringResource(R.string.voice_unknown)
    fun personName(info: VoiceVideoTrackInfo): String {
        val person = people.firstOrNull { it.sessionId == info.sessionId }
        if (person != null) return person.username
        if (info.local) return youLabel
        return unknownLabel
    }
    fun personAccount(info: VoiceVideoTrackInfo): String? =
        people.firstOrNull { it.sessionId == info.sessionId }?.accountId
    val screenTiles = state.videoTracks
        .filter { it.live && it.source == VoiceVideoSource.SCREEN }
        .map { StageTile(it.sessionId, it.source, personName(it), personAccount(it), it.local, showVideo = true) }
    val cameraTiles = if (people.isNotEmpty()) {
        people.map {
            StageTile(it.sessionId, VoiceVideoSource.CAMERA, it.username, it.accountId,
                local = it.sessionId == selfId,
                showVideo = (it.sessionId to VoiceVideoSource.CAMERA) in liveKeys)
        }
    } else {
        state.videoTracks.filter { it.live && it.source == VoiceVideoSource.CAMERA }
            .map { StageTile(it.sessionId, it.source, personName(it), personAccount(it), it.local, showVideo = true) }
    }
    val tiles = screenTiles + cameraTiles
    val screenLive = screenTiles.isNotEmpty()
    // A live screen share forces spotlight, mirroring the stage.
    val effectiveSpotlight = layout == VOICE_LAYOUT_SPOTLIGHT || screenLive
    val focus = voiceStageFocus(state.videoTracks, state.speakers.toList(), pinned)
    val focusTile = focus?.let { key -> tiles.firstOrNull { it.sessionId == key.sessionId && it.source == key.source } }
    val mainTile = focusTile
        ?: tiles.firstOrNull { !it.local }
        ?: tiles.firstOrNull()
    val rest = if (mainTile != null) tiles.filterNot { it === mainTile } else emptyList()
    val solo = screenTiles.isEmpty() && cameraTiles.size == 1 && people.size == 1
    val peopleCount = room.participantCount ?: people.size
    val blocked = voiceRoomJoinBlockedReason(state.snapshot, roomId, session, busy = state.pending)

    fun openChat() {
        if (channel.isEmpty()) return
        val client = fiber ?: return
        var buffer = client.buffer(channel)
        if (buffer == null || !buffer.joined) {
            client.joinChannel(channel)
            buffer = client.buffer(channel)
        }
        if (buffer != null) onOpenThread(client, buffer)
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.voice_back))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = c.textPrimary)
                Text(
                    (if (peopleCount == 1) stringResource(R.string.voice_people_one)
                    else stringResource(R.string.voice_people_count, peopleCount)) +
                        (if (state.phase == "reconnecting") " · ⚠ ${stringResource(R.string.voice_degraded)}" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                )
            }
            if (joined) {
                TextButton(
                    onClick = { layout = if (layout == VOICE_LAYOUT_GRID) VOICE_LAYOUT_SPOTLIGHT else VOICE_LAYOUT_GRID },
                    enabled = !screenLive,
                    modifier = Modifier.testTag("voiceLayoutToggle"),
                ) {
                    Text(stringResource(if (layout == VOICE_LAYOUT_GRID) R.string.voice_layout_spotlight else R.string.voice_layout_grid))
                }
            }
            IconButton(onClick = owner::refresh) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.voice_refresh))
            }
        }
        VoiceHubStatusLine(owner)
        if (!joined) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            VoicePreJoinCard(
                room = room,
                blocked = blocked,
                pending = state.pending,
                hasSession = session?.ownedByThisClient == true,
                participants = people,
                onJoin = { owner.perform { owner.join(roomId) } },
                onMove = { previous -> owner.perform { owner.join(roomId, previous) } },
                previousSession = session?.takeIf { it.ownedByThisClient }?.id,
                confirmMove = confirmMove,
                onConfirmMoveChange = { confirmMove = it },
            )
            }
        } else {
            if (solo) {
                VoiceSoloCard(
                    baseUrl = baseUrl,
                    room = room,
                    channel = channel,
                    fiberClient = fiberClient,
                )
            }
            if (tiles.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        if (state.phase == "connected") stringResource(R.string.voice_no_participants)
                        else stringResource(R.string.voice_connecting),
                        color = c.textSecondary,
                    )
                }
            } else if (effectiveSpotlight) {
                if (mainTile != null) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Grid.margin)) {
                        VoiceTile(
                            owner = owner,
                            tile = mainTile,
                            speaking = mainTile.sessionId in state.speakers,
                            onTap = { sheetAccount = mainTile.accountId },
                        )
                    }
                }
                if (rest.isNotEmpty()) {
                    LazyRow(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(rest, key = { "${it.sessionId}:${it.source}" }) { tile ->
                            Box(Modifier.width(120.dp).aspectRatio(16 / 9f)) {
                                VoiceTile(
                                    owner = owner,
                                    tile = tile,
                                    speaking = tile.sessionId in state.speakers,
                                    onTap = { sheetAccount = tile.accountId },
                                )
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(8.dp))
                }
            } else {
                val cols = voiceGridColumns(tiles.size)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = Grid.margin),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(tiles, key = { "${it.sessionId}:${it.source}" }) { tile ->
                        VoiceTile(
                            owner = owner,
                            tile = tile,
                            speaking = tile.sessionId in state.speakers,
                            onTap = { sheetAccount = tile.accountId },
                        )
                    }
                }
            }
            VoiceControlBar(
                owner = owner,
                room = room,
                channel = channel,
                isCallRoom = isCallRoom,
                calls = calls,
                onOpenChat = ::openChat,
                onOpenMore = { moreOpen = true },
                onOpenRoute = { routeOpen = true },
            )
        }
    }
    if (routeOpen) {
        AlertDialog(
            onDismissRequest = { routeOpen = false },
            title = { Text(stringResource(R.string.voice_choose_output)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.voice_route, state.route ?: stringResource(R.string.voice_android_default)))
                    state.devices.forEach { name ->
                        TextButton(onClick = { owner.selectOutput(name); routeOpen = false }) {
                            Text(name)
                        }
                    }
                    TextButton(onClick = { owner.refreshAudioRoutes(); routeOpen = false }) {
                        Text(stringResource(R.string.voice_refresh))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { routeOpen = false }) {
                    Text(stringResource(R.string.voice_confirm))
                }
            },
        )
    }
    if (moreOpen) {
        ModalBottomSheet(onDismissRequest = { moreOpen = false }) {
            VoiceMoreSheet(
                owner = owner,
                baseUrl = baseUrl,
                room = room,
                participants = people,

                onOpenAdmin = { moreOpen = false; managing = true },
                onOpenParticipant = { account ->
                    moreOpen = false
                    sheetAccount = account
                },
            )
        }
    }
    sheetAccount?.let { account ->
        val person = people.firstOrNull { it.accountId == account }
        if (person != null) {
            ModalBottomSheet(onDismissRequest = { sheetAccount = null }) {
                VoiceParticipantSheet(
                    owner = owner,
                    room = room,
                    person = person,
                    joined = joined,
                    connected = state.phase == "connected",
                    selfSessionId = selfId,
                )
            }
        } else {
            sheetAccount = null
        }
    }
}

@Composable
private fun VoicePreJoinCard(
    room: VoiceRoom,
    blocked: String?,
    pending: Boolean,
    hasSession: Boolean,
    participants: List<VoiceParticipant>,
    onJoin: () -> Unit,
    onMove: (String) -> Unit,
    previousSession: String?,
    confirmMove: Boolean,
    onConfirmMoveChange: (Boolean) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Card(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(room.name, style = MaterialTheme.typography.headlineSmall, color = c.textPrimary)
            if (room.description.isNotEmpty()) Text(room.description, color = c.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(if (room.cameraAllowed) R.string.voice_cap_camera else R.string.voice_cap_camera_off),
                    color = c.textSecondary,
                )
                Text(
                    stringResource(if (room.screenShareAllowed) R.string.voice_cap_screen else R.string.voice_cap_screen_off),
                    color = c.textSecondary,
                )
                Text(stringResource(R.string.voice_cap_capacity, room.capacity), color = c.textSecondary)
            }
            if (participants.isNotEmpty()) {
                Text(stringResource(R.string.voice_participants), color = c.textSecondary)
                participants.take(20).forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LetterAvatar(nick = p.username, size = 24.dp, modifier = Modifier.clip(CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(p.username, color = c.textPrimary)
                    }
                }
            }
            voiceBlockedText(blocked)?.let {
                Text(stringResource(it), color = c.textSecondary)
            }
            when {
                blocked == null && !pending -> if (hasSession) {
                    TextButton(
                        onClick = {
                            if (previousSession != null) onConfirmMoveChange(true) else onJoin()
                        },
                        modifier = Modifier.testTag("voiceJoinButton"),
                    ) { Text(stringResource(R.string.voice_move)) }
                } else {
                    TextButton(onClick = onJoin, modifier = Modifier.testTag("voiceJoinButton")) {
                        Text(stringResource(R.string.voice_join))
                    }
                }
                else -> TextButton(onClick = {}, enabled = false, modifier = Modifier.testTag("voiceJoinButton")) {
                    Text(stringResource(if (hasSession) R.string.voice_move else R.string.voice_join))
                }
            }
        }
    }
    if (confirmMove) {
        val previous = previousSession ?: return
        AlertDialog(
            onDismissRequest = { onConfirmMoveChange(false) },
            title = { Text(stringResource(R.string.voice_replace)) },
            text = { Text(stringResource(R.string.voice_replace_warning)) },
            confirmButton = {
                TextButton(onClick = { onConfirmMoveChange(false); onMove(previous) }) {
                    Text(stringResource(R.string.voice_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { onConfirmMoveChange(false) }) {
                    Text(stringResource(R.string.voice_cancel))
                }
            },
        )
    }
}



@Composable
private fun VoiceSoloCard(
    baseUrl: String,
    room: VoiceRoom,
    channel: String,
    fiberClient: IrcClient?,
) {
    val c = LocalFiberIrcColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    val url = remember(baseUrl) { voiceRoomInviteUrl(baseUrl) }
    val fiber = fiberClient
    val canPost = remember(fiberClient, channel) {
        val buffer = fiber?.buffer(channel)
        channel.isNotEmpty() && buffer != null && buffer.joined
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 4.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.voice_solo_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.voice_solo_body, room.name),
                color = c.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(url))
                        copied = true
                    },
                    modifier = Modifier.testTag("voiceCopyLink"),
                ) {
                    Text(
                        if (copied) stringResource(R.string.voice_copied)
                        else stringResource(R.string.voice_copy_link),
                    )
                }
                if (canPost) {
                    TextButton(
                        onClick = {
                            val client = fiber ?: return@TextButton
                            val buffer = client.buffer(channel) ?: return@TextButton
                            client.sendMessage(
                                context.getString(R.string.voice_solo_post_text, room.name, url),
                                buffer, false,
                            )
                        },
                        modifier = Modifier.testTag("voicePostInChannel"),
                    ) {
                        Text(stringResource(R.string.voice_post_in, channel))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceTile(
    owner: VoiceRoomOwner,
    tile: StageTile,
    speaking: Boolean,
    onTap: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Box(
        Modifier.fillMaxWidth().aspectRatio(16 / 9f)
            .clip(RoundedCornerShape(8.dp))
            .background(c.drawerBackground)
            .combinedClickable(onClick = onTap)
            .then(if (speaking) Modifier.border(2.dp, c.online, RoundedCornerShape(8.dp)) else Modifier)
            .testTag("voiceTile.${tile.sessionId}.${tile.source.name.lowercase()}"),
        contentAlignment = Alignment.Center,
    ) {
        if (tile.showVideo) {
            LiveKitVideoRenderer(
                owner = owner,
                sessionId = tile.sessionId,
                source = tile.source,
                mirror = tile.local && tile.source == VoiceVideoSource.CAMERA,
            )
        } else {
            LetterAvatar(nick = tile.username, size = 48.dp, modifier = Modifier.clip(CircleShape))
        }
        val badgePerson = owner.state.collectAsState().value.snapshot?.rooms
            ?.firstOrNull { room -> room.participants?.any { it.sessionId == tile.sessionId } == true }
            ?.participants?.firstOrNull { it.sessionId == tile.sessionId }
        val badgeIcon = when {
            badgePerson?.serverMuted == true -> "🔇"
            badgePerson?.deafened == true -> "🔕"
            badgePerson?.muted == true -> "🔇"
            else -> null
        }
        if (badgeIcon != null) {
            Box(
                Modifier.align(Alignment.TopStart).padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(c.background.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(badgeIcon, style = MaterialTheme.typography.labelSmall)
            }
        }
        Box(
            Modifier.align(Alignment.BottomStart).padding(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(c.background.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                tile.username + if (tile.source == VoiceVideoSource.SCREEN) " · ${stringResource(R.string.voice_screen_showing)}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = c.textPrimary,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceControlBar(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    channel: String,
    isCallRoom: Boolean,
    calls: CallCenter?,
    onOpenChat: () -> Unit,
    onOpenMore: () -> Unit,
    onOpenRoute: () -> Unit,
) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val session = state.session
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        // Mic: tap toggles mute; long-press opens the route/device picker.
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(if (state.muted) c.groupedCell else c.online)
                .combinedClickable(
                    onClick = { owner.perform { owner.setMuted(!state.muted) } },
                    onLongClick = onOpenRoute,
                )
                .testTag("voiceMic"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                contentDescription = stringResource(
                    if (state.muted) R.string.voice_unmute else R.string.voice_mute),
            )
        }
        Spacer(Modifier.width(12.dp))
        // Camera: hidden when the room forbids it; long-press switches front/back.
        if (room.cameraAllowed) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(c.groupedCell)
                    .combinedClickable(
                        onClick = {
                            owner.perform { owner.setCameraEnabled(!(session?.camera == true)) }
                        },
                        onLongClick = { owner.perform { owner.switchCamera() } },
                    )
                    .testTag("voiceRoomCamera"),
                contentAlignment = Alignment.Center,
            ) {
                if (state.cameraBusy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        if (session?.camera == true) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                        contentDescription = stringResource(
                            if (session?.camera == true) R.string.voice_camera_turn_off
                            else R.string.voice_camera_turn_on),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        // Chat: only when the room links a text channel.
        if (channel.isNotEmpty()) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(c.groupedCell)
                    .combinedClickable(onClick = onOpenChat)
                    .testTag("voiceChat"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Chat, contentDescription = stringResource(R.string.voice_open_channel, channel))
            }
            Spacer(Modifier.width(12.dp))
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(c.groupedCell)
                .combinedClickable(onClick = onOpenMore)
                .testTag("voiceMore"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.voice_more_actions))
        }
        Spacer(Modifier.width(12.dp))
        // Leave (red; call rooms: End call).
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(c.error)
                .combinedClickable(onClick = {
                    if (isCallRoom) calls?.hangUp() else owner.perform { owner.leave() }
                })
                .testTag("voiceLeave"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.CallEnd,
                contentDescription = stringResource(
                    if (isCallRoom) R.string.voice_end_call else R.string.voice_leave),
                tint = c.background,
            )
        }
    }
    if (!voiceUnmuteAllowed(state.muted, state.phase == "connected", state.deafened,
            session?.serverMuted == true, session?.canSpeak == true)) {
        // The mic circle stays tappable so the denial surfaces as an error, mirroring the dock.
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceMoreSheet(
    owner: VoiceRoomOwner,
    baseUrl: String,
    room: VoiceRoom,
    participants: List<VoiceParticipant>,
    onOpenAdmin: () -> Unit,
    onOpenParticipant: (String) -> Unit,
) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    LazyColumn(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen),
                    modifier = Modifier.weight(1f),
                )
                Switch(state.deafened, onCheckedChange = { owner.perform { owner.setDeafened(it) } })
            }
        }
        item { VoiceSettingsContent(owner) }
        item {
            Text(stringResource(R.string.voice_participants), style = MaterialTheme.typography.titleMedium)
        }
        if (participants.isEmpty()) {
            item { Text(stringResource(R.string.voice_no_participants), color = c.textSecondary) }
        } else {
            items(participants, key = { it.sessionId }) { p ->
                Row(
                    Modifier.fillMaxWidth().combinedClickable(onClick = { onOpenParticipant(p.accountId) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LetterAvatar(nick = p.username, size = 28.dp, modifier = Modifier.clip(CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(p.username, color = c.textPrimary, modifier = Modifier.weight(1f))
                    if (p.serverMuted) Text("🔇", color = c.textSecondary)
                    else if (p.deafened) Text("🔕", color = c.textSecondary)
                    else if (p.muted) Text("🔇", color = c.textSecondary)
                }
            }
        }
        if (room.canManage) {
            item {
                TextButton(onClick = onOpenAdmin) {
                    Text(stringResource(R.string.voice_edit_room))
                }
            }
            item {
                TextButton(onClick = onOpenAdmin) {
                    Text(stringResource(R.string.voice_members))
                }
            }
        }
        if (room.canManage || room.canModerate) {
            item {
                Text(
                    stringResource(R.string.voice_manage_confirmation),
                    color = c.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            val ctx = context
            TextButton(onClick = {
                LinkOpener.open(ctx, "${baseUrl.trimEnd('/')}/support", true)
            }) { Text(stringResource(R.string.voice_report)) }
        }
    }
}

@Composable
private fun VoiceParticipantSheet(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    person: VoiceParticipant,
    joined: Boolean,
    connected: Boolean,
    selfSessionId: String?,
) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val mayAdjust = joined && connected && person.sessionId != selfSessionId
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LetterAvatar(nick = person.username, size = 36.dp, modifier = Modifier.clip(CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(person.username, style = MaterialTheme.typography.titleMedium)
        }
        Text(
            when {
                person.serverMuted -> stringResource(R.string.voice_server_muted)
                person.deafened -> stringResource(R.string.voice_deafen)
                person.muted -> stringResource(R.string.voice_muted)
                else -> stringResource(R.string.voice_speaking)
            },
            color = c.textSecondary,
        )
        if (mayAdjust) {
            val gain = state.participantVolumes[person.accountId] ?: 1f
            Text(stringResource(R.string.voice_participant_volume, person.username, (gain * 100).toInt()))
            Slider(
                value = gain,
                onValueChange = { owner.setParticipantVolume(person.accountId, it) },
                valueRange = 0f..2f,
                modifier = Modifier.testTag("voiceParticipantVolume"),
            )
            TextButton(onClick = { owner.resetParticipantVolume(person.accountId) }) {
                Text(stringResource(R.string.voice_reset_volume))
            }
        }
        if (room.canModerate) VoiceModeration(owner, room.id, person.accountId)
    }
}

/**
 * The audio settings rows moved from the old `VoiceAudioScreen` into the More sheet (and the
 * rooms-list gear dialog): receive volume, audio quality, membership sounds, routes, mic test.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsContent(owner: VoiceRoomOwner) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) owner.refreshAudioRoutes()
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.voice_settings), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.voice_volume))
        Slider(value = state.volume, onValueChange = owner::setVolume)
        Text(stringResource(R.string.voice_profile))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceAudioProfile.entries.forEach { profile ->
                FilterChip(
                    selected = state.profile == profile,
                    onClick = { owner.perform { owner.setProfile(profile) } },
                    label = {
                        Text(stringResource(when (profile) {
                            VoiceAudioProfile.SPEECH -> R.string.voice_profile_speech
                            VoiceAudioProfile.NATURAL -> R.string.voice_profile_natural
                            VoiceAudioProfile.MUSIC -> R.string.voice_profile_music
                        }))
                    },
                )
            }
        }
        Text(stringResource(R.string.voice_profile_explanation), color = c.textSecondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.voice_membership_sounds), modifier = Modifier.weight(1f))
            Switch(checked = state.membershipSounds, onCheckedChange = owner::setMembershipSounds)
        }
        Text(stringResource(R.string.voice_route, state.route ?: stringResource(R.string.voice_android_default)))
        FlowRow { state.devices.forEach { name -> TextButton(onClick = { owner.selectOutput(name) }) { Text(name) } } }
        Text(
            stringResource(R.string.voice_microphone_route, state.route ?: stringResource(R.string.voice_android_default)),
        )
        Text(stringResource(R.string.voice_microphone_follows_route), color = c.textSecondary)
        val micReason = when {
            state.session?.ownedByThisClient != true || state.phase != "connected" -> R.string.voice_test_join
            !state.muted -> R.string.voice_test_mute
            state.deafened -> R.string.voice_test_undeafen
            !owner.hasMicrophonePermission -> R.string.voice_test_permission
            else -> null
        }
        if (state.micLevel != null) {
            LinearProgressIndicator(
                progress = { state.micLevel ?: 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.voice_test_duration))
            TextButton(onClick = owner::stopMicrophoneTest) { Text(stringResource(R.string.voice_test_stop)) }
        } else {
            TextButton(onClick = owner::testMicrophone, enabled = micReason == null && owner.canTestMicrophone) {
                Text(stringResource(R.string.voice_test_microphone))
            }
        }
        micReason?.let { Text(stringResource(it), color = c.textSecondary) }
        if (!owner.hasMicrophonePermission) TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")))
        }) { Text(stringResource(R.string.voice_allow_microphone)) }
        if (Build.VERSION.SDK_INT >= 31) TextButton(onClick = {
            bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }) { Text(stringResource(R.string.voice_bluetooth)) }
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }) { Text(stringResource(R.string.voice_notifications)) }
        Text(stringResource(R.string.voice_notification_privacy), color = c.textSecondary)
    }
}


