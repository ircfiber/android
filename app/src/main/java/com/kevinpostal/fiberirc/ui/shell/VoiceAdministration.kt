package com.kevinpostal.fiberirc.ui.shell

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceAccount
import com.kevinpostal.fiberirc.data.voice.VoiceApi
import com.kevinpostal.fiberirc.data.voice.VoiceMember
import com.kevinpostal.fiberirc.data.voice.VoiceRoom
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.data.voice.VoiceSettings
import com.kevinpostal.fiberirc.ui.actions.ActionSheet
import com.kevinpostal.fiberirc.ui.actions.SheetAction
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.SearchField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.AlertState
import com.kevinpostal.fiberirc.ui.settings.Chevron
import com.kevinpostal.fiberirc.ui.settings.ErrorDialog
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.rememberAlertState
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Grid
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One moderation command and how the sheet names it. */
private enum class Moderation(val command: String, @StringRes val label: Int, val destructive: Boolean = false) {
    MUTE("server_mute", R.string.voice_mod_mute),
    CLEAR_MUTE("clear_server_mute", R.string.voice_mod_clear_mute),
    STOP_CAMERA("stop_camera", R.string.voice_stop_camera),
    STOP_SCREEN("stop_screen_share", R.string.voice_stop_screen),
    REMOVE("remove", R.string.voice_mod_remove, destructive = true),
    BAN("ban", R.string.voice_mod_ban, destructive = true),
    UNBAN("unban", R.string.voice_mod_unban),
}

/**
 * The moderation sheet for one [account] in [room] (`VoiceRoomViewController.moderation`): each command asks before it
 * runs. A failure shows on the voice status line.
 */
@Composable
fun VoiceModeration(owner: VoiceRoomOwner, room: String, account: String, name: String, onDismiss: () -> Unit) {
    val state by owner.state.collectAsState()
    val target = state.snapshot?.rooms?.firstOrNull { it.id == room && it.canModerate }
    val person = target?.participants?.firstOrNull { it.accountId == account }
    if (account == owner.accountId || target == null) {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("Moderation unavailable") },
            text = { Text("You cannot moderate yourself or a room you do not moderate.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
        return
    }
    var picked by remember(account) { mutableStateOf<Moderation?>(null) }
    val command = picked
    if (command == null) {
        var chosen: Moderation? = null
        ActionSheet(
            title = name,
            subtitle = account.takeIf { it != name },
            actions = Moderation.entries.filter { when (it) {
                Moderation.STOP_CAMERA -> person?.camera == true
                Moderation.STOP_SCREEN -> person?.screenShare == true
                Moderation.MUTE -> person?.serverMuted != true
                Moderation.CLEAR_MUTE -> person?.serverMuted != false
                Moderation.UNBAN -> person == null
                else -> true
            } }.map { m -> SheetAction(stringResource(m.label), destructive = m.destructive) { chosen = m } },
            onDismiss = { if (chosen == null) onDismiss() else picked = chosen },
        )
        return
    }
    val label = stringResource(command.label)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = { AlertMessage(listOf(name, account).distinct().joinToString("\n")) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.voice_cancel)) } },
        confirmButton = {
            TextButton(onClick = {
                owner.moderate(room, account, command.command)
                onDismiss()
            }) { Text(stringResource(R.string.voice_confirm)) }
        },
    )
}

/** A page of the voice administration forms. */
sealed interface VoiceAdminPage {
    /** Voice availability and every room, joined or not. */
    data object Rooms : VoiceAdminPage

    /** The editor of a room, or of a new one without [roomId]. */
    data class Editor(val roomId: String?) : VoiceAdminPage

    data class Members(val roomId: String) : VoiceAdminPage

    data class Member(val roomId: String, val account: VoiceAccount, val member: VoiceMember?) : VoiceAdminPage
}

