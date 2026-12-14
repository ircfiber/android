package com.kevinpostal.fiberirc.data.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * FCM entry point (the Android side of the iOS Notification Service extension and `didRegisterForRemoteNotifications`):
 * a rotated token registers again; each data push becomes a conversation notification, except one for the buffer the
 * user is reading while the app is in the foreground. Reaches the app through [PushRegistrarHolder].
 */
class FiberIrcMessagingService : FirebaseMessagingService() {
    @Suppress("OVERRIDE_DEPRECATION") // registration tokens, see PushRegistrar.fetchToken
    override fun onNewToken(token: String) {
        PushRegistrarHolder.instance?.tokenRefreshed(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // Call pushes ride the account socket's state machine, not the conversation notifications: a userId
        // mismatch with the signed-in account is ignored inside [handlePush].
        val category = message.data["category"]
        if (category == "call_ringing" || category == "call_ended" || category == "call_missed") {
            runCatching { (application as? com.kevinpostal.fiberirc.FiberIrcApp)?.deps?.callCenter?.handlePush(message.data) }
            return
        }
        val p = PushPayload.parse(message.data) ?: return
        val registrar = PushRegistrarHolder.instance
        if (registrar?.isShowing(p) == true) return
        // Noted first: a background push folds into the hub tab badges even when its notification is off.
        registrar?.notePush(p)
        PushNotifications.post(this, p)
    }
}
