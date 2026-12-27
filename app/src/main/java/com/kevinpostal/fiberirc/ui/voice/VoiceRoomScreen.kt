package com.kevinpostal.fiberirc.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallCenter
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcSessionManager
import com.kevinpostal.fiberirc.data.irc.IrcState
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.voice.VOICE_LOW_WINDOW_DP
import com.kevinpostal.fiberirc.data.voice.VOICE_SIDE_BUTTON_DP
import com.kevinpostal.fiberirc.data.voice.VOICE_SIDE_GAP_DP
import com.kevinpostal.fiberirc.data.voice.VOICE_SIDE_HEADING_DP
import com.kevinpostal.fiberirc.data.voice.VoiceAudioProfile
import com.kevinpostal.fiberirc.data.voice.VoiceParticipant
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomKind
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceVideoSource
import com.kevinpostal.fiberirc.data.voice.VoiceWatchState
import com.kevinpostal.fiberirc.data.voice.humanCount
import com.kevinpostal.fiberirc.data.voice.humans
import com.kevinpostal.fiberirc.data.voice.seatCapacity
import com.kevinpostal.fiberirc.data.voice.voiceGridColumns
import com.kevinpostal.fiberirc.data.voice.voiceGridRows
import com.kevinpostal.fiberirc.data.voice.voiceRoomInviteUrl
import com.kevinpostal.fiberirc.data.voice.voiceRoomJoinBlockedReason
import com.kevinpostal.fiberirc.data.voice.voiceSideFit
import com.kevinpostal.fiberirc.data.voice.voiceStageFocus
import com.kevinpostal.fiberirc.ui.actions.ActionSheet
import com.kevinpostal.fiberirc.ui.actions.SheetAction
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.data.voice.mayPublish
import com.kevinpostal.fiberirc.data.voice.maySpeakNow
import com.kevinpostal.fiberirc.data.voice.VideoTileKey
import com.kevinpostal.fiberirc.ui.shell.VoiceTalkButton
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavDoneButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.shell.VoiceAdminPage
import com.kevinpostal.fiberirc.ui.shell.VoiceAdministration
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import io.livekit.android.renderer.TextureViewRenderer
import kotlinx.coroutines.delay

/** IRC channel on the IRC Fiber home network, or '' when none (mirrors `VOICE_CHANNEL_RE`). */
private val VOICE_CHANNEL_RE = Regex("^[#&][^\\s,\\u0007:]{1,49}$")

internal fun validVoiceChannel(value: String): String =
    if (VOICE_CHANNEL_RE.matches(value)) value else ""

/**
 * Never send a linked room action to an unrelated IRC network.
 */
internal fun fiberVoiceClient(manager: IrcSessionManager): IrcClient? {
    val known = manager.networkInfos.value
    var fallback: IrcClient? = null
    for (client in manager.clients.value) {
        val info = known.firstOrNull { it.id == client.settings.networkId }
        if (!(info?.host ?: client.settings.host).equals("irc.ircfiber.com", true)) continue
        if (info?.systemManaged == true) return client
        if (fallback == null || fallback.state != IrcState.CONNECTED && client.state == IrcState.CONNECTED) fallback = client
    }
    return fallback
}

private const val VOICE_LAYOUT_GRID = "grid"
private const val VOICE_LAYOUT_SPOTLIGHT = "spotlight"

/**
 * A LiveKit video track rendered in a tile (added on attach, removed on dispose). The track is looked up again
 * whenever the owner reports another track object for this person and source, so a tile composed before its
 * track arrived, or kept while the person shared again, never stays on nothing or on the track that ended.
 */
@Composable
fun LiveKitVideoRenderer(
    owner: VoiceRoomOwner,
    sessionId: String,
    source: VoiceVideoSource,
    mirror: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val voice by owner.state.collectAsState()
    val liveSession = voice.session?.id
    val renderer = remember(context, liveSession) {
        TextureViewRenderer(context).also { owner.initVideoRenderer(it) }
    }
    DisposableEffect(renderer) {
        onDispose { runCatching { renderer.release() } }
    }
    val published = voice.videoTracks.firstOrNull { it.sessionId == sessionId && it.source == source }?.track
    val track = remember(sessionId, source, renderer, published) { owner.videoTrackFor(sessionId, source) }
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
    /** Who it shows; null for a track whose publisher left the roster. */
    val person: VoiceParticipant?,
    val local: Boolean,
    val showVideo: Boolean,
) {
    val key: String get() = "$sessionId:$source"
}

/** A page pushed over the room. */
internal sealed interface RoomPage {
    data object Preferences : RoomPage
    data object Participants : RoomPage
    data object Chat : RoomPage
    data class Participant(val person: VoiceParticipant) : RoomPage
    data class Admin(val start: VoiceAdminPage) : RoomPage
}

