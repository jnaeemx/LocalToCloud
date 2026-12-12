package com.jnaeemx.localtocloud

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.jnaeemx.localtocloud.data.AppSettings
import com.jnaeemx.localtocloud.sync.SyncScheduler

class LocalToCloudApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Make sure automatic backups stay scheduled after updates.
        if (AppSettings(this).accountEmail != null) {
            SyncScheduler.schedule(this)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_SYNC,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_SYNC = "sync"
    }
}
