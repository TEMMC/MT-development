package com.mt.internetbridge.receiver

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
import com.ustadmobile.meshrabiya.vnet.MeshrabiyaConnectLink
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
    private val dataStore by lazy { PreferenceDataStoreFactory.create { applicationContext.preferencesDataStoreFile("mt_internet_bridge_mesh") } }
    private val node by lazy { AndroidVirtualNode(appContext = applicationContext, dataStore = dataStore) }
    @Volatile private var observing = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val n = notification("Starting receiver mesh relay")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(NOTIFICATION_ID, n)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val link = intent?.getStringExtra(EXTRA_CONNECT_LINK)
        if (!observing) {
            observing = true
            scope.launch {
                try {
                    if (!link.isNullOrBlank()) connectTo(link)
                    val result = node.setWifiHotspotEnabled(true, ConnectBand.BAND_2GHZ, HotspotType.AUTO)
                    if (result?.errorCode != null && result.errorCode != 0) {
                        updateStatus("Relay hotspot could not start (Android Wi-Fi error ${result.errorCode}).")
                        observing = false
                        return@launch
                    }
                    node.state.collect { state ->
                        val peers = state.originatorMessages.size
                        val status = "Mesh node ${formatAddress(state.address)} • $peers reachable nodes"
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString("connect_uri", state.connectUri).putString("status", status)
                            .putInt("peer_count", peers)
                            .putString("nodes", state.originatorMessages.keys.joinToString(",") { formatAddress(it) }).apply()
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status))
                    }
                } catch (e: Exception) {
                    Log.e("MTBridgeReceiver", "Mesh startup failed", e)
                    observing = false
                    updateStatus("Mesh startup failed: ${e.javaClass.simpleName}: ${e.message ?: "no detail"}")
                }
            }
        } else if (!link.isNullOrBlank()) scope.launch { try { connectTo(link) } catch (e: Exception) { Log.e("MTBridgeReceiver","Join failed",e); updateStatus("Join failed: ${e.message ?: e.javaClass.simpleName}") } }
        return START_STICKY
    }
    private suspend fun connectTo(raw: String) {
        val config = MeshrabiyaConnectLink.parseUri(raw).hotspotConfig ?: throw IllegalArgumentException("Invitation has no Wi-Fi hotspot details.")
        updateStatus("Joining Sender mesh…")
        node.connectAsStation(config)
        updateStatus("Connected to first-hop relay; discovering nearby mesh nodes…")
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { if (observing) node.close(); scope.cancel(); super.onDestroy() }
    private fun updateStatus(v: String) { getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString("status",v).apply(); getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,notification(v)) }
    private fun notification(t:String):Notification {
        val b=if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.O) Notification.Builder(this,CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("MT Internet Bridge Receiver").setContentText(t).setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build()
    }
    private fun createNotificationChannel(){ if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID,"MT Internet Bridge relay",NotificationManager.IMPORTANCE_LOW)) }
    private fun formatAddress(v:Int)="${(v ushr 24) and 255}.${(v ushr 16) and 255}.${(v ushr 8) and 255}.${v and 255}"
    companion object { const val EXTRA_CONNECT_LINK="connect_link"; const val PREFS="mt_bridge_mesh_status"; const val NOTIFICATION_ID=4102; const val CHANNEL_ID="mt_bridge_mesh_receiver" }
}
