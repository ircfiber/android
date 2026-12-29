package com.kevinpostal.fiberirc.data.push

import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.kevinpostal.fiberirc.FiberIrcApp
import com.kevinpostal.fiberirc.MainActivity
import com.kevinpostal.fiberirc.data.api.originOf
import com.kevinpostal.fiberirc.data.irc.IrcSessionState
import com.kevinpostal.fiberirc.ui.shell.AgentBotRoute
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import okhttp3.HttpUrl.Companion.toHttpUrl

/** One replaceable notification per account/run. Never mix these with buffer history or shortcuts. */
internal class AgentBotNotifications(private val context: Context, baseUrl: String) {
    private val origin = originOf(baseUrl.toHttpUrl())
    private val prefs = context.getSharedPreferences("agentbot_notifications", Context.MODE_PRIVATE)
    private val manager = context.getSystemService(NotificationManager::class.java)
    internal val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    @Synchronized
    fun bind(userId: String?) {
        val owner = userId?.let { "$origin/$it" }
        if (prefs.getString(OWNER, null) == owner) return
        manager.activeNotifications.filter { it.notification.channelId == AgentBotPush.RUN }.forEach {
            manager.cancel(it.tag, it.id)
        }
        prefs.edit().clear().putString(OWNER, owner).apply()
    }

    @Synchronized
    fun current(p: PushPayload): Boolean = p.agent != null && origin == p.apiOrigin &&
        prefs.getString(OWNER, null) == "$origin/${p.userId}" &&
        prefs.getString(p.agent.runId, null)?.substringAfterLast(':') == p.eventId

    @Synchronized
    @SuppressLint("MissingPermission") // areNotificationsEnabled checks POST_NOTIFICATIONS
    fun post(p: PushPayload) {
        val run = p.agent ?: return
        if (p.apiOrigin != origin || prefs.getString(OWNER, null) != "$origin/${p.userId}") return
        // Keep a bounded watermark even after dismissal or terminal removal. FCM may redeliver out of order.
        val last = prefs.getString(run.runId, null)?.split(':')
        if (last != null) {
            val time = last[0].toLong()
            val revision = last[1].toLong()
            if (last[2] == p.eventId || run.revision < revision || p.timeMs < time ||
                (run.revision == revision && (last[2] == CLOSED || (time == p.timeMs && !run.finished)))) return
        }
        val edit = prefs.edit()
        if (last == null && prefs.all.size > 512) {
            prefs.all.filterKeys { it != OWNER }.minByOrNull { it.value.toString().substringBefore(':').toLong() }
                ?.let { edit.remove(it.key) }
        }
        val event = if (run.finished) CLOSED else p.eventId
        edit.putString(run.runId, "${p.timeMs}:${run.revision}:$event").apply()
        changes.value++
        val group = "agentbot:${p.userId}"
        val tag = "$group:${run.runId}"
        if (run.finished) {
            manager.cancel(tag, ID)
            if (manager.activeNotifications.none { it.id == ID && it.tag != tag && it.notification.group == group }) {
                manager.cancel(group, SUMMARY)
            }
            return
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val actionable = AgentBotPush.canPublish(p)
        val visible = p.preview == "full" && !run.locked
        val active = run.state in setOf("queued", "starting", "running", "stopping")
        val text = when {
            actionable -> p.body
            !visible -> "Open IRC Fiber to review this update."
            run.state == "waiting" -> "Run ${run.runId} needs your review."
            else -> "Run ${run.runId} · ${run.state.replaceFirstChar { it.uppercase() }}"
        }
        val builder = base(group)
            .setContentTitle(if (run.locked || p.preview == "none") "IRC Fiber" else "AgentBot")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(intent(p, REVIEW))
            .setAutoCancel(true)
            .setWhen(p.timeMs)
            .setSilent(p.silent || active)
            .setCategory(if (active) NotificationCompat.CATEGORY_PROGRESS else NotificationCompat.CATEGORY_STATUS)
        if (active && visible) builder.setProgress(0, 0, true)
        if (actionable) {
            builder.addAction(action(p, YES, "Open it"))
            builder.addAction(action(p, NO, "Not now"))
        }
        manager.notify(tag, ID, builder.build())
        manager.notify(group, SUMMARY, base(group).setGroupSummary(true).setSilent(true).build())
    }

    private fun base(group: String) = NotificationCompat.Builder(context, AgentBotPush.RUN)
        .setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle("IRC Fiber")
        .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        .setGroup(group)
        .setAllowSystemGeneratedContextualActions(false)

    private fun action(p: PushPayload, choice: String, title: String) =
        NotificationCompat.Action.Builder(null as IconCompat?, title, intent(p, choice))
            .setAuthenticationRequired(true)
            .setAllowGeneratedReplies(false)
            .build()

    private fun intent(p: PushPayload, choice: String): PendingIntent {
        val intent = Intent(context, AgentBotLaunchActivity::class.java)
            .setAction(choice)
            .setData(Uri.fromParts("agentbot", p.eventId, choice))
        // The review needs IDs only; never copy remote free text or navigation into an intent.
        val safe = p.copy(body = if (choice == REVIEW) "" else p.body, title = "AgentBot", subtitle = "",
            threadId = "", groupId = "", ownNick = "", msgid = "")
        safe.toData().forEach { (k, v) -> intent.putExtra(k, v) }
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    }

    companion object {
        private const val OWNER = "owner"
        private const val CLOSED = "closed"
        private const val ID = 3
        private const val SUMMARY = 4
        private const val REVIEW = "review"
        const val YES = "yes"
        const val NO = "no"
    }
}

/** Not exported. An external App Link can only ask to review; it cannot synthesize an action. */
class AgentBotLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val data = PushPayload.KEYS.mapNotNull { key -> intent.getStringExtra(key)?.let { key to it } }.toMap()
            val p = PushPayload.parse(data)
            if (p?.agent != null) {
                val deps = (application as FiberIrcApp).deps
                val session = deps.session.value as? IrcSessionState.Session
                val choice = intent.action?.takeIf { it == AgentBotNotifications.YES || it == AgentBotNotifications.NO }
                AppRouter.openAgent(AgentBotRoute.notification(p, choice, session, deps.push.agentBots.current(p)))
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }
}
