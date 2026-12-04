package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.TrafficStats
import android.net.VpnService
import android.content.Intent
import android.app.Activity.RESULT_OK
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import java.util.Locale
import android.widget.TextView
import java.net.InetAddress
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var speedMeter: TextView
    private lateinit var peersView: LinearLayout
    private lateinit var speedView: TextView
    private var speedReceiverRegistered = false
    private val speedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BridgeVpnService.ACTION_SPEED) return
            val bytes = intent.getLongExtra(BridgeVpnService.EXTRA_RX_BYTES, 0L)
            val rate = intent.getLongExtra(BridgeVpnService.EXTRA_RX_BPS, 0L)
            speedView.text = "Incoming data\n" + formatRate(rate) + "\nTotal received: " + formatBytes(bytes)
        }
    }
    private var p2p: WifiDirectClient? = null
    private var peers: List<WifiP2pDevice> = emptyList()
    private var pendingHost: String? = null
    private val meterHandler = Handler(Looper.getMainLooper())
    private var lastRxBytes = TrafficStats.UNSUPPORTED.toLong()
    private var totalReceived = 0L
    private var lastMeterTime = 0L
    private var meterInterface: String? = null
    private var meterHost: String? = null

    companion object { private const val VPN_REQUEST = 42 }

    private val meterTask = object : Runnable {
        override fun run() {
            updateSpeedMeter()
            meterHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p2p = WifiDirectClient(this)
        status = TextView(this).apply { textSize = 16f; text = "Discover nearby MT Internet Bridge Senders using Wi-Fi Direct." }
        speedView = TextView(this).apply { textSize = 20f; text = "Incoming data\nWaiting for VPN traffic…\nTotal received: 0 B"; setPadding(0, 20, 0, 20) }
        speedMeter = TextView(this).apply {
            textSize = 18f
            setPadding(16, 18, 16, 18)
            text = "Incoming: waiting for Receiver connection…"
            setBackgroundColor(0xFFE8F5E9.toInt())
        }
        peersView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scan = Button(this).apply { text = "Discover nearby Senders" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Receiver"; textSize = 23f })
            addView(status)
            addView(speedMeter)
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

    override fun onResume() {
        super.onResume()
        meterHost = getSharedPreferences("mt_bridge_mesh_status", MODE_PRIVATE).getString("p2p_host", null)
        resetMeterBaseline()
        meterHandler.removeCallbacks(meterTask)
        meterHandler.post(meterTask)
    }

    override fun onPause() {
        meterHandler.removeCallbacks(meterTask)
        super.onPause()
    }

    private fun resetMeterBaseline() {
        meterInterface = meterHost?.let(::findPeerInterface)
        lastRxBytes = readIncomingBytes()
        lastMeterTime = System.currentTimeMillis()
        totalReceived = 0L
        speedMeter.text = if (meterHost.isNullOrBlank()) {
            "Incoming: waiting for Receiver connection…"
        } else {
            "Incoming: connected • measuring Wi-Fi Direct traffic…"
        }
    }

    private fun updateSpeedMeter() {
        val host = getSharedPreferences("mt_bridge_mesh_status", MODE_PRIVATE).getString("p2p_host", null)
        if (host != meterHost) {
            meterHost = host
            meterInterface = host?.let(::findPeerInterface)
            resetMeterBaseline()
            return
        }
        if (host.isNullOrBlank()) {
            speedMeter.text = "Incoming: waiting for Receiver connection…"
            return
        }
        if (meterInterface == null) meterInterface = findPeerInterface(host)
        val now = System.currentTimeMillis()
        val current = readIncomingBytes()
        val previous = lastRxBytes
        val elapsed = (now - lastMeterTime).coerceAtLeast(1L) / 1000.0
        val received = if (previous >= 0L && current >= previous) current - previous else 0L
        totalReceived += received
        val bytesPerSecond = received / elapsed
        speedMeter.text = "Incoming: ${formatRate(bytesPerSecond)}\nReceived this session: ${formatBytes(totalReceived)}"
        lastRxBytes = current
        lastMeterTime = now
    }

    private fun readIncomingBytes(): Long {
        val iface = meterInterface
        if (!iface.isNullOrBlank()) {
            val bytes = TrafficStats.getRxBytes(iface)
            if (bytes != TrafficStats.UNSUPPORTED) return bytes
        }
        val uidBytes = TrafficStats.getUidRxBytes(Process.myUid())
        return if (uidBytes == TrafficStats.UNSUPPORTED) -1L else uidBytes
    }

    private fun findPeerInterface(host: String): String? {
        return try {
            val target = InetAddress.getByName(host).address
            val cm = getSystemService(ConnectivityManager::class.java)
            cm.allNetworks.firstNotNullOfOrNull { network ->
                val links: LinkProperties = cm.getLinkProperties(network) ?: return@firstNotNullOfOrNull null
                val matches = links.linkAddresses.any { link ->
                    val local = link.address.address
                    if (local.size != target.size) return@any false
                    val prefix = link.prefixLength
                    val whole = prefix / 8
                    val bits = prefix % 8
                    for (i in 0 until whole) if (local[i] != target[i]) return@any false
                    if (bits > 0) {
                        val mask = (0xff shl (8 - bits)) and 0xff
                        if ((local[whole].toInt() and mask) != (target[whole].toInt() and mask)) return@any false
                    }
                    true
                }
                if (matches) links.interfaceName else null
            }
        } catch (_: Throwable) { null }
    }

    private fun formatRate(bytesPerSecond: Double): String {
        return when {
            bytesPerSecond >= 1_000_000.0 -> String.format(Locale.getDefault(), "%.2f MB/s", bytesPerSecond / 1_000_000.0)
            bytesPerSecond >= 1_000.0 -> String.format(Locale.getDefault(), "%.1f KB/s", bytesPerSecond / 1_000.0)
            else -> String.format(Locale.getDefault(), "%.0f B/s", bytesPerSecond)
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.getDefault(), "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.getDefault(), "%.2f MB", bytes / 1_000_000.0)
        bytes >= 1_000L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }


    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BridgeVpnService.ACTION_SPEED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(speedReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(speedReceiver, filter)
        speedReceiverRegistered = true
    }

    override fun onStop() {
        if (speedReceiverRegistered) {
            unregisterReceiver(speedReceiver)
            speedReceiverRegistered = false
        }
        super.onStop()
    }

    private fun formatRate(bytesPerSecond: Long): String {
        val bits = bytesPerSecond * 8.0
        return if (bits >= 1_000_000) String.format(Locale.US, "%.2f Mbps", bits / 1_000_000)
        else String.format(Locale.US, "%.0f Kbps", bits / 1_000)
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%.2f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> bytes.toString() + " B"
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
            meterHost = host
            meterInterface = findPeerInterface(host)
            resetMeterBaseline()
            pendingHost = host
            val consent = VpnService.prepare(this)
            if (consent != null) startActivityForResult(consent, VPN_REQUEST) else startVpn(host)
        }, { error -> status.text = error })
    }

    @Deprecated("Activity result API retained for minSdk compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN_REQUEST) {
            val host = pendingHost
            if (resultCode == RESULT_OK && !host.isNullOrBlank()) startVpn(host)
            else status.text = "VPN permission was not granted. Traffic is not routed."
        }
    }

    private fun startVpn(host: String) {
        val service = Intent(this, BridgeVpnService::class.java).putExtra(BridgeVpnService.EXTRA_HOST, host)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
        status.text = "Starting authenticated VPN tunnel through $host…"
    }

    private fun WifiP2pDevice.statusLabel(): String = when (status) {
        WifiP2pDevice.AVAILABLE -> "Available"
        WifiP2pDevice.CONNECTED -> "Connected"
        WifiP2pDevice.INVITED -> "Invited"
        WifiP2pDevice.FAILED -> "Failed"
        else -> "Unavailable"
    }
}
