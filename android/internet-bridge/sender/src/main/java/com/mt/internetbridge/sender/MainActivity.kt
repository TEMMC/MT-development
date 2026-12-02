package com.mt.internetbridge.sender

import android.app.Activity
import android.os.Bundle
import android.content.Context
import android.net.wifi.p2p.WifiP2pManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; text = "Ready. Wi-Fi Direct is the preferred transport." }
        val discover = Button(this).apply { text = "Find receiver (Wi-Fi Direct)" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Sender"; textSize = 23f })
            addView(status)
            addView(discover)
            addView(TextView(this@MainActivity).apply {
                text = "Build 0.1.0-alpha • Setup and discovery prototype. Internet forwarding is not enabled in this build."
            })
        }
        setContentView(layout)
        manager = getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        channel = manager?.initialize(this, mainLooper, null)
        discover.setOnClickListener {
            val m = manager
            val c = channel
            if (m == null || c == null) {
                status.text = "Wi-Fi Direct is unavailable on this device."
            } else {
                try {
                    m.discoverPeers(c, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { status.text = "Peer discovery started. Keep Wi-Fi enabled." }
                        override fun onFailure(reason: Int) { status.text = "Discovery failed (code $reason). Check Wi-Fi and Nearby devices permission." }
                    })
                } catch (e: SecurityException) {
                    status.text = "Allow Nearby devices permission, then try again."
                }
            }
        }
    }
}
