package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.net.VpnService
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var peersView: LinearLayout
    private var p2p: WifiDirectClient? = null
    private var peers: List<WifiP2pDevice> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p2p = WifiDirectClient(this)
        status = TextView(this).apply { textSize = 16f; text = "Discover nearby MT Internet Bridge Senders using Wi-Fi Direct." }
        peersView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scan = Button(this).apply { text = "Discover nearby Senders" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Receiver"; textSize = 23f })
            addView(status)
            addView(scan)
            addView(peersView)
            addView(TextView(this@MainActivity).apply {
                text = "Uses Wi-Fi Direct peer discovery. It does not scan normal Wi-Fi access points or enable a hotspot."
            })
        }
        setContentView(layout)
        scan.setOnClickListener { withPermissions { discover() } }
        withPermissions { discover() }
    }

    private fun withPermissions(action: () -> Unit) {
        val required = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) required += Manifest.permission.NEARBY_WIFI_DEVICES
        val missing = required.distinct().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) action() else requestPermissions(missing.toTypedArray(), 41)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) discover()
        else if (requestCode == 41) status.text = "Grant Nearby Wi-Fi and Location permissions, then discover again."
    }

    private fun discover() {
        status.text = "Discovering Wi-Fi Direct peers…"
        p2p?.discover({ found ->
            peers = found
            peersView.removeAllViews()
            if (found.isEmpty()) {
                status.text = "No Wi-Fi Direct peers found. Keep Sender running nearby and try again."
            } else {
                status.text = "Found ${found.size} Wi-Fi Direct peer(s). Select the Sender."
                found.forEach { device ->
                    peersView.addView(Button(this).apply {
                        text = "${device.deviceName.ifBlank { "Nearby device" }} • ${device.statusLabel()}"
                        setOnClickListener { requestPairingPassword(device) }
                    })
                }
            }
        }, { error -> status.text = error })
    }

    private fun requestPairingPassword(device: WifiP2pDevice) {
        val input = EditText(this).apply {
            hint = "Enter Sender pairing password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle("Pair with Sender")
            .setMessage("Enter the Sender pairing password").setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Connect") { _, _ ->
                if (input.text.toString().toCharArray().contentEquals(BridgeSecurity.PAIRING_PASSWORD)) {
                    join(device)
                } else status.text = "Incorrect Sender password."
            }.show()
    }

    private fun join(device: WifiP2pDevice) {
        status.text = "Connecting to ${device.deviceName} over Wi-Fi Direct…"
        p2p?.connect(device, { host ->
            getSharedPreferences("mt_bridge_mesh_status", MODE_PRIVATE).edit().putString("p2p_host", host).apply()
            status.text = "Wi-Fi Direct connected to $host. Authenticated SOCKS5 and VPN data forwarding are not active yet."
        }, { error -> status.text = error })
    }

    private fun WifiP2pDevice.statusLabel(): String = when (status) {
        WifiP2pDevice.AVAILABLE -> "Available"
        WifiP2pDevice.CONNECTED -> "Connected"
        WifiP2pDevice.INVITED -> "Invited"
        WifiP2pDevice.FAILED -> "Failed"
        else -> "Unavailable"
    }
}