/** True in a low window (a phone on its side), by the window's height whichever way the device is held. */
@Composable
internal fun voiceWindowIsLow(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < VOICE_LOW_WINDOW_DP.dp

/**
 * A voice room (`VoiceRoomViewController`): its name and people over the pre-join card until joined, then over the video
 * stage and the control bar. Call rooms show the other party's nick and Leave becomes End call. In a low window the
 * joined room gives the stage the whole height: the bars above it and the film strip go, and the buttons stand in a
 * column beside it ([RoomFrame]).
 */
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
    var layout by rememberSaveable { mutableStateOf(VOICE_LAYOUT_GRID) }
    var pages by remember(roomId) { mutableStateOf(emptyList<RoomPage>()) }
    var moreOpen by remember { mutableStateOf(false) }
    var lastPanel by remember(roomId) { mutableStateOf<RoomPage>(RoomPage.Participants) }
    val back = { pages = pages.dropLast(1) }
    val push = { page: RoomPage ->
        if (page == RoomPage.Chat || page == RoomPage.Participants) lastPanel = page
        pages = pages + page
    }
    when (val page = pages.lastOrNull()) {
        null -> Unit
        RoomPage.Preferences -> return VoiceAudioPreferencesScreen(owner, back)
        RoomPage.Participants, RoomPage.Chat -> Unit
        is RoomPage.Participant -> return VoiceParticipantScreen(owner, roomId, page.person, back, fiberClient)
        is RoomPage.Admin -> return VoiceAdministration(owner, page.start, back)
    }

    val c = LocalFiberIrcColors.current
    val room = state.snapshot?.rooms?.firstOrNull { it.id == roomId }
    val call = calls?.active?.collectAsState()?.value?.takeIf { it.roomId == roomId }
    val title = when {
        room == null -> stringResource(R.string.voice_audio)
        room.kind == VoiceRoomKind.CALL -> call?.nick ?: room.name
        else -> room.name
    }
    val session = state.session
    val joined = room != null && session?.ownedByThisClient == true && session.roomId == roomId
    val people = when (val count = room?.humanCount()) {
        null -> stringResource(R.string.voice_restricted)
        1 -> stringResource(R.string.voice_people_one)
        else -> stringResource(R.string.voice_people_count, count)
    } + if (state.phase == "reconnecting") " ⚠" else ""
    val channel = validVoiceChannel(room?.textChannel.orEmpty())
    fun openChat() {
        val client = fiberClient ?: return
        var buffer = client.buffer(channel)
        if (buffer == null || !buffer.joined) {
            client.joinChannel(channel)
            buffer = client.buffer(channel)
        }
        if (buffer != null) onOpenThread(client, buffer)
    }

    if (room == null || !joined) {
        Column(modifier.fillMaxSize().background(c.groupedBackground)) {
            NavBar(title, leading = { NavBackButton(onBack) })
            RoomHeading(title, people.takeIf { room != null })
            VoiceHubStatusLine(owner, Modifier.padding(horizontal = Grid.margin).padding(top = Grid.unit))
            if (room == null) {
                Text(
                    stringResource(R.string.voice_missing_room),
                    color = c.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = Grid.margin).padding(top = Grid.unit),
                )
            } else {
                VoicePreJoin(owner, room, channel, onOpenChannel = ::openChat, modifier = Modifier.weight(1f), onBack = onBack, push = push)
            }
        }
        return
    }

    val low = voiceWindowIsLow()
    val plan = stagePlan(owner, room, spotlight = layout == VOICE_LAYOUT_SPOTLIGHT)
    val onOpen = { person: VoiceParticipant -> push(RoomPage.Participant(person)) }
    RoomFrame(
        low = low,
        // Low, the room draws no bar of its own into the status bar, and nothing may sit under a camera cut-out
        // at the side, the gesture bar or the keyboard.
        modifier = modifier.fillMaxSize().background(c.groupedBackground)
            .then(if (low) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier),
        top = {
            if (!low) {
                NavBar(title, leading = { NavBackButton(onBack) })
                RoomHeading(title, people) {
                    SegmentedControl(
                        options = listOf(stringResource(R.string.voice_layout_grid), stringResource(R.string.voice_layout_spotlight)),
                        selectedIndex = if (layout == VOICE_LAYOUT_SPOTLIGHT) 1 else 0,
                        onSelect = { layout = if (it == 1) VOICE_LAYOUT_SPOTLIGHT else VOICE_LAYOUT_GRID },
                        modifier = Modifier.padding(top = 2.dp).testTag("voiceLayout"),
                    )
                }
            }
            VoiceHubStatusLine(owner, Modifier.padding(horizontal = Grid.margin).padding(top = Grid.unit))
            if (!low) Row {
                TextButton(onClick = { push(lastPanel) }) { Text(if (lastPanel == RoomPage.Chat) channel else "People") }
                if (room.watch != null && plan.watch == null) TextButton(onClick = { owner.pin(null) }) { Text("Show video") }
            }
            VoiceTalkButton(owner)
        },
        stage = {
            VoiceBubbles(room, fiberClient) { push(RoomPage.Chat) }
            VoiceStage(
                owner = owner,
                room = room,
                plan = plan,
                title = title,
                channel = channel,
                baseUrl = baseUrl,
                fiberClient = fiberClient,
                filmStrip = !low,
                onOpen = onOpen,
                modifier = Modifier.fillMaxSize().padding(top = if (low) 0.dp else Grid.gutter),
            )
        },
        controls = {
            if (low) {
                VoiceSideColumn(owner, room, title, people, channel, calls, plan, onBack, { push(RoomPage.Chat) }, { moreOpen = true }, { push(RoomPage.Preferences) }, onOpen)
            } else {
                VoiceControlBar(owner, room, channel, calls, { push(RoomPage.Chat) }, onOpenMore = { moreOpen = true }, onOpenDevices = { push(RoomPage.Preferences) })
            }
        },
    )
    if (moreOpen) VoiceMore(owner, state, room, title, baseUrl, onOpen = push, onDismiss = { moreOpen = false })
    when (pages.lastOrNull()) {
        RoomPage.Participants -> PageSheet(back) {
            VoiceParticipantsScreen(owner, roomId, onOpen, back, fiberClient, baseUrl)
        }
        RoomPage.Chat -> PageSheet(back) { VoiceChat(room, fiberClient, back) { back(); openChat() } }
        else -> Unit
    }
}

