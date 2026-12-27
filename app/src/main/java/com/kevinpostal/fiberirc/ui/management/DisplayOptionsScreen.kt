package com.kevinpostal.fiberirc.ui.management

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore
import com.kevinpostal.fiberirc.data.prefs.BufferPrefsStore.Key
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavDoneButton
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.settings.SettingsScaffold
import com.kevinpostal.fiberirc.ui.settings.SettingsSwitchRow
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Grid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Display Options' switches and their buffer-pref effects (ports `DisplayOptionsViewController`'s statics). */
object DisplayOptions {
    /** A switch over one buffer pref. [inverted] shows the opposite of the stored key (Collapse = `expandJoinPart` off). */
    data class BufferToggle(val title: String, val key: Key, val inverted: Boolean = false)

    /** This channel's or conversation's switches, in IRCCloud's order. */
    val bufferToggles = listOf(
        BufferToggle("Show Joins, Parts, Quits", Key.SHOW_JOIN_PART),
        BufferToggle("Collapse Joins, Parts, Quits", Key.EXPAND_JOIN_PART, inverted = true),
        BufferToggle("Collapse Replies", Key.REPLY_COLLAPSE),
        BufferToggle("Show Typing", Key.TYPING),
        BufferToggle("Show away status", Key.SHOW_AWAY),
        BufferToggle("Show avatars", Key.SHOW_AVATARS),
        BufferToggle("Embed X / Twitter posts", Key.INLINE_SOCIAL),
        BufferToggle("Embed Uploaded Files", Key.INLINE_FILES),
        BufferToggle("Embed External Media", Key.INLINE_IMAGES),
        BufferToggle("Embed Text Snippets", Key.INLINE_PASTES),
        BufferToggle("Format Colours", Key.FORMAT_COLOR),
        BufferToggle("Nick Suggestions", Key.NICK_SUGGESTIONS),
        BufferToggle("Mark As Read Automatically", Key.MARK_AS_READ),
        BufferToggle("Show Unread Count", Key.SHOW_UNREAD_COUNT),
    )

    /** What one flip of [toggle] saves (one `BufferPrefsStore.set`). */
    fun changes(toggle: BufferToggle, on: Boolean): Map<Key, Boolean> = mapOf(toggle.key to if (toggle.inverted) !on else on)

    /** The Notifications control: Mentions, All Messages or Muted over `mute` and `notifyAll`. */
    enum class Notifications(val title: String) {
        MENTIONS("Mentions"), ALL("All Messages"), MUTED("Muted");

        val changes: Map<Key, Boolean>
            get() = when (this) {
                MENTIONS -> mapOf(Key.MUTE to false, Key.NOTIFY_ALL to false)
                ALL -> mapOf(Key.MUTE to false, Key.NOTIFY_ALL to true)
                MUTED -> mapOf(Key.MUTE to true, Key.NOTIFY_ALL to false)
            }

        companion object {
            fun of(mute: Boolean, notifyAll: Boolean): Notifications = if (mute) MUTED else if (notifyAll) ALL else MENTIONS
        }
    }
}

/**
 * Display Options (IRCCloud `DisplayOptionsViewController`), from the gear menu and a joined channel's drawer menu: the
 * account's Show Avatars and Show Timestamps (shared with Settings → Display), then this channel's or conversation's
 * own settings ([BufferPrefsStore], shared with the web's channel menu) and its notifications. Every switch applies at
 * once and saves; a failed save says why. The buffer sections show only for a channel or conversation on an account
 * network.
 */
