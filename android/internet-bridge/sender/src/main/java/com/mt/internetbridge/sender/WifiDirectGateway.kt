package com.mt.internetbridge.sender

import android.content.Context
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log

/**
 * Wi-Fi Direct group owner. This creates a P2P group only; it never enables
 * Android SoftAP/tethering. A P2P group does not itself share the upstream
 * Internet connection.
 */
internal class WifiDirectGateway(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context.applicationContext, Looper.getMainLooper()) {
        Log.e(TAG, "Wi-Fi Direct channel disconnected")
    }

    fun createGroup(onReady: (Boolean, String) -> Unit) {
        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                manager.requestGroupInfo(channel) { group ->
                    val name = group?.networkName ?: "Wi-Fi Direct group"
                    onReady(group != null, if (group != null) "Wi-Fi Direct group ready: $name" else "Group created; waiting for group details")
                }
            }
            override fun onFailure(reason: Int) {
                onReady(false, "Wi-Fi Direct group creation failed (code $reason)")
            }
        })
    }

    fun removeGroup(onDone: (() -> Unit)? = null) {
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onDone?.invoke() }
            override fun onFailure(reason: Int) { Log.w(TAG, "removeGroup failed: $reason"); onDone?.invoke() }
        })
    }

    companion object { private const val TAG = "MTBridgeP2P" }
}
