package com.kevinpostal.fiberirc.ui.calls

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.kevinpostal.fiberirc.FiberIrcApp
import com.kevinpostal.fiberirc.data.calls.CallIntents
import com.kevinpostal.fiberirc.data.calls.CallQuickReplies
import com.kevinpostal.fiberirc.ui.theme.FiberIrcTheme
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/**
 * The full-screen incoming-call screen (fired by the ringing notification's full-screen intent,
 * including over the lock screen): avatar, caller, the leave-room warning, Decline/Accept and the
 * two quick replies. Finishes itself when the call is no longer ringing here (ended, answered
 * elsewhere, or expired), and reconciles first so a fresh FCM process shows live state.
 */
class IncomingCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val callId = intent.getStringExtra(CallIntents.EXTRA_CALL_ID) ?: run { finish(); return }
        val deps = (application as FiberIrcApp).deps
        val center = deps.callCenter

        // A fresh FCM process has no bound account: identify it over the persisted cookies first.
        lifecycleScope.launch {
            if (center.incoming.value?.id != callId) {
                if (center.boundAccount() == null) {
                    val me = runCatching { deps.api.me().getOrNull() }.getOrNull()
                    if (me != null) center.bind(me.id)
                }
                runCatching { center.reconcile() }
            }
            // Still nothing ringing for this id (ended, answered elsewhere, expired): go away.
            if (center.incoming.value?.id != callId) finish()
        }
        // The call settling anywhere (answer, decline, missed sweep, another device) dismisses us.
        // `seen` skips the pre-bootstrap nulls: only a shown call's end finishes the activity.
        lifecycleScope.launch {
            var seen = false
            center.incoming.collect { current ->
                if (current?.id == callId) seen = true
                else if (seen) finish()
            }
        }

        val appearance = deps.displaySettings.appearance
        setContent {
            // The user's chosen appearance, through the same theme entry point as MainActivity.
            val look by appearance.collectAsState()
            FiberIrcTheme(look) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = LocalFiberIrcColors.current.background,
                ) {
                    val scope = rememberCoroutineScope()
                    val incoming by center.incoming.collectAsState()
                    val call = incoming?.takeIf { it.id == callId }
                    val voiceState by deps.voice.state.collectAsState()
                    val roomId = voiceState.session?.roomId
                    val roomName = roomId?.let { rid ->
                        voiceState.snapshot?.rooms?.firstOrNull { it.id == rid }?.name
                    }
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        if (call != null) {
                            IncomingCallCard(
                                call = call,
                                currentRoomName = roomName,
                                onAccept = {
                                    startActivity(CallIntents.answer(this@IncomingCallActivity, callId))
                                    finish()
                                },
                                onDecline = {
                                    scope.launch {
                                        runCatching { center.decline(callId) }
                                        finish()
                                    }
                                },
                                onQuickReply = { text ->
                                    scope.launch {
                                        CallQuickReplies.declineAndReply(
                                            center,
                                            send = { net, target, body ->
                                                deps.push.reply(net, target, body, null)
                                            },
                                            callId = callId,
                                            networkId = call.networkId,
                                            nick = call.nick,
                                            text = text,
                                        )
                                        finish()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