/** The room's name over its people count, and under them whatever [below] adds (the layout switch once joined). */
@Composable
private fun RoomHeading(title: String, people: String?, below: @Composable () -> Unit = {}) {
    val c = LocalFiberIrcColors.current
    Column(Modifier.fillMaxWidth().padding(start = Grid.margin, end = Grid.margin, top = Grid.gutter)) {
        Text(title, color = c.heading, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (people != null) Text(people, color = c.textSecondary, style = MaterialTheme.typography.bodyMedium)
        below()
    }
}

/**
 * The joined room's three parts in their places. Usually a column: [top], the [stage] in what is left, [controls]
 * at the bottom. In a [low] window the stage has the full height (under [top], which is then only a status line)
 * and [controls] is a column at its side. The stage is the same child either way, so turning the phone moves what
 * it shows, a playing video included, without building it anew.
 */
@Composable
private fun RoomFrame(
    low: Boolean,
    modifier: Modifier,
    top: @Composable ColumnScope.() -> Unit,
    stage: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Column(content = top)
            Box(propagateMinConstraints = true) { stage() }
            Box { controls() }
        },
    ) { (topBox, stageBox, controlsBox), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val side = if (low) controlsBox.measure(loose) else null
        val width = constraints.maxWidth - (side?.width ?: 0)
        val above = topBox.measure(loose.copy(maxWidth = width))
        val below = if (low) null else controlsBox.measure(loose)
        val stageHeight = (constraints.maxHeight - above.height - (below?.height ?: 0)).coerceAtLeast(0)
        val middle = stageBox.measure(Constraints.fixed(width.coerceAtLeast(0), stageHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            above.placeRelative(0, 0)
            middle.placeRelative(0, above.height)
            side?.placeRelative(width, 0)
            below?.placeRelative(0, above.height + middle.height)
        }
    }
}

/** The pre-join card (`reloadPrejoin`): the room's name, description, capabilities and people, then Join and its channel. */
@Composable
private fun VoicePreJoin(owner: VoiceRoomOwner, room: VoiceRoom, channel: String, onOpenChannel: () -> Unit, modifier: Modifier,
                         onBack: () -> Unit, push: (RoomPage) -> Unit) {
    val c = LocalFiberIrcColors.current
    val state by owner.state.collectAsState()
    val blocked = voiceRoomJoinBlockedReason(state.snapshot, room.id, state.session, busy = state.pending)
    val people = room.humans()
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(Grid.margin)
            .padding(bottom = LocalBottomBarInset.current),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(room.name, color = c.heading, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Normal)
        if (room.description.isNotEmpty()) Text(room.description, color = c.textSecondary, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.gutter), verticalArrangement = Arrangement.spacedBy(Grid.unit)) {
            CapabilityChip(stringResource(if (room.cameraAllowed) R.string.voice_cap_camera else R.string.voice_cap_camera_off), room.cameraAllowed)
            CapabilityChip(
                stringResource(if (room.screenShareAllowed) R.string.voice_cap_screen else R.string.voice_cap_screen_off),
                room.screenShareAllowed,
            )
            CapabilityChip(stringResource(R.string.voice_cap_capacity, room.seatCapacity()), true)
        }
        if (people.isNotEmpty()) {
            Text(
                people.take(5).joinToString(", ") { it.username } + if (people.size > 5) " +${people.size - 5}" else "",
                color = c.textSecondary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("voiceParticipants"),
            )
        }
        voiceBlockedText(blocked)?.let { Text(stringResource(it), color = c.error, style = MaterialTheme.typography.bodyMedium) }
        VoiceJoin(owner, room.id) { join ->
            LinkButton(stringResource(R.string.voice_join), Modifier.testTag("voiceJoinButton"), enabled = blocked == null, onClick = join)
        }
        if (channel.isNotEmpty()) {
            LinkButton(stringResource(R.string.voice_open_channel, channel), Modifier.testTag("voiceOpenChannel"), onClick = onOpenChannel)
        }
        LinkButton("Other rooms", onClick = onBack)
        if (state.snapshot?.canManage == true) {
            LinkButton("New room") { push(RoomPage.Admin(VoiceAdminPage.Editor(null))) }
            if (room.canManage) LinkButton("Edit room") { push(RoomPage.Admin(VoiceAdminPage.Editor(room.id))) }
        }
        if (room.canModerate) {
            var unban by remember(room.id) { mutableStateOf(false) }
            LinkButton("Unban by account UUID") { unban = true }
            if (unban) VoiceUnban(owner, room) { unban = false }
            room.participants.orEmpty().filter { it.accountId != owner.accountId }.forEach { person ->
                LinkButton("Moderate "+person.username) { push(RoomPage.Participant(person)) }
            }
        }
        VoicePreflight(owner, room.cameraAllowed)
    }
}