@Composable
fun DisplayOptionsScreen(
    client: IrcClient,
    buffer: IrcBuffer,
    accountSettings: AccountSettingsStore,
    bufferPrefs: BufferPrefsStore,
    deviceSettings: DeviceSettingsStore,
    onClose: () -> Unit,
) {
    val display by accountSettings.display.collectAsState()
    val device by deviceSettings.settings.collectAsState()
    @Suppress("UNUSED_VARIABLE") val stored by bufferPrefs.values.collectAsState()
    val networkId = client.settings.networkId
    val showBuffer = buffer.kind != IrcBufferKind.SERVER && networkId.isNotEmpty()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }

    fun save(change: suspend () -> Unit) {
        scope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
        }
    }

    fun effective(k: Key): Boolean {
        stored // recompose on any stored change
        if (k == Key.SHOW_AVATARS) return bufferPrefs.value(k, networkId, buffer.name) ?: display.showUserIcons
        return bufferPrefs.effective(k, networkId, buffer.name, device, display.formatColors)
    }

    fun saveBuffer(changes: Map<Key, Boolean>) = save { bufferPrefs.set(changes, networkId, buffer.name) }

    SettingsScaffold(
        title = "Display Options",
        onBack = onClose,
        navigation = { NavDoneButton(onClose, modifier = Modifier.testTag("displayOptionsDone")) },
    ) {
        settingsSection(
            key = "everywhere",
            header = "Everywhere",
            rows = listOf(
                {
                    SettingsSwitchRow("Show Avatars", display.showUserIcons) { on ->
                        save { accountSettings.updateDisplay { it.copy(showUserIcons = on) } }
                    }
                },
                {
                    SettingsSwitchRow("Show Timestamps", display.showTimestamps) { on ->
                        save { accountSettings.updateDisplay { it.copy(showTimestamps = on) } }
                    }
                },
            ),
        )
        if (showBuffer) {
            val previews = listOf(Key.INLINE_FILES, Key.INLINE_IMAGES, Key.INLINE_PASTES, Key.INLINE_SOCIAL)
            settingsSection(key = "media-presets", header = "Media previews", rows = listOf({
                val current = when {
                    previews.all { bufferPrefs.value(it, networkId, buffer.name) == null } -> 0
                    previews.all { bufferPrefs.value(it, networkId, buffer.name) == (it == Key.INLINE_FILES) } -> 1
                    previews.all { bufferPrefs.value(it, networkId, buffer.name) == false } -> 2
                    else -> -1
                }
                SegmentedControl(listOf("App default", "Uploads only", "Links only"), current, { choice ->
                    if (choice == 0) save { bufferPrefs.setValues(previews.associate { it.wire to com.kevinpostal.fiberirc.data.api.BufferPrefValue.Inherit }, networkId, buffer.name) }
                    else saveBuffer(previews.associateWith { choice == 1 && it == Key.INLINE_FILES })
                }, Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter))
            }))
            settingsSection(
                key = "buffer",
                header = if (buffer.kind == IrcBufferKind.CHANNEL) "This Channel" else "This Conversation",
                rows = DisplayOptions.bufferToggles.map { t ->
                    {
                        val value = effective(t.key)
                        SettingsSwitchRow(t.title, if (t.inverted) !value else value) { on -> saveBuffer(DisplayOptions.changes(t, on)) }
                    }
                },
            )
            settingsSection(
                key = "notifications",
                header = "Notifications",
                rows = listOf(
                    {
                        val parent = bufferPrefs.networkDefaults(networkId)
                        val own = bufferPrefs.value(Key.MUTE, networkId, buffer.name) != null ||
                            bufferPrefs.value(Key.NOTIFY_ALL, networkId, buffer.name) != null
                        if (parent != null || own) com.kevinpostal.fiberirc.ui.settings.SettingsRow(
                            if (parent == null) "Account default" else "Network default",
                            subtitle = when (parent) { "all" -> "All messages"; "muted" -> "Muted"; else -> "Mentions only" },
                            value = if (own) "Reset" else "In use",
                            onClick = if (!own) null else ({ save { bufferPrefs.resetNotifications(networkId, buffer.name) } }),
                        )
                        val current = DisplayOptions.Notifications.of(effective(Key.MUTE), effective(Key.NOTIFY_ALL))
                        val all = DisplayOptions.Notifications.entries
                        SegmentedControl(
                            all.map { it.title },
                            all.indexOf(current),
                            { i -> save {
                                bufferPrefs.set(all[i].changes, networkId, buffer.name)
                                if (all[i] == DisplayOptions.Notifications.MUTED) buffer.highlightCount = 0
                            } },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.margin, vertical = Grid.gutter)
                                .testTag("displayOptions.notifications"),
                        )
                    },
                ),
            )
        }
    }

    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("Couldn't save setting") },
            text = { AlertMessage(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } },
        )
    }
}
