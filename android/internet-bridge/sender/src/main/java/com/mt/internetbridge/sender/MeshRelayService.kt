package com.mt.internetbridge.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Non-root Wi-Fi Direct group owner. No Android hotspot/tethering or su calls. */
class MeshRelayService : Service() {
    private var gateway: WifiDirectGateway? = null
    private var socks: Socks5Gateway? = null
    private val handler = Handler(Looper.getMainLooper())
    private var retryCount = 0
    private val retryGroup = object : Runnable {
        override fun run() {
            if (gateway == null) return
            gateway?.createGroup { ok, message ->
                updateStatus(message)
                if (ok) startSocksGateway() else {
                    retryCount++
                    handler.postDelayed(this, (5000L * retryCount.coerceAtMost(6)))
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val n = notification("Starting Wi-Fi Direct group")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else startForeground(NOTIFICATION_ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (gateway == null) gateway = WifiDirectGateway(this)
        handler.removeCallbacks(retryGroup)
        retryCount = 0
        retryGroup.run()
        return START_STICKY
    }

    private fun startSocksGateway() {
        if (socks != null) return
        socks = Socks5Gateway(this).also { server ->
            server.start { status -> updateStatus(status) }
        }
    }

    private fun updateStatus(value: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("status", value).apply()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(value))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        socks?.close()
        socks = null
        gateway?.removeGroup()
        gateway = null
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setContentTitle("MT Internet Bridge Sender")
            .setContentText(text).setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MT Internet Bridge", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    companion object {
        const val PREFS = "mt_bridge_mesh_status"
        const val NOTIFICATION_ID = 4101
        const val CHANNEL_ID = "mt_bridge_mesh_sender"
    }
}
