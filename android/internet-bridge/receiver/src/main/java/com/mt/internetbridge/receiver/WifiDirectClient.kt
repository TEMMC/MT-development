package com.mt.internetbridge.receiver

import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log

/** Wi-Fi Direct peer discovery and connection; no ordinary Wi-Fi scan/hotspot APIs. */
internal class WifiDirectClient(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context.applicationContext, Looper.getMainLooper()) {
        Log.e(TAG, "Wi-Fi Direct channel disconnected")
    }

    fun discover(onPeers: (List<WifiP2pDevice>) -> Unit, onError: (String) -> Unit) {
        manager.discoverPeers(channel, action(onError) {
            manager.requestPeers(channel) { list -> onPeers(list.deviceList.toList()) }
        })
    }

    fun connect(device: WifiP2pDevice, onConnected: (String) -> Unit, onError: (String) -> Unit) {
        val config = WifiP2pConfig.Builder().setDeviceAddress(device.deviceAddress).build()
        manager.connect(channel, config, action(onError) {
            manager.requestConnectionInfo(channel) { info ->
                val host = info.groupOwnerAddress?.hostAddress
                if (info.groupFormed && !host.isNullOrBlank()) onConnected(host)
                else onError("Wi-Fi Direct group formed without a reachable group-owner address")
            }
        })
    }

    private fun action(onError: (String) -> Unit, onSuccess: () -> Unit) =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() = onSuccess()
            override fun onFailure(reason: Int) = onError("Wi-Fi Direct operation failed (code $reason)")
        }

    companion object { private const val TAG = "MTBridgeP2P" }
}
