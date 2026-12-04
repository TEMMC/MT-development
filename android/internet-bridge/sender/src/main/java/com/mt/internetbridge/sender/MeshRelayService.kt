package com.mt.internetbridge.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.ustadmobile.meshrabiya.vnet.AndroidVirtualNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Non-root Sender service.
 *
 * Deliberately does not execute su, modify iptables, enable Android tethering,
 * or start a hotspot. Internet gateway forwarding is reported as unavailable
 * until the non-root Wi-Fi Direct/VPN transport is implemented.
 */
class MeshRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dataStore by lazy {
        PreferenceDataStoreFactory.create {
            applicationContext.preferencesDataStoreFile("mt_internet_bridge_mesh")
        }
    }
    private val node by lazy {
        AndroidVirtualNode(appContext = applicationContext, dataStore = dataStore)
    }
    @Volatile private var observing = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val n = notification("Starting non-root bridge service")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!observing) {
            observing = true
            scope.launch {
                try {
                    updateStatus("Non-root mode • waiting for Wi-Fi Direct transport • internet forwarding not yet available")
                    node.state.collect { state ->
                        val peers = state.originatorMessages.size
                        val status = "Mesh node ${formatAddress(state.address)} • $peers reachable nodes • non-root gateway unavailable"
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString("connect_uri", state.connectUri)
                            .putString("status", status)
                            .putInt("peer_count", peers)
                            .putString("nodes", state.originatorMessages.keys.joinToString(",") { formatAddress(it) })
                            .apply()
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_ID, notification(status))
                    }
                } catch (e: Exception) {
                    Log.e("MTBridgeSender", "Non-root mesh observer failed", e)
                    observing = false
                    updateStatus("Bridge service failed: ${e.javaClass.simpleName}: ${e.message ?: "no detail"}")
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (observing) {
            try { node.close() } catch (e: Exception) {
                Log.w("MTBridgeSender", "Could not close mesh node", e)
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun updateStatus(value: String) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("status", value).apply()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(value))
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setContentTitle("MT Internet Bridge Sender")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MT Internet Bridge relay", NotificationManager.IMPORTANCE_MIN)
                    .apply {
                        setShowBadge(false)
                        description = "Quiet system foreground-service indicator"
                    }
            )
        }
    }

    private fun formatAddress(v: Int) =
        "${(v ushr 24) and 255}.${(v ushr 16) and 255}.${(v ushr 8) and 255}.${v and 255}"

    companion object {
        const val PREFS = "mt_bridge_mesh_status"
        const val NOTIFICATION_ID = 4101
        const val CHANNEL_ID = "mt_bridge_mesh_sender"
    }
}
