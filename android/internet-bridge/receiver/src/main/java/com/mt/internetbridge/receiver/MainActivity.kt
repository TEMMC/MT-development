package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var nearby: LinearLayout
    private lateinit var wifi: WifiManager
    private var discovered = emptyList<android.net.wifi.ScanResult>()
    private var receiverRegistered = false

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                renderScanResults()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wifi = getSystemService(WIFI_SERVICE) as WifiManager
        status = TextView(this).apply { textSize = 16f; text = "Scan to find nearby MT Internet Bridge Senders." }
        nearby = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scan = Button(this).apply { text = "Scan for nearby Senders" }
        val start = Button(this).apply { text = "Start background relay" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Receiver"; textSize = 23f })
            addView(status)
            addView(scan)
            addView(nearby)
            addView(start)
            addView(TextView(this@MainActivity).apply {
                text = "Keep Wi-Fi and Location enabled while scanning. Sender hotspots are listed first when their mesh name is visible."
            })
        }
        setContentView(layout)
        scan.setOnClickListener { withPermissions { scanNearby() } }
        start.setOnClickListener { withPermissions { startRelay() } }
        withPermissions { scanNearby() }
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(scanReceiver, filter, Context.RECEIVER_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(scanReceiver, filter)
            receiverRegistered = true
        }
    }

    override fun onPause() {
        if (receiverRegistered) {
            try { unregisterReceiver(scanReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onPause()
    }

    private fun withPermissions(action: () -> Unit) {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.NEARBY_WIFI_DEVICES
        val missing = p.distinct().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) action() else requestPermissions(missing.toTypedArray(), 41)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) scanNearby()
        else if (requestCode == 41) status.text = "Grant Location and Nearby Wi-Fi permissions, then scan again."
    }

    @Suppress("DEPRECATION")
    private fun scanNearby() {
        try {
            if (!wifi.isWifiEnabled) {
                status.text = "Turn on Wi-Fi to find nearby Senders."
                return
            }
            val locationEnabled = if (Build.VERSION.SDK_INT >= 28) {
                val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
                lm.isLocationEnabled
            } else true
            if (!locationEnabled) {
                status.text = "Turn on Android Location in Quick Settings; Wi-Fi scanning requires it on this device."
                return
            }
            status.text = "Scanning nearby Wi-Fi devices… waiting for Android scan results."
            val accepted = wifi.startScan()
            if (!accepted) {
                status.text = "Android throttled the Wi-Fi scan. Showing the latest available results; wait a few seconds and scan again."
                renderScanResults()
            }
        } catch (e: Exception) {
            status.text = "Sender scan failed: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun renderScanResults() {
        try {
            discovered = wifi.scanResults.filter { !it.SSID.isNullOrBlank() }
                .sortedWith(compareByDescending<android.net.wifi.ScanResult> { it.SSID.startsWith("meshr-", true) }.thenByDescending { it.level })
            nearby.removeAllViews()
            if (discovered.isEmpty()) {
                status.text = "No Wi-Fi access points returned. Keep Sender running nearby, enable Location and Wi-Fi, then scan again."
                nearby.addView(TextView(this).apply { text = "No nearby Wi-Fi access points found." })
                return
            }
            val senderCount = discovered.count { it.SSID.startsWith("meshr-", true) }
            status.text = "Found ${discovered.size} access points; ${senderCount} have an MT mesh SSID. Select the meshr- Sender hotspot."
            discovered.forEach { ap ->
                val isMesh = ap.SSID.startsWith("meshr-", true)
                val button = Button(this).apply {
                    text = "${if (isMesh) "MT mesh Sender" else ap.SSID} • ${ap.level} dBm • ${ap.frequency} MHz"
                    isEnabled = isMesh
                }
                button.setOnClickListener { requestPairingPassword(ap.SSID) }
                nearby.addView(button)
            }
        } catch (e: Exception) {
            status.text = "Could not read Wi-Fi scan results: ${e.message}"
        }
    }

    private fun requestPairingPassword(ssid: String) {
        val input = EditText(this).apply {
            hint = "Enter Sender pairing password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle("Connect to $ssid")
            .setMessage("Enter the Sender pairing password").setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ ->
                if (input.text.toString().toCharArray().contentEquals(BridgeSecurity.PAIRING_PASSWORD)) {
                    status.text = "Password accepted. Sender connection handshake is not yet wired to this screen."
                } else status.text = "Incorrect Sender password."
            }.show()
    }

    private fun startRelay() {
        val i = Intent(this, MeshRelayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        status.text = "Starting Receiver mesh relay…"
    }
}
