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
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.ustadmobile.meshrabiya.vnet.AndroidVirtualNode
import com.ustadmobile.meshrabiya.vnet.wifi.ConnectBand
import com.ustadmobile.meshrabiya.vnet.wifi.HotspotType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MeshRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dataStore by lazy {
        PreferenceDataStoreFactory.create { applicationContext.preferencesDataStoreFile("mt_internet_bridge_mesh") }
    }
    private val node by lazy {
        AndroidVirtualNode(appContext = applicationContext, dataStore = dataStore)
    }
    @Volatile private var observing = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = notification("Starting multi-hop relay")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!observing) {
            observing = true
            scope.launch {
                try {
                    val result = node.setWifiHotspotEnabled(
                        enabled = true,
                        preferredBand = ConnectBand.BAND_2GHZ,
                        hotspotType = HotspotType.AUTO
                    )
                    if (result?.errorCode != null && result.errorCode != 0) {
                        updateStatus("Could not start Wi-Fi mesh hotspot (code \${result.errorCode})")
                    }
                    node.state.collect { state ->
                        val peers = state.originatorMessages.size
                        val status = "Mesh node \${formatAddress(state.address)} • $peers reachable nodes"
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString("connect_uri", state.connectUri)
                            .putString("status", status)
                            .putInt("peer_count", peers)
                            .putString("nodes", state.originatorMessages.keys.joinToString(",") { formatAddress(it) })
                            .apply()
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status))
                    }
                } catch (e: Exception) {
                    updateStatus("Mesh startup failed: \${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (::node.isInitialized) node.close()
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
            @Suppress("DEPRECATION") Notification.Builder(this)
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
                NotificationChannel(CHANNEL_ID, "MT Internet Bridge relay", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun formatAddress(value: Int): String =
        "\${(value ushr 24) and 255}.\${(value ushr 16) and 255}.\${(value ushr 8) and 255}.\${value and 255}"

    companion object {
        const val PREFS = "mt_bridge_mesh_status"
        const val NOTIFICATION_ID = 4101
        const val CHANNEL_ID = "mt_bridge_mesh_sender"
    }
}
