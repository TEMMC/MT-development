package com.mt.internetbridge.sender

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Restarts the persistent relay after boot and when network/radio state changes.
 * Android may defer or block background starts; the foreground service is the
 * primary keep-alive mechanism while the app is allowed to run.
 */
class ConnectivityStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val relevant = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.net.conn.CONNECTIVITY_CHANGE" ||
            action == "android.net.wifi.WIFI_STATE_CHANGED" ||
            action == "android.net.wifi.STATE_CHANGE" ||
            action == "android.location.PROVIDERS_CHANGED" ||
            action == Intent.ACTION_AIRPLANE_MODE_CHANGED
        if (!relevant) return

        val enabled = context.getSharedPreferences("mt_bridge_sender", Context.MODE_PRIVATE)
            .getBoolean("auto_start", false)
        if (!enabled) return

        try {
            val service = Intent(context, MeshRelayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service)
            } else {
                context.startService(service)
            }
        } catch (e: Exception) {
            Log.w("MTBridgeSender", "Android deferred automatic relay restart for $action", e)
        }
    }
}