/** The room administration forms (`VoicePolicyViewControllers.swift`), opened at [start]; Back there calls [onBack]. */
@Composable
fun VoiceAdministration(owner: VoiceRoomOwner, start: VoiceAdminPage, onBack: () -> Unit) {
    var pages by remember { mutableStateOf(listOf(start)) }
    val open = { page: VoiceAdminPage -> pages = pages + page }
    val back = { if (pages.size > 1) pages = pages.dropLast(1) else onBack() }
    val state by owner.state.collectAsState()
    val rooms = state.snapshot?.rooms.orEmpty()
    val id = when (val active = pages.last()) {
        is VoiceAdminPage.Member -> active.roomId
        is VoiceAdminPage.Members -> active.roomId
        is VoiceAdminPage.Editor -> active.roomId
        else -> null
    }
    if (state.snapshot?.canManage != true || id != null && rooms.none { it.id == id && it.canManage }) {
        SettingsScaffold(title = "Voice administration", onBack = back, message = "Administration access unavailable.") {}
        return
    }
    var reload by remember { mutableStateOf(0) }
    key(pages.size, reload) {
        val page = remember { pages.last() }
        when (page) {
            VoiceAdminPage.Rooms -> VoiceSettingsForm(owner, rooms, onOpen = { open(VoiceAdminPage.Editor(it)) }, onBack = back)
            is VoiceAdminPage.Editor -> {
                // Pin the revision at open. An absent existing room must never become a new one.
                val room = remember { rooms.firstOrNull { it.id == page.roomId } }
                if (page.roomId != null && room == null) {
                    SettingsScaffold(
                        title = stringResource(R.string.voice_edit_room),
                        onBack = back,
                        message = stringResource(R.string.voice_missing_room),
                    ) {}
                } else {
                    VoiceRoomEditor(owner, room, { open(VoiceAdminPage.Members(it)) }, back, { owner.perform { owner.refreshNow(); reload++ } })
                }
            }
            is VoiceAdminPage.Members -> VoiceMembersList(owner, page.roomId, onSelect = { account, member -> open(VoiceAdminPage.Member(page.roomId, account, member)) }, onBack = back)
            is VoiceAdminPage.Member -> VoiceMemberForm(owner, page, onBack = back)
        }
    }
}

/** A form (`VoiceFormViewController`): rows of [FormRow]s, saved from the bar; while [save] runs the footer says so. */
@Composable
private fun VoiceForm(
    title: String,
    footer: String?,
    save: suspend (VoiceApi) -> Unit,
    owner: VoiceRoomOwner,
    alerts: AlertState,
    onBack: () -> Unit,
    enabled: Boolean = true,
    dirty: Boolean = false,
    refresh: (() -> Unit)? = null,
    /** Asked before saving. */
    confirmation: Pair<String, String>? = null,
    below: (LazyListScope.() -> Unit)? = null,
    rows: List<@Composable () -> Unit>,
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun navigate(action: () -> Unit) { if (!saving) { if (dirty) discard = action else action() } }
    discard?.let { action ->
        AlertDialog(onDismissRequest = { discard = null }, title = { Text("Discard changes?") },
            text = { Text("Your unsaved changes will be lost.") },
            confirmButton = { TextButton(onClick = { discard = null; action() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { discard = null }) { Text("Keep editing") } })
    }
    fun commit() {
        scope.launch {
            saving = true
            try {
                save(owner.controlApi)
                owner.refresh()
                onBack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                alerts.show(resources.getString(R.string.voice_audio), e)
            } finally {
                saving = false
            }
        }
    }
    SettingsScaffold(
        title = title,
        onBack = { navigate(onBack) },
        actions = {
            if (refresh != null) NavTextButton("Refresh", onClick = { navigate(refresh) }, enabled = !saving)
            NavTextButton(
                stringResource(R.string.voice_save),
                onClick = { if (confirmation == null) commit() else confirming = true },
                prominent = true,
                enabled = enabled && !saving,
            )
        },
    ) {
        settingsSection(key = "form", footer = if (saving) resources.getString(R.string.voice_pending) else footer, rows = rows)
        below?.invoke(this)
    }
    ErrorDialog(alerts)
    if (confirming && confirmation != null) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(confirmation.first) },
            text = { AlertMessage(confirmation.second) },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.voice_cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    commit()
                }) { Text(stringResource(R.string.voice_confirm)) }
            },
        )
    }
}

