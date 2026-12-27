package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.runtime.*
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.DeviceSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun MessengerSettings(api: SiteApi, account: AccountSettingsStore, device: DeviceSettingsStore, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val arrival by account.arrival.collectAsState()
    val closed by account.closedAway.collectAsState()
    val local by device.settings.collectAsState()
    var retry by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun save(change: suspend () -> Unit) {
        if (busy) return
        busy = true
        retry = null
        scope.launch {
            try { change() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { retry = change } finally { busy = false }
        }
    }
    SettingsScaffold("Messenger", onClose) {
        settingsSection("account", "Account", "On small screens, Open the window flashes the chip instead. Away starts five minutes after your last client disconnects.", rows = listOf(
            { PopUpRow("New message alerts", listOf("flash", "open", "badge"), arrival, {
                when (it) { "open" -> "Open the window"; "badge" -> "Badge only"; else -> "Flash the chip" }
            }) { value -> save { account.setArrival(api, value) } } },
            { SettingsSwitchRow("Mark away when all clients disconnect", closed, !busy) { value -> save { account.setClosedAway(api, value) } } },
        ))
        retry?.let { action -> item { SettingsRow("Couldn’t save Messenger settings · Retry", onClick = { save(action) }) } }
        settingsSection("device", "This device", "Sounds follow notification and mute settings.", rows = listOf(
            { SettingsSwitchRow("Message sound", local.messengerMessageSound) { value -> device.update { it.copy(messengerMessageSound = value) } } },
            { SettingsSwitchRow("Friend sign-on and sign-off sounds", local.messengerPresenceSound) { value -> device.update { it.copy(messengerPresenceSound = value) } } },
        ))
        account.clientProfile?.let { profile -> item {
            val failure by profile.failed.collectAsState()
            if (failure) SettingsRow("Device settings not saved · Retry", onClick = profile::retry)
        } }
    }
}
