package com.mt.internetbridge.sender

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val enabled = context.getSharedPreferences("mt_bridge_sender", Context.MODE_PRIVATE).getBoolean("auto_start", false)
        if (!enabled) return
        try {
            val service = Intent(context, MeshRelayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service) else context.startService(service)
        } catch (e: Exception) {
            Log.e("MTBridgeSender", "Could not resume relay after boot; open Sender once to restart it", e)
        }
    }
}