/** A form's field: its title over the value. A tap edits it in an alert, or picks one of [choices] in an action sheet. */
@Composable
private fun FormRow(
    title: String,
    value: String,
    onChange: (String) -> Unit,
    choices: List<Pair<String, String>> = emptyList(),
    numeric: Boolean = false,
) {
    var editing by remember { mutableStateOf(false) }
    SettingsRow(
        title = title,
        subtitle = (choices.firstOrNull { it.second == value }?.first ?: value).ifEmpty { null },
        onClick = { editing = true },
        trailing = { Chevron() },
    )
    if (!editing) return
    if (choices.isNotEmpty()) {
        ActionSheet(title, null, choices.map { (label, choice) -> SheetAction(label) { onChange(choice) } }, onDismiss = { editing = false })
        return
    }
    var draft by remember { mutableStateOf(value) }
    val done = {
        onChange(draft)
        editing = false
    }
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.voice_cancel)) } },
        confirmButton = { TextButton(onClick = done) { Text(stringResource(R.string.voice_done)) } },
    )
}

@Composable
private fun choices(vararg options: Pair<Int, String>): List<Pair<String, String>> = options.map { (label, value) -> stringResource(label) to value }

@Composable
private fun yesNo() = choices(R.string.voice_no to "false", R.string.voice_yes to "true")

@Composable
private fun access() = choices(R.string.voice_inherit_policy to "inherit", R.string.voice_allow to "true", R.string.voice_deny to "false")

/** Voice availability (`VoiceSettingsViewController`) over the rooms to edit. */
@Composable
private fun VoiceSettingsForm(owner: VoiceRoomOwner, rooms: List<VoiceRoom>, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val resources = LocalResources.current
    val alerts = rememberAlertState()
    var settings by remember { mutableStateOf<VoiceSettings?>(null) }
    var mode by remember { mutableStateOf("") }
    var pilots by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    val limits = owner.state.collectAsState().value.snapshot?.limits
    LaunchedEffect(owner, reload) {
        try {
            val value = owner.controlApi.settings()
            settings = value
            mode = value.mode
            pilots = value.pilotAccountIds.joinToString(", ")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            alerts.show(resources.getString(R.string.voice_audio), e)
        }
    }
    val modes = choices(R.string.voice_mode_off to "off", R.string.voice_mode_pilot to "pilot", R.string.voice_mode_on to "on")
    VoiceForm(
        title = stringResource(R.string.voice_settings),
        footer = stringResource(R.string.voice_settings_footer) + "\nUp to "+limits?.maxRoomCapacity+" per room, "+limits?.maxParticipants+" total. Refresh if settings changed elsewhere.",
        refresh = { settings = null; owner.refresh(); reload++ },
        dirty = settings?.let { it.mode != mode || it.pilotAccountIds.joinToString(", ") != pilots } == true,
        owner = owner,
        alerts = alerts,
        onBack = onBack,
        enabled = settings != null,
        confirmation = stringResource(R.string.voice_mode_confirm) to when (mode) {
            "off" -> "Off disconnects all voice sessions immediately."
            "pilot" -> "Only these accounts may use voice: $pilots. Accounts removed from the pilot will be disconnected."
            else -> "All authenticated accounts may join. No one will rejoin automatically."
        },
        save = { api ->
            val ids = pilots.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            require(ids.all { runCatching { UUID.fromString(it) }.isSuccess }) { resources.getString(R.string.voice_pilot_invalid) }
            api.awaitResult(
                api.request(
                    "PUT", "settings",
                    body = buildJsonObject {
                        put("revision", checkNotNull(settings).revision)
                        put("mode", mode)
                        put("pilotAccountIds", JsonArray(ids.map(::JsonPrimitive)))
                    },
                ),
            )
        },
        below = {
            settingsSection(
                key = "rooms",
                header = resources.getString(R.string.voice_rooms),
                rows = rooms.filter { it.canManage }.map<_, @Composable () -> Unit> { room ->
                    { SettingsRow(room.name, subtitle = room.slug, onClick = { onOpen(room.id) }, trailing = { Chevron() }) }
                },
            )
        },
        rows = if (settings == null) emptyList() else listOf(
            { FormRow(stringResource(R.string.voice_mode), mode, { mode = it }, modes) },
            { FormRow(stringResource(R.string.voice_pilot_accounts), pilots, { pilots = it }) },
        ),
    )
}

