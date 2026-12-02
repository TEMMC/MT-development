package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var link: EditText
    private lateinit var nodes: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; text = "Not connected. Join a Sender's first-hop mesh invitation." }
        link = EditText(this).apply { hint = "Paste a meshrabiya:// invitation from a Sender" }
        nodes = TextView(this).apply { textSize = 14f; text = "Reachable mesh nodes will appear here." }
        val start = Button(this).apply { text = "Start automatic background relay" }
        val connect = Button(this).apply { text = "Join Sender mesh" }
        val vpn = Button(this).apply { text = "Review VPN permission" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Receiver"; textSize = 23f })
            addView(status)
            addView(start)
            addView(link)
            addView(connect)
            addView(TextView(this@MainActivity).apply { text = "Reachable mesh nodes"; textSize = 17f })
            addView(nodes)
            addView(vpn)
            addView(TextView(this@MainActivity).apply {
                text = "The Receiver can join and relay multi-hop mesh traffic. The device-wide internet VPN gateway is not active in this build."
            })
        }
        setContentView(layout)
        start.setOnClickListener {
            val missing = missingPermissions()
            if (missing.isNotEmpty()) requestPermissions(missing, 43) else startRelay(null)
        }
        connect.setOnClickListener {
            val invitation = link.text.toString().trim()
            if (!invitation.startsWith("meshrabiya://")) {
                status.text = "Paste a valid Sender mesh invitation first."
            } else {
                val missing = missingPermissions()
                if (missing.isNotEmpty()) requestPermissions(missing, 44) else startRelay(invitation)
            }
        }
        vpn.setOnClickListener {
            val prepare = VpnService.prepare(this)
            if (prepare == null) status.text = "VPN permission is granted, but the traffic tunnel is not integrated yet."
            else startActivityForResult(prepare, 71)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            if (requestCode == 43) startRelay(null)
            if (requestCode == 44) startRelay(link.text.toString().trim())
        } else if (requestCode == 43 || requestCode == 44) {
            status.text = "Grant the requested Nearby devices permissions, then try again."
        }
    }

    private fun missingPermissions(): Array<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            required += Manifest.permission.NEARBY_WIFI_DEVICES
            required += Manifest.permission.POST_NOTIFICATIONS
        } else {
            required += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 31) {
            required += Manifest.permission.BLUETOOTH_SCAN
            required += Manifest.permission.BLUETOOTH_CONNECT
        }
        return required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
    }

    private fun startRelay(invitation: String?) {
        val intent = Intent(this, MeshRelayService::class.java)
        if (invitation != null) intent.putExtra(MeshRelayService.EXTRA_CONNECT_LINK, invitation)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = if (invitation == null) "Starting relay…" else "Joining Sender mesh…"
        window.decorView.postDelayed({ refresh() }, 1500)
    }

    private fun refresh() {
        val prefs = getSharedPreferences(MeshRelayService.PREFS, MODE_PRIVATE)
        status.text = prefs.getString("status", status.text.toString())
        nodes.text = prefs.getString("nodes", "").takeUnless { it.isNullOrBlank() } ?: "No reachable mesh nodes yet."
    }

    @Deprecated("Deprecated by Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 71) status.text =
            if (resultCode == RESULT_OK) "VPN permission granted. VPN traffic forwarding is not active yet."
            else "VPN permission not granted."
    }
}
