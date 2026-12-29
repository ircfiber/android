package com.kevinpostal.fiberirc.data.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.kevinpostal.fiberirc.FiberIrcApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * FCM entry point (the Android side of the iOS Notification Service extension and `didRegisterForRemoteNotifications`):
 * a rotated token registers again; each data push becomes a conversation notification, except one for the buffer the
 * user is reading while the app is in the foreground. Call pushes ride the account socket's state machine, not the
 * conversation notifications. Reaches the app through [PushRegistrarHolder].
 */
class FiberIrcMessagingService : FirebaseMessagingService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Suppress("OVERRIDE_DEPRECATION") // registration tokens, see PushRegistrar.fetchToken
    override fun onNewToken(token: String) {
        PushRegistrarHolder.instance?.tokenRefreshed(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // Call pushes ride the account socket's state machine, not the conversation notifications.
        val category = message.data["category"]
        if (category == "call_ringing" || category == "call_ended" || category == "call_missed") {
            serviceScope.launch {
                val deps = (application as? FiberIrcApp)?.deps ?: return@launch
                // A fresh FCM process has no bound account: identify it over the persisted cookies so
                // killed-app ringing still lands on the right account's state. Without an identity the
                // push is ignored inside [handlePush] (a userId mismatch with the signed-in account).
                if (deps.callCenter.boundAccount() == null) {
                    val me = runCatching { deps.api.me().getOrNull() }.getOrNull() ?: return@launch
                    deps.callCenter.bind(me.id)
                }
                runCatching { deps.callCenter.handlePush(message.data) }
            }
            return
        }
        val p = PushPayload.parse(message.data) ?: return
        val registrar = PushRegistrarHolder.instance
        // A run is not a chat unread. Process replacements even while its channel is open.
        if (p.agent != null) {
            registrar?.agentBots?.post(p)
            return
        }
        if (registrar?.isShowing(p) == true) return
        // Noted first: a background push folds into the hub tab badges even when its notification is off.
        registrar?.notePush(p)
        PushNotifications.post(this, p)
    }
}