/** `VoiceRoomEditorViewController`: a room's fields, its access list, and Delete under the card. */
@Composable
private fun VoiceRoomEditor(owner: VoiceRoomOwner, room: VoiceRoom?, onMembers: (String) -> Unit, onBack: () -> Unit, reload: () -> Unit) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val maxCapacity = owner.state.collectAsState().value.snapshot?.limits?.maxRoomCapacity ?: 12
    // Seeded once: a snapshot that arrives while editing must not overwrite the fields.
    var name by remember { mutableStateOf(room?.name.orEmpty()) }
    var slug by remember { mutableStateOf(room?.slug.orEmpty()) }
    var description by remember { mutableStateOf(room?.description.orEmpty()) }
    var capacity by remember { mutableStateOf((room?.capacity ?: 12).toString()) }
    var visibility by remember { mutableStateOf(room?.visibility?.name?.lowercase() ?: "public") }
    var joinPolicy by remember { mutableStateOf(room?.joinPolicy?.name?.lowercase() ?: "members") }
    var speakPolicy by remember { mutableStateOf(room?.speakPolicy?.name?.lowercase() ?: "members") }
    var closed by remember { mutableStateOf((room?.closed == true).toString()) }
    var deleting by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf((room?.cameraAllowed ?: true).toString()) }
    var screen by remember { mutableStateOf((room?.screenShareAllowed ?: true).toString()) }
    var channel by remember { mutableStateOf(room?.textChannel.orEmpty()) }
    var autoJoin by remember { mutableStateOf((room?.joinTextChannel ?: true).toString()) }
    var bubbles by remember { mutableStateOf((room?.chatBubbles ?: true).toString()) }
    var announce by remember { mutableStateOf((room?.announceVoiceActivity ?: false).toString()) }
    val draft = listOf(name, slug, description, capacity, visibility, joinPolicy, speakPolicy, closed, camera, screen, channel, autoJoin, bubbles, announce)
    val dirty = draft != remember { draft }
    var discardForMembers by remember { mutableStateOf(false) }
    if (discardForMembers && room != null) AlertDialog(onDismissRequest = { discardForMembers = false },
        title = { Text("Discard room changes?") }, text = { Text("Save the room before opening Members to keep these edits.") },
        confirmButton = { TextButton(onClick = { onMembers(room.id) }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { discardForMembers = false }) { Text("Keep editing") } })
    VoiceForm(
        title = stringResource(if (room == null) R.string.voice_create_room else R.string.voice_edit_room),
        footer = if (visibility == "private" && channel.isNotBlank()) "A linked IRC channel can reveal private room activity to channel members." else "Refresh to reload the room after a revision conflict.",
        dirty = dirty, refresh = reload.takeIf { room != null },
        owner = owner,
        alerts = alerts,
        onBack = onBack,
        save = { api ->
            val places = capacity.toIntOrNull()
            require(name.isNotBlank() && (channel.isBlank() || com.kevinpostal.fiberirc.ui.voice.validVoiceChannel(channel.trim()).isNotEmpty())) { "Enter a room name and a valid #channel or leave the channel empty." }
            require(places != null && places in 1..maxCapacity && name.length in 1..64 && description.length <= 500) {
                resources.getString(R.string.voice_room_invalid)
            }
            val body = buildJsonObject {
                put("name", name)
                put("slug", slug)
                put("description", description)
                put("capacity", places)
                put("visibility", visibility)
                put("joinPolicy", joinPolicy)
                put("speakPolicy", speakPolicy)
                put("cameraAllowed", camera.toBoolean()); put("screenShareAllowed", screen.toBoolean())
                put("textChannel", channel.trim()); put("joinTextChannel", autoJoin.toBoolean())
                put("chatBubbles", bubbles.toBoolean()); put("announceVoiceActivity", announce.toBoolean())
                if (room != null) put("closed", closed == "true")
            }
            api.awaitResult(
                if (room == null) api.request("POST", "rooms", body = body)
                else api.request("PATCH", "rooms", room.id, body = body, headers = mapOf("If-Match" to "\"vr-${room.revision}\"")),
            )
        },
        below = {
            if (room != null) {
                settingsSection(
                    key = "members",
                    rows = listOf({ SettingsRow(stringResource(R.string.voice_members), onClick = { if (dirty) discardForMembers = true else onMembers(room.id) }, trailing = { Chevron() }) }),
                )
                if (!room.isDefault) {
                    item(key = "delete") {
                        Row(Modifier.fillMaxWidth().padding(top = Grid.margin)) {
                            TextButton(
                                onClick = {
                                    if (room.closed) deleting = true
                                    else alerts.show(resources.getString(R.string.voice_audio), resources.getString(R.string.voice_delete_open))
                                },
                                destructive = true,
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.voice_delete_room)) }
                        }
                    }
                }
            }
        },
        rows = buildList<@Composable () -> Unit> {
            add { FormRow(stringResource(R.string.voice_name), name, { name = it }) }
            add { FormRow(stringResource(R.string.voice_slug), slug, { slug = it }) }
            add { FormRow(stringResource(R.string.voice_description), description, { description = it }) }
            add { FormRow(stringResource(R.string.voice_capacity), capacity, { capacity = it }, numeric = true) }
            add {
                FormRow(
                    stringResource(R.string.voice_visibility_row), visibility, { visibility = it },
                    choices(R.string.voice_public to "public", R.string.voice_private_choice to "private"),
                )
            }
            add {
                FormRow(
                    stringResource(R.string.voice_join_policy_row), joinPolicy, { joinPolicy = it },
                    choices(R.string.voice_join_members to "members", R.string.voice_join_restricted to "restricted"),
                )
            }
            add {
                FormRow(
                    stringResource(R.string.voice_speak_policy_row), speakPolicy, { speakPolicy = it },
                    choices(R.string.voice_speak_members to "members", R.string.voice_speak_approved to "speakers"),
                )
            }
            if (room != null) add { FormRow(stringResource(R.string.voice_room_closed_row), closed, { closed = it }, yesNo()) }
            add { FormRow("Allow cameras", camera, { camera = it }, yesNo()) }
            add { FormRow("Allow screen sharing", screen, { screen = it }, yesNo()) }
            add { FormRow("Linked IRC channel", channel, { channel = it }) }
            if (visibility == "public" && channel.isBlank() && slug.isNotBlank()) add {
                SettingsRow("Use #$slug", onClick = { channel = "#$slug" })
            }
            add { FormRow("Join channel with voice", autoJoin, { autoJoin = it }, yesNo()) }
            add { FormRow("Chat bubbles", bubbles, { bubbles = it }, yesNo()) }
            add { FormRow("Announce joins and leaves", announce, { announce = it }, yesNo()) }
        },
    )
    if (deleting && room != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.voice_delete_title)) },
            text = { AlertMessage(room.name) },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.voice_cancel)) } },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        scope.launch {
                            try {
                                owner.controlApi.run { awaitResult(request("DELETE", "rooms", room.id)) }
                                owner.refresh()
                                onBack()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                alerts.show(resources.getString(R.string.voice_audio), e)
                            }
                        }
                    },
                    destructive = true,
                ) { Text(stringResource(R.string.voice_delete)) }
            },
        )
    }
}

