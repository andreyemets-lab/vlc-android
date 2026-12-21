// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.autoshow

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import org.videolan.resources.util.registerReceiverCompat
import org.videolan.vlc.R
import org.videolan.vlc.StartActivity

/**
 * Keeps the application running to know when the TV leaves the standby: the system only tells it
 * to the running applications.
 */
class AutoShowService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            openLater(WAKE_UP_DELAY)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, createNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        registerReceiverCompat(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON), false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_OPEN, false) == true) openLater(BOOT_DELAY)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    /** Lets the TV show its home screen first, otherwise it would cover the player */
    private fun openLater(delay: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ AutoShow.open(this) }, delay)
    }

    private fun createNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_tv)
        .setContentTitle(getString(R.string.tvfork_autoshow))
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, StartActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setOngoing(true)
        .build()
        .also {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService<NotificationManager>()?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.tvfork_autoshow), NotificationManager.IMPORTANCE_MIN)
            )
        }

    companion object {
        const val EXTRA_OPEN = "open"
        private const val CHANNEL_ID = "tvfork_autoshow"
        private const val NOTIFICATION_ID = 148
        private const val BOOT_DELAY = 6_000L
        private const val WAKE_UP_DELAY = 1_500L
    }
}