@Composable
private fun VoiceUnban(owner: VoiceRoomOwner, room: VoiceRoom, dismiss: () -> Unit) {
    var draft by remember(room.id) { mutableStateOf("") }
    val id = draft.trim().lowercase()
    val valid = id.length == 36 && id != owner.accountId &&
        runCatching { java.util.UUID.fromString(id).toString() == id }.getOrDefault(false) &&
        room.participants.orEmpty().none { it.accountId == id }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Unban by account UUID") },
        text = {
            OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.voice_account_id)) },
                isError = draft.isNotBlank() && !valid)
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.voice_cancel)) } },
        confirmButton = {
            TextButton(onClick = { owner.moderate(room.id, id, "unban"); dismiss() }, enabled = valid && room.canModerate) {
                Text(stringResource(R.string.voice_mod_unban))
            }
        },
    )
}

/** Joins a room from [content]'s button, asking first when that ends the account's session here or elsewhere. */
@Composable
internal fun VoiceJoin(owner: VoiceRoomOwner, roomId: String, content: @Composable (join: () -> Unit) -> Unit) {
    val session = owner.state.collectAsState().value.session
    var asking by remember(roomId, session?.id) { mutableStateOf(false) }
    content { if (session == null) owner.joinRoom(roomId, null) else asking = true }
    if (!asking || session == null) return
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.voice_replace)) },
        text = {
            val rooms = owner.state.collectAsState().value.snapshot?.rooms.orEmpty()
            val from = rooms.firstOrNull { it.id == session.roomId }?.name ?: session.roomId
            val to = rooms.firstOrNull { it.id == roomId }?.name ?: roomId
            AlertMessage((if (session.ownedByThisClient) "Move from " else "Replace the other device’s session in ") +
                "$from and join $to?\nSession: "+session.id)
        },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                owner.joinRoom(roomId, session.id)
            }) { Text(stringResource(R.string.voice_confirm)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.voice_cancel)) } },
    )
}

/** One capability of the room, wrapping onto a second line instead of clipping. */
@Composable
private fun CapabilityChip(text: String, on: Boolean) {
    val c = LocalFiberIrcColors.current
    Text(
        text,
        color = if (on) c.textPrimary else c.textSecondary,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.border(1.dp, c.border, RoundedCornerShape(10.dp)).padding(horizontal = Grid.gutter, vertical = 1.dp),
    )
}

/**
 * What the joined stage shows: every tile, the room's synced video while there is one, the tile for the main place
 * and whether that place is a spotlight ([split]) or one of a grid.
 */
private class StagePlan(val tiles: List<StageTile>, val watch: VoiceWatchState?, val main: StageTile?, val split: Boolean) {
    /** The tiles beside the main place: the film strip's, and in a low window the side column's. */
    val rest: List<StageTile>
        get() = when {
            watch != null -> tiles
            split -> tiles.filter { it !== main }
            else -> emptyList()
        }
    val alone: Boolean get() = watch == null && tiles.none { !it.local }
}

/**
 * The stage's tiles (`reloadStage`): everyone else, and your own camera while it is on. A live screen share is always
 * in the spotlight. The room's synced video takes the main place while there is one, with every tile beside it. The
 * server browser's bot is no person: it has no camera tile, and its screen share is the browser's tile.
 */
@Composable
private fun stagePlan(owner: VoiceRoomOwner, room: VoiceRoom, spotlight: Boolean): StagePlan {
    val state by owner.state.collectAsState()
    val people = room.participants.orEmpty()
    val live = state.videoTracks.filter { it.live }
    val you = stringResource(R.string.voice_you)
    val unknown = stringResource(R.string.voice_unknown)
    val screens = live.filter { it.source == VoiceVideoSource.SCREEN }.map { track ->
        val person = people.firstOrNull { it.sessionId == track.sessionId }
        StageTile(track.sessionId, track.source, person?.username ?: if (track.local) you else unknown, person, track.local, showVideo = true)
    }
    val cameras = room.humans().map { person ->
        StageTile(
            person.sessionId, VoiceVideoSource.CAMERA, person.username, person,
            local = person.sessionId == state.session?.id,
            showVideo = live.any { it.sessionId == person.sessionId && it.source == VoiceVideoSource.CAMERA },
        )
    }.filter { !it.local || it.showVideo }
    val tiles = screens + cameras
    val pin = tiles.firstOrNull { it.sessionId == state.pin?.sessionId && it.source == state.pin?.source }
    val focus = voiceStageFocus(live, state.speakers.toList(), state.pin)
    val main = pin ?: screens.firstOrNull() ?: tiles.firstOrNull { it.sessionId in state.speakers && !it.local }
        ?: tiles.firstOrNull { it.sessionId == focus?.sessionId && it.source == focus.source } ?: tiles.firstOrNull()
    return StagePlan(tiles, room.watch.takeIf { pin == null }, main, split = (pin != null || spotlight || screens.isNotEmpty()) && tiles.size > 1)
}

