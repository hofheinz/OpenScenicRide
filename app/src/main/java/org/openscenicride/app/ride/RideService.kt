// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ride

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.openscenicride.app.MainActivity
import org.openscenicride.app.R
import org.openscenicride.app.log.AppLog

/**
 * Keeps a ride going while the app is not on screen (another app in front, screen locked):
 * a foreground service with an ongoing notification, so Android keeps the app's process, and a
 * partial wake lock, so the Bluetooth polling and the virtual rider keep running. The bike
 * connection itself stays in the view model; this service only keeps it alive. It runs while
 * the bike is connecting, connected or reconnecting (MainViewModel starts and stops it).
 */
class RideService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bike = intent?.getStringExtra(EXTRA_BIKE) ?: "your bike"
        createChannel()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(bike),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: Exception) {
            // For example a missing permission on a new Android version: ride on without it.
            AppLog.e(TAG, "Could not start the background service", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenScenicRide:ride")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKE_LOCK_MS)
                }
            AppLog.d(TAG, "Background riding on ($bike)")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        AppLog.d(TAG, "Background riding off")
        super.onDestroy()
    }

    private fun notification(bike: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Riding with $bike")
            .setContentText("The ride goes on while OpenScenicRide is in the background.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Ride in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the bike is connected, so the ride continues in the background."
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val TAG = "Ride"
        private const val CHANNEL_ID = "ride"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_BIKE = "bike"
        /** A safety net: the wake lock ends by itself after this, even if something goes wrong. */
        private const val MAX_WAKE_LOCK_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context, bikeName: String) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, RideService::class.java).putExtra(EXTRA_BIKE, bikeName))
            } catch (e: Exception) {
                AppLog.e(TAG, "Could not start the background service", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RideService::class.java))
        }
    }
}