/** `VoiceMembersViewController`: the room's access rows, or the accounts a search finds. */
@Composable
private fun VoiceMembersList(owner: VoiceRoomOwner, roomId: String, onSelect: (VoiceAccount, VoiceMember?) -> Unit, onBack: () -> Unit) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    var members by remember { mutableStateOf<List<VoiceMember>>(emptyList()) }
    var nextOffset by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var accounts by remember { mutableStateOf<List<VoiceAccount>>(emptyList()) }
    fun run(action: suspend (VoiceApi) -> Unit) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                action(owner.controlApi)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                alerts.show(resources.getString(R.string.voice_audio), e)
            } finally {
                loading = false
            }
        }
    }
    fun load(offset: Int) = run { api ->
        val page = api.members(roomId, offset)
        members = if (offset == 0) page.members else members + page.members
        nextOffset = page.nextOffset
    }
    LaunchedEffect(roomId) { load(0) }
    LaunchedEffect(query) {
        accounts = emptyList()
        if (query.isBlank()) return@LaunchedEffect
        delay(300)
        try {
            accounts = owner.controlApi.accounts(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            alerts.show(resources.getString(R.string.voice_audio), e)
        }
    }
    SettingsScaffold(
        title = stringResource(R.string.voice_members),
        onBack = onBack,
        below = {
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.voice_search_accounts),
                modifier = Modifier.fillMaxWidth().padding(start = Grid.margin, end = Grid.margin, bottom = Grid.gutter),
            )
        },
    ) {
        if (query.isNotBlank()) {
            settingsSection(
                key = "accounts",
                rows = accounts.map<_, @Composable () -> Unit> { account ->
                    {
                        SettingsRow(
                            title = account.username,
                            subtitle = account.accountId,
                            onClick = {
                                // Their row may be beyond the loaded pages, and saving needs its revision: read on until it turns up.
                                run { api ->
                                    var member: VoiceMember? = null
                                    var offset: Int? = 0
                                    while (member == null && offset != null) {
                                        val page = api.members(roomId, offset)
                                        member = page.members.firstOrNull { it.accountId == account.accountId }
                                        offset = page.nextOffset
                                    }
                                    onSelect(account, member)
                                }
                            },
                            trailing = { Chevron() },
                        )
                    }
                },
            )
            return@SettingsScaffold
        }
        settingsSection(
            key = "members",
            rows = members.map<_, @Composable () -> Unit> { member ->
                {
                    SettingsRow(
                        title = member.username,
                        subtitle = listOfNotNull(
                            member.accountId,
                            member.role.name.lowercase(),
                            if (member.banned) stringResource(R.string.voice_banned) else null,
                        ).joinToString(" · "),
                        onClick = { onSelect(VoiceAccount(member.accountId, member.username, member.avatarUrl), member) },
                        trailing = { Chevron() },
                    )
                }
            } + listOfNotNull<@Composable () -> Unit>(
                nextOffset?.let { offset -> { SettingsRow(stringResource(R.string.voice_load_more), onClick = { load(offset) }, trailing = { Chevron() }) } },
            ),
        )
    }
    ErrorDialog(alerts)
}

