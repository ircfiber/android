package com.kevinpostal.fiberirc.data.calls

/**
 * Quick-reply orchestration shared by the notification action, the full-screen activity and the
 * in-app card (ports web `quickReply`): decline first, then send the note on the callee network
 * through the existing DM send path. A failed note is not retried — the decline already went through.
 */
object CallQuickReplies {
    suspend fun declineAndReply(
        center: CallCenter,
        send: suspend (networkId: String, nick: String, text: String) -> Unit,
        callId: String,
        networkId: String,
        nick: String,
        text: String,
    ) {
        val account = center.boundAccount()
        runCatching { center.decline(callId) }
        if (account == center.boundAccount()) runCatching { send(networkId, nick, text) }
    }
}
