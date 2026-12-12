package com.jnaeemx.localtocloud.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.jnaeemx.localtocloud.data.AppSettings
import java.util.concurrent.TimeUnit

object SyncScheduler {
    const val PERIODIC = "auto-backup"
    const val NOW = "backup-now"

    private fun networkType(settings: AppSettings) =
        if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

    /** (Re)schedules the automatic backup using the current settings. */
    fun schedule(context: Context) {
        val settings = AppSettings(context)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType(settings))
            .setRequiresCharging(settings.chargingOnly)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(
            settings.intervalMinutes.toLong(), TimeUnit.MINUTES,
        ).setConstraints(constraints).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Runs a backup as soon as the network allows. Respects the Wi-Fi only setting. */
    fun syncNow(context: Context) {
        val settings = AppSettings(context)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType(settings))
            .build()
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
            .build()
        // KEEP: tapping again while a backup is waiting or running doesn't interrupt it.
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }
}
