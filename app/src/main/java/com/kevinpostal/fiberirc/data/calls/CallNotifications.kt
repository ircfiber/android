package com.kevinpostal.fiberirc.data.calls

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.kevinpostal.fiberirc.MainActivity
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.ui.calls.IncomingCallActivity

/** Intent extras and builders for the call handoffs (notification ↔ receiver ↔ activities). */
object CallIntents {
    /** `MainActivity` answers this call id on launch (notification answer, full-screen accept). */
    const val EXTRA_ANSWER_CALL = "fiberirc.answerCall"
    const val EXTRA_CALL_ID = "fiberirc.callId"
    const val EXTRA_CALL_NETWORK = "fiberirc.callNetworkId"
    const val EXTRA_CALL_NICK = "fiberirc.callNick"
    const val EXTRA_CALL_ROOM = "fiberirc.callRoom"
    /** `MainActivity` opens this person's screen once the session is up (missed-call tap). */
    const val EXTRA_PERSON_NETWORK = "fiberirc.personNetworkId"
    const val EXTRA_PERSON_NICK = "fiberirc.personNick"

    /** Opens `MainActivity`, which answers [callId] through `CallCenter` and shows the call room. */
    fun answer(context: Context, callId: String): Intent =
        Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_ANSWER_CALL, callId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** The full-screen incoming-call activity for [call] (`currentRoomName` warns when in a voice room). */
    fun incomingFullScreen(context: Context, call: CallView, currentRoomName: String?): Intent =
        Intent(context, IncomingCallActivity::class.java)
            .putExtra(EXTRA_CALL_ID, call.id)
            .putExtra(EXTRA_CALL_NETWORK, call.networkId)
            .putExtra(EXTRA_CALL_NICK, call.nick)
            .putExtra(EXTRA_CALL_ROOM, currentRoomName)

    /** Opens `MainActivity`, which routes to this person's screen once the session is up. */
    fun openPerson(context: Context, networkId: String, nick: String): Intent =
        Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PERSON_NETWORK, networkId)
            .putExtra(EXTRA_PERSON_NICK, nick)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}

/** Pure notification decisions (unit-tested without the framework). */
object CallNotificationPolicy {
    /** The server sweeps unanswered ringing calls 30 s after they start. */
    const val RING_SECONDS = 30L

    fun notificationId(callId: String): Int = callId.hashCode()

    /**
     * Milliseconds until the ring deadline; null when unknown (a socket frame with no `createdAt`).
     * Socket frames carry no `expiresAt`, so they fall back to the server's 30 s sweep after `createdAt`.
     */
    fun ringingTimeoutMs(call: CallView, nowMs: Long): Long? {
        val expiry = call.expiresAt
            ?: if (call.createdAt > 0) call.createdAt + RING_SECONDS * 1000 else return null
        return expiry - nowMs
    }

    /** Never post when already expired; unknown deadlines post (the `ended` frame cancels them). */
    fun shouldPostRinging(call: CallView, nowMs: Long): Boolean =
        (ringingTimeoutMs(call, nowMs) ?: Long.MAX_VALUE) > 0

    /**
     * Full-screen intents need no grant below API 34; on 34+ the user must allow them in settings.
     * [sdkInt]/[granted] are parameters so the rule unit-tests without the framework.
     */
    fun canUseFullScreenIntent(sdkInt: Int, granted: () -> Boolean): Boolean =
        sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || granted()

    /**
     * The lock-screen activity is for a backgrounded or killed app. In front, the in-app incoming card
     * already shows; a full-screen launch would cover it and swallow the tap meant for Accept.
     */
    fun useFullScreenIntent(sdkInt: Int, appInForeground: Boolean, granted: () -> Boolean): Boolean =
        !appInForeground && canUseFullScreenIntent(sdkInt, granted)
}

/**
 * Incoming/missed call notifications (the Android half of the iOS CallKit paths): a ringing call posts
 * `CallStyle.forIncomingCall` with Answer/Decline plus a full-screen `IncomingCallActivity`, and a missed
 * incoming call posts on `missed_calls`, opening the person screen. Ended/answered frames cancel the ring.
 */
