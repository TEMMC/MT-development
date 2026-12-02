package com.mt.internetbridge.sender

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var link: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; text = "Not running. Start the relay to create a mesh node." }
        link = TextView(this).apply { textSize = 12f; setTextIsSelectable(true); text = "Your first-hop invitation appears after startup." }
        val start = Button(this).apply { text = "Start automatic background relay" }
        val share = Button(this).apply { text = "Share mesh invitation" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Sender"; textSize = 23f })
            addView(status)
            addView(start)
            addView(TextView(this@MainActivity).apply { text = "First-hop invitation"; textSize = 17f })
            addView(link)
            addView(share)
            addView(TextView(this@MainActivity).apply {
                text = "This build adds a multi-hop Wi-Fi mesh relay service. The Sender internet gateway and Receiver VPN traffic path are still pending."
            })
        }
        setContentView(layout)
        start.setOnClickListener {
            val missing = missingPermissions()
            if (missing.isNotEmpty()) requestPermissions(missing, 42) else startRelay()
        }
        share.setOnClickListener {
            val value = link.text.toString()
            if (value.startsWith("meshrabiya://")) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value)
                startActivity(Intent.createChooser(send, "Share mesh invitation"))
            } else status.text = "Start the relay and wait for its invitation first."
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 42 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startRelay()
        else if (requestCode == 42) status.text = "Grant the requested Nearby devices permissions, then start the relay."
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

    private fun startRelay() {
        val intent = Intent(this, MeshRelayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = "Starting mesh relay…"
        window.decorView.postDelayed({ refresh() }, 1500)
    }

    private fun refresh() {
        val prefs = getSharedPreferences(MeshRelayService.PREFS, MODE_PRIVATE)
        status.text = prefs.getString("status", status.text.toString())
        link.text = prefs.getString("connect_uri", link.text.toString())
    }
}