/** One tile, on the stage or beside it: the shared browser for its bot's picture, the person's tile for everyone else. */
@Composable
private fun StageTileView(owner: VoiceRoomOwner, room: VoiceRoom, tile: StageTile, onOpen: (VoiceParticipant) -> Unit) {
    val state by owner.state.collectAsState()
    val tileKey = VideoTileKey(tile.sessionId, tile.source)
    val pinned = state.pin == tileKey
    Box(Modifier.fillMaxSize()) {
        if (tile.person?.bot == true) {
            VoiceBrowserTile(owner, tile.sessionId, room.browser, controls = pinned || state.pin == null && room.watch == null)
        } else {
            val opens = tile.person?.takeIf { !tile.local && it.accountId != owner.accountId }
            VoiceTile(owner, tile, speaking = tile.sessionId in state.speakers, onTap = opens?.let { { onOpen(it) } })
        }
        Text(if (pinned) "Unpin" else "Pin", color = Color.White, modifier = Modifier.align(Alignment.TopEnd)
            .background(Color.Black.copy(alpha = .7f)).clickable { owner.pin(if (pinned) null else tileKey) }.padding(8.dp))
        if (tile.source == VoiceVideoSource.SCREEN && tile.sessionId in state.shareAudio) {
            SharedAudio(owner, Modifier.align(if (tile.person?.bot == true) Alignment.TopStart else Alignment.BottomEnd))
        }
    }
}

/**
 * The joined room's stage: the synced video, the spotlight tile or the grid of everyone, or the invite card while
 * there is nobody. The tiles beside the main place follow in a film strip, unless the caller shows them itself
 * ([filmStrip] false: the low layout's side column).
 */
@Composable
private fun VoiceStage(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    plan: StagePlan,
    title: String,
    channel: String,
    baseUrl: String,
    fiberClient: IrcClient?,
    filmStrip: Boolean,
    onOpen: (VoiceParticipant) -> Unit,
    modifier: Modifier,
) {
    val state by owner.state.collectAsState()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Grid.gutter)) {
        val watch = plan.watch
        val main = plan.main
        if (watch != null) {
            // Edge to edge: YouTube needs 356 points of width, which a narrow phone only just has.
            Box(Modifier.weight(1f).fillMaxWidth().testTag("voiceStage")) { VoiceWatchTile(owner, room, watch, baseUrl) }
        } else {
            if (plan.alone) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (state.phase == "connecting") Text(stringResource(R.string.voice_connecting), color = LocalFiberIrcColors.current.textSecondary)
                    // A private call is between two people: nobody else is invited to it.
                    else if (room.kind != VoiceRoomKind.CALL) VoiceSoloCard(title, channel, baseUrl, fiberClient)
                }
            }
            if (main != null && plan.split) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Grid.gutter).testTag("voiceStage")) {
                    key(main.key) { StageTileView(owner, room, main, onOpen) }
                }
            } else if (main != null) {
                TileGrid(plan.tiles.size, Modifier.weight(1f).fillMaxWidth().padding(horizontal = Grid.gutter).testTag("voiceStage")) {
                    for (t in plan.tiles) key(t.key) { StageTileView(owner, room, t, onOpen) }
                }
            }
        }
        if (filmStrip && plan.rest.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().height(FILMSTRIP_HEIGHT + Grid.gutter).padding(horizontal = Grid.gutter),
                horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
            ) {
                items(plan.rest, key = { it.key }) { t ->
                    Box(Modifier.size(FILMSTRIP_WIDTH, FILMSTRIP_HEIGHT)) { StageTileView(owner, room, t, onOpen) }
                }
            }
        }
    }
}

private val FILMSTRIP_WIDTH = 120.dp
private val FILMSTRIP_HEIGHT = 67.5.dp

