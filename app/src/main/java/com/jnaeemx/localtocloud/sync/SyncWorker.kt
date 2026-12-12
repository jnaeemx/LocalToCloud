package com.jnaeemx.localtocloud.sync

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jnaeemx.localtocloud.LocalToCloudApp
import com.jnaeemx.localtocloud.R
import com.jnaeemx.localtocloud.data.AppSettings
import com.jnaeemx.localtocloud.drive.NeedsUserConsent
import com.jnaeemx.localtocloud.ui.MainActivity
import kotlinx.coroutines.CancellationException

class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private var isForeground = false

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (AppSettings(ctx).accountEmail == null) return Result.success()

        isForeground = try {
            setForeground(foregroundInfo(null))
            true
        } catch (e: Exception) {
            // Android may refuse a progress notification when the app is in the background.
            // The backup still runs, just without the notification.
            false
        }

        var lastUpdate = 0L
        return try {
            val summary = SyncEngine(ctx).run(isStopped = { isStopped }) { p ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 700 || p.done == p.total) {
                    lastUpdate = now
                    setProgress(workDataOf(KEY_PAIR to p.pairName, KEY_DONE to p.done, KEY_TOTAL to p.total))
                    if (isForeground) {
                        ctx.getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_PROGRESS, buildProgressNotification(p))
                    }
                }
            }
            Result.success(workDataOf(KEY_UPLOADED to summary.uploaded, KEY_FAILED to summary.failed))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NeedsUserConsent) {
            AppSettings(ctx).needsSignIn = true
            showSignInNotification()
            Result.failure()
        } catch (e: Exception) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    private fun foregroundInfo(p: SyncProgress?): ForegroundInfo {
        val notification = buildProgressNotification(p)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_PROGRESS, notification)
        }
    }

    private fun buildProgressNotification(p: SyncProgress?): Notification {
        val ctx = applicationContext
        val builder = NotificationCompat.Builder(ctx, LocalToCloudApp.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(ctx.getString(R.string.notif_running_title))
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (p != null && p.total > 0) {
            builder.setContentText(ctx.getString(R.string.status_running, p.pairName, p.done, p.total))
            builder.setProgress(p.total, p.done, false)
        } else {
            builder.setContentText(ctx.getString(R.string.status_starting))
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun showSignInNotification() {
        val ctx = applicationContext
        val notification = NotificationCompat.Builder(ctx, LocalToCloudApp.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(ctx.getString(R.string.notif_signin_title))
            .setContentText(ctx.getString(R.string.notif_signin_text))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_SIGN_IN, notification)
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            applicationContext, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val KEY_PAIR = "pair"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_UPLOADED = "uploaded"
        const val KEY_FAILED = "failed"
        private const val NOTIFICATION_PROGRESS = 1
        private const val NOTIFICATION_SIGN_IN = 2
    }
}
