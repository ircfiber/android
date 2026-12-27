package com.kevinpostal.fiberirc.data.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.IntentCompat
import com.kevinpostal.fiberirc.FiberIrcApp
import com.kevinpostal.fiberirc.data.diagnostics.AppLog
import com.kevinpostal.fiberirc.data.irc.IrcConnectionService
import com.kevinpostal.fiberirc.ui.update.UpdateTexts
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hands a verified APK to Android's package installer as an update of this app. From Android 12 the session asks
 * for no confirmation, which Android grants an app updating itself once the person allowed it to install apps;
 * Android may still ask (`STATUS_PENDING_USER_ACTION`), and always does before 12. The answer goes to
 * [UpdateInstallReceiver]. The install-constraints API is not used: it throws until the app is its own installer
 * of record.
 */
internal class ApkInstaller(private val app: Context) {
    private val installer get() = app.packageManager.packageInstaller

    val allowed: Boolean get() = app.packageManager.canRequestPackageInstalls()

    /** Copies [apk] into a new session and returns its id. Sessions left from earlier attempts are abandoned. */
    suspend fun stage(apk: File): Int = withContext(Dispatchers.IO) {
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite(apk.name, 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
        id
    }

    /** Starts the install. A successful one ends this process; everything else reaches [UpdateInstallReceiver]. */
    fun commit(session: Int) {
        // Android fills the result in, so the PendingIntent is mutable; the explicit component keeps it ours.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val status = PendingIntent.getBroadcast(
            app,
            0,
            Intent(app, UpdateInstallReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or mutable,
        )
        installer.openSession(session).use { it.commit(status.intentSender) }
    }

    fun abandon(session: Int) = installer.abandonSession(session)

    companion object {
        private const val CHANNEL = "app_updates"
        const val NOTIFICATION_ID = 7

        /** "Update ready", opening Android's confirmation [confirm] for an install that needs the person. */
        fun notifyReady(context: Context, confirm: Intent) {
            val notifications = NotificationManagerCompat.from(context)
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Tells you when an update needs you to confirm it"
                    setShowBadge(false)
                },
            )
            if (!notifications.areNotificationsEnabled()) return
            val open = PendingIntent.getActivity(
                context, 0, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(UpdateTexts.READY_TITLE)
                .setContentText("Tap to install the new version of IRC Fiber.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            @Suppress("MissingPermission") // areNotificationsEnabled covers POST_NOTIFICATIONS
            notifications.notify(NOTIFICATION_ID, notification)
        }
    }
}

/**
 * Android's answer to a committed install session. Confirmation is shown at once while the app is on screen;
 * otherwise "Update ready" opens it. Every other answer goes to [AppUpdates.onInstallResult].
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updates = (context.applicationContext as FiberIrcApp).deps.appUpdates
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            updates.onInstallResult(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0), status)
            return
        }
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
        if (!updates.onInstallNeedsConfirmation()) {
            ApkInstaller.notifyReady(context, confirm)
            return
        }
        try {
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "updates: Android's install confirmation could not be opened", e)
            ApkInstaller.notifyReady(context, confirm)
        }
    }

    private companion object {
        const val TAG = "FiberIRC.updates"
    }
}

/**
 * The app was replaced by a newer version. When that was its own install and the IRC connections were running as
 * it began, they come back without the app being opened; a signed-out person gets nothing.
 */
class UpdateReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val updates = (context.applicationContext as FiberIrcApp).deps.appUpdates
        if (!updates.takeConnectionRestore()) return
        AppLog.i(TAG, "updates: installed; bringing the connections back")
        try {
            IrcConnectionService.restore(context)
        } catch (e: RuntimeException) {
            // ForegroundServiceStartNotAllowedException: the connections wait for the app to be opened.
            AppLog.w(TAG, "updates: the connection service could not be restored", e)
        }
    }

    private companion object {
        const val TAG = "FiberIRC.updates"
    }
}