/** [count] 16:9 tiles as large as fit the space, centred in it (`VoiceStageView`). */
@Composable
private fun TileGrid(count: Int, modifier: Modifier, tiles: @Composable () -> Unit) {
    Layout(tiles, modifier) { measurables, constraints ->
        val columns = voiceGridColumns(count)
        val rows = voiceGridRows(count)
        var width = constraints.maxWidth / columns
        var height = width * 9 / 16
        if (height * rows > constraints.maxHeight) {
            height = constraints.maxHeight / rows
            width = height * 16 / 9
        }
        val left = (constraints.maxWidth - width * columns) / 2
        val top = (constraints.maxHeight - height * rows) / 2
        val placeables = measurables.map { it.measure(Constraints.fixed(width, height)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEachIndexed { i, p -> p.place(left + i % columns * width, top + i / columns * height) }
        }
    }
}

/** The invite card while nobody else is here: copy the link, or post it in the room's channel. */
@Composable
private fun VoiceSoloCard(title: String, channel: String, baseUrl: String, fiberClient: IrcClient?) {
    val c = LocalFiberIrcColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val url = remember(baseUrl) { voiceRoomInviteUrl(baseUrl) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.voice_solo_title), color = c.heading, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.voice_solo_body, title),
            color = c.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("voiceSoloBody"),
        )
        LinkButton(stringResource(if (copied) R.string.voice_copied else R.string.voice_copy_link), Modifier.testTag("voiceCopyLink")) {
            clipboard.setText(AnnotatedString(url))
            copied = true
        }
        val buffer = fiberClient?.buffer(channel)
        if (channel.isNotEmpty() && fiberClient != null && buffer != null && fiberClient.writable(buffer)) {
            LinkButton(stringResource(R.string.voice_post_in, channel), Modifier.testTag("voicePostInChannel")) {
                if (fiberClient.writable(buffer)) {
                    fiberClient.sendMessage(context.getString(R.string.voice_solo_post_text, title, url), buffer, false)
                }
            }
        }
    }
}

/** One stage tile (`VoiceTileView`): the video while live, else the avatar; the name bottom-left, the mute mark top-left, a ring on the speaker. */
@Composable
private fun VoiceTile(owner: VoiceRoomOwner, tile: StageTile, speaking: Boolean, onTap: (() -> Unit)?) {
    val c = LocalFiberIrcColors.current
    val shape = RoundedCornerShape(12.dp)
    val name = if (tile.source == VoiceVideoSource.SCREEN) stringResource(R.string.voice_screen_tile, tile.username) else tile.username
    Box(
        Modifier
            .fillMaxSize()
            .clip(shape)
            .background(c.inputArea)
            .then(if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap) else Modifier)
            .then(if (speaking) Modifier.border(2.dp, c.online, shape) else Modifier)
            .testTag("voiceTile.${tile.sessionId}.${tile.source.name.lowercase()}")
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (tile.showVideo) {
            LiveKitVideoRenderer(owner, tile.sessionId, tile.source, mirror = tile.local && tile.source == VoiceVideoSource.CAMERA)
        } else {
            LetterAvatar(tile.username, 56.dp, shape = CircleShape)
        }
        val quality = owner.state.collectAsState().value.quality[tile.sessionId]
        val person = tile.person
        if (person != null && (person.serverMuted || person.muted || person.deafened)) {
            Icon(
                if (person.serverMuted) Icons.Filled.MicOff else Icons.Outlined.MicOff,
                contentDescription = stringResource(if (person.serverMuted) R.string.voice_server_muted else R.string.voice_muted_short),
                tint = if (person.serverMuted) c.error else c.textSecondary,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp),
            )
        }
        Text(
            if (quality == null) name else "$name · $quality",
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .clip(Corners.field)
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 4.dp),
        )
    }
}

/** One control: a capsule with link text, or a red one. The text shrinks before it clips. */
@Composable
private fun ControlCapsule(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    destructive: Boolean = false,
) {
    val c = LocalFiberIrcColors.current
    Box(
        modifier
            .height(Grid.tapTarget)
            .clip(Corners.capsule)
            .background(if (destructive) c.error else c.inputArea)
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = Grid.unit),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (destructive) Color.White else if (enabled) c.link else c.textTertiary,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 17.sp),
        )
    }
}

/** The joined control bar: the room's controls in a row along the bottom. */
@Composable
private fun VoiceControlBar(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    channel: String,
    calls: CallCenter?,
    onOpenChat: () -> Unit,
    onOpenMore: () -> Unit,
    onOpenDevices: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Grid.margin, vertical = Grid.gutter)
            .padding(bottom = LocalBottomBarInset.current),
        horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
    ) {
        VoiceControls(owner, room, channel, calls, onOpenChat, onOpenMore, onOpenDevices, slot = Modifier.weight(1f))
    }
}

/** How many controls [VoiceControls] puts out for this room. */
private fun voiceControlCount(room: VoiceRoom, channel: String): Int =
    3 + (if (room.cameraAllowed) 1 else 0) + (if (channel.isNotEmpty()) 1 else 0)

