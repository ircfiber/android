package com.kevinpostal.fiberirc.data.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kevinpostal.fiberirc.FiberIrcApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The ringing notification's actions (non-exported; explicit intents only): Decline ends the call,
 * Answer opens `MainActivity` with the answer extra (which answers and shows the call room), and
 * Quick reply declines and sends that DM on the callee network through the existing send path.
 */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? FiberIrcApp ?: return
        val deps = app.deps
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_DECLINE -> {
                        val id = intent.getStringExtra(CallIntents.EXTRA_CALL_ID) ?: return@launch
                        runCatching { deps.callCenter.decline(id) }
                        CallNotifications.cancel(context, id)
                    }
                    ACTION_ANSWER -> {
                        val id = intent.getStringExtra(CallIntents.EXTRA_CALL_ID) ?: return@launch
                        context.startActivity(
                            CallIntents.answer(context, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                    ACTION_QUICK_REPLY -> {
                        val id = intent.getStringExtra(CallIntents.EXTRA_CALL_ID) ?: return@launch
                        val networkId = intent.getStringExtra(CallIntents.EXTRA_CALL_NETWORK) ?: return@launch
                        val nick = intent.getStringExtra(CallIntents.EXTRA_CALL_NICK) ?: return@launch
                        val text = intent.getStringExtra(EXTRA_TEXT) ?: return@launch
                        CallQuickReplies.declineAndReply(
                            deps.callCenter,
                            send = { net, target, body -> deps.push.reply(net, target, body, null) },
                            callId = id,
                            networkId = networkId,
                            nick = nick,
                            text = text,
                        )
                        CallNotifications.cancel(context, id)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DECLINE = "com.kevinpostal.fiberirc.action.CALL_DECLINE"
        const val ACTION_ANSWER = "com.kevinpostal.fiberirc.action.CALL_ANSWER"
        const val ACTION_QUICK_REPLY = "com.kevinpostal.fiberirc.action.CALL_QUICK_REPLY"
        const val EXTRA_TEXT = "fiberirc.quickReplyText"

        fun decline(context: Context, callId: String): Intent =
            Intent(context, CallActionReceiver::class.java)
                .setAction(ACTION_DECLINE)
                .putExtra(CallIntents.EXTRA_CALL_ID, callId)

        fun answer(context: Context, callId: String): Intent =
            Intent(context, CallActionReceiver::class.java)
                .setAction(ACTION_ANSWER)
                .putExtra(CallIntents.EXTRA_CALL_ID, callId)

        fun quickReply(context: Context, callId: String, networkId: String, nick: String, text: String): Intent =
            Intent(context, CallActionReceiver::class.java)
                .setAction(ACTION_QUICK_REPLY)
                .putExtra(CallIntents.EXTRA_CALL_ID, callId)
                .putExtra(CallIntents.EXTRA_CALL_NETWORK, networkId)
                .putExtra(CallIntents.EXTRA_CALL_NICK, nick)
                .putExtra(EXTRA_TEXT, text)
    }
}
