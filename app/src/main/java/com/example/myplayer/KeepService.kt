package com.example.myplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

// Keeps the app alive while audio plays in the background
class KeepService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("play", "Background audio", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "play")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        val open = packageManager.getLaunchIntentForPackage(packageName)!!
        val tap = PendingIntent.getActivity(this, 0, open,
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        startForeground(1, builder.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Vibe Play").setContentText("Background-la play aagudhu")
            .setContentIntent(tap).build())
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { stopSelf() }
}
