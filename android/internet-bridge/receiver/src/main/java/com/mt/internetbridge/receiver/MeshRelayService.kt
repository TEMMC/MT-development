package com.mt.internetbridge.receiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Receiver transport coordinator. P2P pairing is performed by WifiDirectClient.
 * Do not enable SoftAP/hotspot here. VPN forwarding starts only when the
 * authenticated SOCKS5 endpoint and native tun2socks engine are available.
 */
class MeshRelayService : Service() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MT Internet Bridge", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = notification("Waiting for authenticated Sender transport")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIFICATION_ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = intent?.getStringExtra(EXTRA_P2P_HOST)
            ?: getSharedPreferences(PREFS, MODE_PRIVATE).getString("p2p_host", null)
        val message = if (host.isNullOrBlank()) {
            "No Wi-Fi Direct Sender selected"
        } else {
            "Wi-Fi Direct peer connected at $host • SOCKS5/VPN forwarding pending"
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("status", message).apply()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("MT Internet Bridge Receiver")
            .setContentText(text).setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build()
    }

    companion object {
        const val EXTRA_P2P_HOST = "p2p_host"
        const val EXTRA_CONNECT_LINK = "connect_link"
        const val PREFS = "mt_bridge_mesh_status"
        const val NOTIFICATION_ID = 4102
        const val CHANNEL_ID = "mt_bridge_mesh_receiver"
    }
}