/** The joined room's controls, each laid out by [slot]: Mute, Camera, Chat, More, and Leave or End call. */
@Composable
private fun VoiceControls(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    channel: String,
    calls: CallCenter?,
    onOpenChat: () -> Unit,
    onOpenMore: () -> Unit,
    onOpenDevices: () -> Unit,
    slot: Modifier,
) {
    val state by owner.state.collectAsState()
    val camera = state.session?.camera == true
    val call = room.kind == VoiceRoomKind.CALL
    // Held, the microphone opens its route and test.
    ControlCapsule(
        if (state.micBusy) "Cancel" else if (state.muted && state.media.pushToTalk) "Arm" else stringResource(if (state.muted) R.string.voice_control_unmute else R.string.voice_control_mute),
        if (state.micBusy) "Cancel microphone request" else stringResource(if (state.muted) R.string.voice_unmute else R.string.voice_mute),
        onClick = { owner.perform { owner.setMuted(state.micBusy || !state.muted) } },
        onLongClick = onOpenDevices,
        enabled = state.micBusy || !state.muted || state.maySpeakNow() && !state.deafened,
        modifier = slot.testTag("voiceMic"),
    )
    // Absent where the room forbids cameras. Held, it switches between front and back.
    if (room.cameraAllowed) {
        if (state.cameraBusy) {
            ControlCapsule("Cancel", "Cancel camera request", { owner.perform { owner.setCameraEnabled(false) } }, slot)
        } else {
            ControlCapsule(
                stringResource(if (camera) R.string.voice_control_stop_video else R.string.voice_control_camera),
                stringResource(if (camera) R.string.voice_camera_turn_off else R.string.voice_camera_turn_on),
                onClick = { owner.perform { owner.setCameraEnabled(!camera) } },
                onLongClick = { owner.perform { owner.switchCamera() } },
                enabled = camera || state.mayPublish(false),
                modifier = slot.testTag("voiceCamera"),
            )
        }
    }
    if (channel.isNotEmpty()) {
        ControlCapsule(
            stringResource(R.string.voice_control_chat),
            stringResource(R.string.voice_open_channel, channel),
            onClick = onOpenChat,
            modifier = slot.testTag("voiceChat"),
        )
    }
    ControlCapsule(
        stringResource(R.string.voice_control_more),
        stringResource(R.string.voice_more_actions),
        onClick = onOpenMore,
        modifier = slot.testTag("voiceMore"),
    )
    ControlCapsule(
        stringResource(if (call) R.string.voice_end_call else R.string.voice_control_leave),
        stringResource(if (call) R.string.voice_end_call else R.string.voice_leave),
        onClick = {
            if (call && calls != null && calls.active.value?.roomId == room.id) calls.hangUp()
            else owner.perform { owner.leave() }
        },
        destructive = true,
        modifier = slot.testTag("voiceLeave"),
    )
}

private val SIDE_COLUMN_WIDTH = 112.dp

/**
 * The low layout's controls, a column beside the stage: Back, the room's name and people count, the tiles that are
 * not on the stage, then the same controls as the bar. The buttons are always there and 48 dp high; the rest shows
 * as far as the height allows ([voiceSideFit]).
 */
