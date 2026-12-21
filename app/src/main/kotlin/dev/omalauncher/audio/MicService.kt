package dev.omalauncher.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Resources
import android.os.IBinder
import android.util.Log
import androidx.annotation.MainThread
import dev.omalauncher.MainActivity
import dev.omalauncher.R

class MicService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun getResources(): Resources = application?.resources ?: super.getResources()

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.audio_mic_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification =
            Notification
                .Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.audio_mic_on))
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        try {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: SecurityException) {
            Log.w(TAG, "Android refused the microphone in the background", e)
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            wanted = false
        }
        pending = (pending - 1).coerceAtLeast(0)
        if (!wanted && pending == 0) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "microphone"

        private const val ID = 2

        private const val TAG = "MicService"

        private var wanted = false

        private var pending = 0

        @MainThread
        fun set(
            context: Context,
            on: Boolean,
        ) {
            wanted = on
            val intent = Intent(context, MicService::class.java)
            if (!on) {
                if (pending == 0) context.stopService(intent)
                return
            }
            try {
                context.startForegroundService(intent)
                pending++
            } catch (e: IllegalStateException) {
                Log.w(TAG, "can't keep the microphone from the background", e)
            }
        }
    }
}
