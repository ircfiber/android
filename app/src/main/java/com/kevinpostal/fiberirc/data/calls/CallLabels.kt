package com.kevinpostal.fiberirc.data.calls

/** Short human label for a call in rows and toasts (ports web `callLabel`). */
data class CallLabel(val text: String, val missed: Boolean, val callback: Boolean)

private fun callDurationText(call: CallView, now: Long): String {
    val ms = maxOf(0L, (call.endedAt ?: now) - (call.answeredAt ?: call.createdAt))
    val s = Math.round(ms / 1000.0)
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}

fun callLabel(call: CallView, name: String, now: Long = System.currentTimeMillis()): CallLabel {
    if (call.state == CallState.RINGING) return CallLabel("Ringing…", missed = false, callback = false)
    if (call.state == CallState.ACTIVE) return CallLabel("On a call", missed = false, callback = false)
    val incoming = call.direction == CallDirection.INCOMING
    return when (call.endReason) {
        "completed" -> CallLabel("Call · ${callDurationText(call, now)}", missed = false, callback = false)
        "missed" -> if (incoming) CallLabel("Missed call from $name", missed = true, callback = true)
        else CallLabel("$name didn’t answer", missed = false, callback = true)
        "declined" -> if (incoming) CallLabel("You declined a call from $name", missed = false, callback = true)
        else CallLabel("$name declined", missed = false, callback = true)
        "cancelled" -> if (incoming) CallLabel("Missed call from $name", missed = true, callback = true)
        else CallLabel("Cancelled call", missed = false, callback = true)
        "busy" -> if (incoming) CallLabel("Missed call from $name", missed = true, callback = true)
        else CallLabel("$name was on another call", missed = false, callback = true)
        "failed" -> CallLabel("Call failed", missed = false, callback = false)
        else -> CallLabel("Call", missed = false, callback = false)
    }
}

/** The user-facing string for a failed call request (ports the web `callError` map). */
fun callErrorText(error: CallError, name: String): String =
    when (error) {
        CallError.UNAVAILABLE -> "$name can’t take calls right now"
        CallError.BUSY -> "$name is on another call"
        CallError.IN_PROGRESS -> "Leave your current call first"
        CallError.RATE_LIMITED -> "Too many calls, try again in a minute"
        CallError.NOT_RINGING, CallError.FAILED -> "Call failed"
    }