object CallNotifications {
    /** A channel's sound is fixed once created: the `_v2` id carries the bundled ring (`res/raw/fiber_ring`). */
    const val CHANNEL_INCOMING = "incoming_calls_v2"
    private const val RETIRED_CHANNEL_INCOMING = "incoming_calls"
    const val CHANNEL_MISSED = "missed_calls"

    fun registerChannels(context: Context) {
        val ringtone = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val ring = Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/${R.raw.fiber_ring}")
        val manager = NotificationManagerCompat.from(context)
        manager.deleteNotificationChannel(RETIRED_CHANNEL_INCOMING)
        manager.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(CHANNEL_INCOMING, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName(context.getString(R.string.call_channel_incoming_name))
                    .setDescription(context.getString(R.string.call_channel_incoming_desc))
                    .setSound(ring, ringtone)
                    .build(),
                NotificationChannelCompat.Builder(CHANNEL_MISSED, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(context.getString(R.string.call_channel_missed_name))
                    .setDescription(context.getString(R.string.call_channel_missed_desc))
                    .build(),
            ),
        )
    }

    /**
     * Posts the ringing notification for [call]; false when already expired (nothing posted).
     * [currentRoomName] is the joined voice room, if any (the accept warning covers it).
     */
    @SuppressLint("MissingPermission") // areNotificationsEnabled() is false without POST_NOTIFICATIONS
    fun postRinging(
        context: Context,
        call: CallView,
        currentRoomName: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!CallNotificationPolicy.shouldPostRinging(call, nowMs)) return false
        val id = CallNotificationPolicy.notificationId(call.id)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val person = Person.Builder().setName(call.nick)
            .setKey("${call.networkId}:${call.nick}")
            .build()
        val decline = PendingIntent.getBroadcast(context, id, CallActionReceiver.decline(context, call.id), flags)
        val answer = PendingIntent.getActivity(context, id, CallIntents.answer(context, call.id), flags)
        val fullScreen =
            PendingIntent.getActivity(context, id, CallIntents.incomingFullScreen(context, call, currentRoomName), flags)
        val builder = NotificationCompat.Builder(context, CHANNEL_INCOMING)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(context.getString(R.string.call_incoming_from, call.nick))
            .setContentText(context.getString(R.string.call_is_calling))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreen)
        CallNotificationPolicy.ringingTimeoutMs(call, nowMs)?.takeIf { it > 0 }?.let {
            builder.setTimeoutAfter(it)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val inFront = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        if (manager != null && CallNotificationPolicy.useFullScreenIntent(Build.VERSION.SDK_INT, inFront) {
                manager.canUseFullScreenIntent()
            }
        ) {
            // The system posts CallStyle only alongside a full-screen intent (or a foreground service).
            builder.setStyle(NotificationCompat.CallStyle.forIncomingCall(person, decline, answer))
                .setFullScreenIntent(fullScreen, true)
        } else {
            // In front (the in-app card shows) or without the full-screen grant: a heads-up with the
            // same Decline/Answer actions.
            builder.addAction(0, context.getString(R.string.call_decline), decline)
                .addAction(0, context.getString(R.string.call_accept), answer)
        }
        // The ring is a short loop: insistent repeats it until answer, decline, timeout or cancel clears it.
        val notification = builder.build().also { it.flags = it.flags or Notification.FLAG_INSISTENT }
        NotificationManagerCompat.from(context).notify(null, id, notification)
        return true
    }

    fun cancel(context: Context, callId: String) {
        NotificationManagerCompat.from(context).cancel(null, CallNotificationPolicy.notificationId(callId))
    }

    /** A missed incoming call: tapping opens the person screen. */
    @SuppressLint("MissingPermission") // areNotificationsEnabled() is false without POST_NOTIFICATIONS
    fun postMissed(context: Context, call: CallView) {
        val id = CallNotificationPolicy.notificationId(call.id)
        val open = PendingIntent.getActivity(
            context, id, CallIntents.openPerson(context, call.networkId, call.nick),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(android.R.drawable.stat_notify_missed_call)
            .setContentTitle(context.getString(R.string.call_missed_from, call.nick))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setWhen(call.endedAt ?: System.currentTimeMillis())
            .setShowWhen(true)
            .build()
        NotificationManagerCompat.from(context).notify(null, id, notification)
    }
}
