package com.w2q.watch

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
import androidx.core.app.ServiceCompat
import com.w2q.bt.LinkManager

/**
 * Keeps the RFCOMM transfer alive while the Galaxy Watch 7 screen dims / wrist drops.
 * Uses foregroundServiceType="connectedDevice" on Wear OS 5 (API 34+).
 */
class WatchTransferService : Service(), LinkManager.Observer {
    companion object {
        private const val CHANNEL_ID = "w2q_transfer"
        private const val NOTIF_ID = 10
        private const val ACTION_STOP = "com.w2q.watch.STOP"

        fun start(ctx: Context) {
            val i = Intent(ctx, WatchTransferService::class.java)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, WatchTransferService::class.java).setAction(ACTION_STOP)
            ctx.startService(i)
        }
    }

    private lateinit var link: LinkManager

    override fun onCreate() {
        super.onCreate()
        link = LinkManager.get(this)
        link.setLocalName("${Build.MANUFACTURER} ${Build.MODEL}")
        link.addObserver(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            link.disconnect("stopped on watch")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_STICKY
    }

    override fun onLinkChanged() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val s = link.snapshot()
        val text = when (s.state) {
            LinkManager.State.CONNECTED -> getString(R.string.state_connected, s.peer ?: "QIN")
            LinkManager.State.CONNECTING -> getString(R.string.state_connecting)
            LinkManager.State.BT_OFF -> getString(R.string.state_bt_off)
            LinkManager.State.ERROR -> getString(R.string.state_error)
            else -> getString(R.string.state_idle)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        link.removeObserver(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
