package com.kevinpostal.fiberirc.ui.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.voice.VoiceAudioProfile
import com.kevinpostal.fiberirc.data.voice.VoiceRoomOwner
import com.kevinpostal.fiberirc.ui.components.LinearProgressIndicator
import com.kevinpostal.fiberirc.ui.components.LocalBottomBarInset
import com.kevinpostal.fiberirc.ui.components.NavBackButton
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.SegmentedControl
import com.kevinpostal.fiberirc.ui.components.Slider
import com.kevinpostal.fiberirc.ui.components.Switch
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.shell.VoiceAdminPage
import com.kevinpostal.fiberirc.ui.shell.VoiceAdministration
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** A pushed voice page: plain controls stacked on the grouped background, scrolling under the tab bar. */
@Composable
internal fun VoicePage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(LocalFiberIrcColors.current.groupedBackground)) {
        NavBar(title, leading = { NavBackButton(onBack) })
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .padding(bottom = LocalBottomBarInset.current),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
internal fun VoiceAudioProfile.label(): String = stringResource(
    when (this) {
        VoiceAudioProfile.SPEECH -> R.string.voice_profile_speech
        VoiceAudioProfile.NATURAL -> R.string.voice_profile_natural
        VoiceAudioProfile.MUSIC -> R.string.voice_profile_music
    },
)

/**
 * `VoiceDeviceSettingsViewController`: the audio quality, the membership sounds, the microphone's route and its test.
 * With Android's own: the receive volume, and its Bluetooth and notification permissions while they aren't granted.
 */
@Composable
fun VoiceAudioPreferencesScreen(owner: VoiceRoomOwner, onBack: () -> Unit) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    var managing by remember { mutableStateOf(false) }
    if (managing) {
        VoiceAdministration(owner, VoiceAdminPage.Rooms, onBack = { managing = false })
        return
    }
    VoicePage(stringResource(R.string.voice_audio_preferences), onBack) {
        SegmentedControl(
            options = VoiceAudioProfile.entries.map { it.label() },
            selectedIndex = VoiceAudioProfile.entries.indexOf(state.profile),
            onSelect = { i -> owner.perform { owner.setProfile(VoiceAudioProfile.entries[i]) } },
            modifier = Modifier.testTag("voiceProfile"),
        )
        Text(stringResource(R.string.voice_profile_explanation), color = c.textPrimary, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.voice_membership_sounds),
                color = c.heading,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(state.membershipSounds, owner::setMembershipSounds, Modifier.testTag("voiceMembershipSounds"), tint = Brand.switchGreen)
        }
        Column {
            Text(
                stringResource(R.string.voice_route, state.route ?: stringResource(R.string.voice_android_default)),
                color = c.textPrimary,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(stringResource(R.string.voice_microphone_follows_route), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        for (name in state.devices) {
            LinkButton((if (name == state.route) "✓ " else "") + name, size = 17) { owner.selectOutput(name) }
        }
        MicrophoneTest(owner)
        if (!owner.hasMicrophonePermission) {
            LinkButton(stringResource(R.string.voice_allow_microphone)) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
        }
        Column {
            Text(stringResource(R.string.voice_volume), color = c.textPrimary, style = MaterialTheme.typography.bodyLarge)
            Slider(state.volume, owner::setVolume, Modifier.fillMaxWidth())
        }
        if (Build.VERSION.SDK_INT >= 31) {
            PermissionButton(R.string.voice_bluetooth, Manifest.permission.BLUETOOTH_CONNECT, onGranted = owner::refreshAudioRoutes)
        }
        if (Build.VERSION.SDK_INT >= 33) PermissionButton(R.string.voice_notifications, Manifest.permission.POST_NOTIFICATIONS)
        if (state.snapshot?.canManage == true) LinkButton(stringResource(R.string.voice_settings)) { managing = true }
    }
}

/** A plain system button, centred on its own line. */
@Composable
internal fun LinkButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, size: Int = 15, onClick: () -> Unit) {
    TextButton(onClick, modifier.fillMaxWidth(), enabled) { Text(text, fontSize = size.sp) }
}

/** Asks for [permission]; gone once it is granted. */
@Composable
private fun PermissionButton(label: Int, permission: String, onGranted: () -> Unit = {}) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.granted(permission)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (it) onGranted()
    }
    if (!granted) LinkButton(stringResource(label)) { launcher.launch(permission) }
}

private fun Context.granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** The local microphone test: its button, the input level while it runs, and why it can't. */
@Composable
private fun MicrophoneTest(owner: VoiceRoomOwner) {
    val state by owner.state.collectAsState()
    val c = LocalFiberIrcColors.current
    val level = state.micLevel
    LinkButton(
        stringResource(if (level == null) R.string.voice_test_microphone else R.string.voice_test_stop),
        Modifier.testTag("voiceMicTest"),
        enabled = level != null || owner.canTestMicrophone,
    ) { if (level == null) owner.testMicrophone() else owner.stopMicrophoneTest() }
    if (level != null) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("voiceMicLevel")) { level }
    val note = when {
        level != null -> R.string.voice_test_duration
        !owner.hasMicrophonePermission -> R.string.voice_test_permission
        state.session?.ownedByThisClient != true || state.phase != "connected" -> R.string.voice_test_join
        !state.muted -> R.string.voice_test_mute
        state.deafened -> R.string.voice_test_undeafen
        else -> return
    }
    Text(stringResource(note), color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
}