@Composable
private fun VoiceSideColumn(
    owner: VoiceRoomOwner,
    room: VoiceRoom,
    title: String,
    people: String,
    channel: String,
    calls: CallCenter?,
    plan: StagePlan,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenMore: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpen: (VoiceParticipant) -> Unit,
) {
    val c = LocalFiberIrcColors.current
    val gap = VOICE_SIDE_GAP_DP.dp
    val button = VOICE_SIDE_BUTTON_DP.dp
    BoxWithConstraints(Modifier.width(SIDE_COLUMN_WIDTH).fillMaxHeight().padding(horizontal = Grid.unit)) {
        val fit = voiceSideFit(maxHeight.value, 1 + voiceControlCount(room, channel), plan.rest.isNotEmpty())
        Column(
            Modifier.fillMaxSize().then(if (fit.scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            NavBackButton(onBack, Modifier.size(button))
            if (fit.heading) {
                Column(Modifier.fillMaxWidth().height(VOICE_SIDE_HEADING_DP.dp), verticalArrangement = Arrangement.Center) {
                    Text(title, color = c.heading, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(people, color = c.textSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (fit.strip) {
                val strip = rememberLazyListState()
                // There is room for about one tile: a new first one (a screen someone starts sharing) is shown, where
                // the list would stay on the tile it had.
                LaunchedEffect(plan.rest.firstOrNull()?.key) { strip.scrollToItem(0) }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("voiceSideStrip"), strip, verticalArrangement = Arrangement.spacedBy(gap)) {
                    items(plan.rest, key = { it.key }) { t ->
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) { StageTileView(owner, room, t, onOpen) }
                    }
                }
            } else if (!fit.scroll) {
                Spacer(Modifier.weight(1f))
            }
            VoiceControls(owner, room, channel, calls, onOpenChat, onOpenMore, onOpenDevices, slot = Modifier.fillMaxWidth().height(button))
        }
    }
}

private enum class MoreStep { ACTIONS, QUALITY, VOLUME, ACCOUNT, LINK }

/** The room's More sheet (`openMore`) and what it leads to; pages open through [onOpen]. */
@Composable
internal fun VoiceMore(
    owner: VoiceRoomOwner,
    state: com.kevinpostal.fiberirc.data.voice.VoiceState,
    room: VoiceRoom,
    title: String,
    baseUrl: String,
    onOpen: (RoomPage) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(MoreStep.ACTIONS) }
    val shareable = state.phase == "connected" && state.session?.ownedByThisClient == true &&
        state.session.roomId == room.id && state.snapshot?.available == true && state.snapshot.enabled && room.screenShareAllowed
    LaunchedEffect(shareable, step) {
        if (step == MoreStep.LINK && !shareable) onDismiss()
    }
    when (step) {
        MoreStep.ACTIONS, MoreStep.QUALITY -> {
            var next: MoreStep? = null
            val actions = buildList {
                if (step == MoreStep.QUALITY) {
                    for (profile in VoiceAudioProfile.entries) {
                        add(SheetAction((if (profile == state.profile) "✓ " else "") + profile.label()) { owner.perform { owner.setProfile(profile) } })
                    }
                    return@buildList
                }
                if (state.screenBusy || state.session?.screenShare == true || state.mayPublish(true)) {
                    add(SheetAction(if (state.screenBusy) "Cancel screen request" else if (state.session?.screenShare == true) "Stop screen share" else "Share screen (video only)") { owner.toggleScreen() })
                }
                if (state.pin != null) add(SheetAction(if (room.watch != null) "Show video" else "Unpin") { owner.pin(null) })
                if (shareable) {
                    add(SheetAction(stringResource(R.string.voice_share_link)) { next = MoreStep.LINK })
                }
                if (room.watch?.canControl == true) {
                    add(SheetAction(stringResource(R.string.voice_watch_stop)) { owner.perform { owner.stopWatch() } })
                }
                if (room.browser?.canControl == true) {
                    add(SheetAction(stringResource(R.string.voice_browser_stop)) { owner.perform { owner.stopBrowser() } })
                }
                add(SheetAction(stringResource(if (state.deafened) R.string.voice_undeafen else R.string.voice_deafen)) {
                    owner.perform { owner.setDeafened(!state.deafened) }
                })
                add(SheetAction(stringResource(R.string.voice_profile)) { next = MoreStep.QUALITY })
                add(SheetAction(stringResource(if (state.membershipSounds) R.string.voice_membership_sounds_on else R.string.voice_membership_sounds_off)) {
                    owner.setMembershipSounds(!state.membershipSounds)
                })
                add(SheetAction(stringResource(R.string.voice_volume)) { next = MoreStep.VOLUME })
                add(SheetAction(stringResource(R.string.voice_test_microphone)) { onOpen(RoomPage.Preferences) })
                add(SheetAction(stringResource(R.string.voice_participants)) { onOpen(RoomPage.Participants) })
                if (room.canManage && state.snapshot?.canManage == true) {
                    add(SheetAction(stringResource(R.string.voice_edit_room)) { onOpen(RoomPage.Admin(VoiceAdminPage.Editor(room.id))) })
                    add(SheetAction(stringResource(R.string.voice_members)) { onOpen(RoomPage.Admin(VoiceAdminPage.Members(room.id))) })
                }
                if (room.canModerate) add(SheetAction("Unban by account UUID") { next = MoreStep.ACCOUNT })
                add(SheetAction(stringResource(R.string.voice_report)) { LinkOpener.open(context, "${baseUrl.trimEnd('/')}/support", true) })
            }
            ActionSheet(
                title = if (step == MoreStep.QUALITY) stringResource(R.string.voice_profile) else title,
                subtitle = null,
                actions = actions,
                onDismiss = { next?.let { step = it } ?: onDismiss() },
            )
        }
        MoreStep.VOLUME -> PageSheet(onDismiss) {
            Column(Modifier.fillMaxSize()) {
                NavBar(stringResource(R.string.voice_volume), trailing = { NavDoneButton(onDismiss) })
                Slider(state.volume, owner::setVolume, Modifier.fillMaxWidth().padding(24.dp))
            }
        }
        MoreStep.ACCOUNT -> VoiceUnban(owner, room, onDismiss)
        MoreStep.LINK -> {
            var draft by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()
            var failure by remember { mutableStateOf<String?>(null) }
            var busy by remember { mutableStateOf(false) }
            val share: () -> Unit = {
                if (!busy) scope.launch {
                    busy = true; failure = null
                    try { owner.shareLink(draft); onDismiss() }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { failure = (e as? com.kevinpostal.fiberirc.data.voice.VoiceApiError)?.message ?: "Cannot share this link. Check the address and retry." }
                    finally { busy = false }
                }
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.voice_link_panel)) },
                text = {
                    Column {
                    room.watch?.let { Text("Video · "+it.starterUsername) }
                    room.browser?.let { Text(it.status+" · "+it.starterUsername) }
                    if (busy) Text(state.error ?: "Sharing…")
                    failure?.let { Text(it, color = LocalFiberIrcColors.current.error) }
                    OutlinedTextField(
                        draft,
                        { draft = it },
                        Modifier.fillMaxWidth().testTag("voiceShareLink"),
                        placeholder = { Text(stringResource(R.string.voice_link_placeholder)) },
                        // The keyboard shares too: on a phone held on its side it covers the dialog's buttons.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions { if (draft.isNotBlank()) share() },
                        singleLine = true,
                    )
                    if (state.mayPublish(true) || state.screenBusy || state.session?.screenShare == true) LinkButton(
                        if (state.screenBusy) "Cancel screen request" else if (state.session?.screenShare == true) "Stop screen share" else "Share an app or screen (without audio)",
                        enabled = !busy) { owner.toggleScreen() }
                    }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.voice_cancel)) } },
                confirmButton = {
                    TextButton(onClick = share, enabled = !busy && draft.isNotBlank()) { Text(stringResource(R.string.voice_link_share)) }
                },
            )
        }
    }
}