/** One account's role and access in a room (`VoiceMembersViewController.showMember`). */
@Composable
private fun VoiceMemberForm(owner: VoiceRoomOwner, page: VoiceAdminPage.Member, onBack: () -> Unit) {
    val member = page.member
    var role by remember { mutableStateOf(member?.role?.name?.lowercase() ?: "member") }
    var mayJoin by remember { mutableStateOf(member?.mayJoin?.toString() ?: "inherit") }
    var maySpeak by remember { mutableStateOf(member?.maySpeak?.toString() ?: "inherit") }
    var banned by remember { mutableStateOf((member?.banned == true).toString()) }
    var serverMuted by remember { mutableStateOf((member?.serverMuted == true).toString()) }
    fun allowed(value: String): JsonElement = if (value == "inherit") JsonNull else JsonPrimitive(value == "true")
    VoiceForm(
        title = page.account.username,
        footer = page.account.accountId,
        dirty = listOf(role, mayJoin, maySpeak, banned, serverMuted) != remember { listOf(role, mayJoin, maySpeak, banned, serverMuted) },
        confirmation = "Save access for "+page.account.username+"?" to
            "Role: $role · Join: $mayJoin · Speak: $maySpeak · Banned: $banned · Server muted: $serverMuted. Access restrictions can disconnect this person immediately. Clearing a mute does not turn their microphone on.",
        owner = owner,
        alerts = rememberAlertState(),
        onBack = onBack,
        save = { api ->
            api.awaitResult(
                api.request(
                    "PUT", "rooms", page.roomId, "members", page.account.accountId,
                    body = buildJsonObject {
                        put("revision", member?.revision ?: "0")
                        put("role", role)
                        put("mayJoin", allowed(mayJoin))
                        put("maySpeak", allowed(maySpeak))
                        put("banned", banned == "true")
                        put("serverMuted", serverMuted == "true")
                    },
                ),
            )
        },
        rows = listOf(
            {
                FormRow(
                    stringResource(R.string.voice_role), role, { role = it },
                    choices(R.string.voice_member to "member", R.string.voice_moderator to "moderator"),
                )
            },
            { FormRow(stringResource(R.string.voice_may_join), mayJoin, { mayJoin = it }, access()) },
            { FormRow(stringResource(R.string.voice_may_speak), maySpeak, { maySpeak = it }, access()) },
            { FormRow(stringResource(R.string.voice_banned), banned, { banned = it }, yesNo()) },
            { FormRow(stringResource(R.string.voice_server_muted), serverMuted, { serverMuted = it }, yesNo()) },
        ),
    )
}
