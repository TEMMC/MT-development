package com.mt.internetbridge.sender

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var permissionRequestInProgress = false
    private var startupChecks = 0
    private val startupCheck = object : Runnable {
        override fun run() {
            if (!::status.isInitialized || isFinishing) return
            val prefs = getSharedPreferences(MeshRelayService.PREFS, MODE_PRIVATE)
            val current = prefs.getString("status", "Sender is starting…") ?: "Sender is starting…"
            status.text = current
            if (current.startsWith("Mesh node")) {
                hideLauncherAndOpenAppInfo()
            } else if (startupChecks++ < 30 && !current.contains("failed", ignoreCase = true) &&
                !current.contains("could not start", ignoreCase = true)) {
                window.decorView.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; text = "Checking permissions…" }
        val start = Button(this).apply { text = "Start / restore Sender" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply {
                text = "MT Internet Bridge Sender"
                textSize = 23f
            })
            addView(status)
            addView(start)
            addView(TextView(this@MainActivity).apply {
                text = "When the Sender relay is running, its launcher icon is hidden and Android App info opens. Manage or uninstall it from Settings > Apps."
            })
        }
        setContentView(layout)
        start.setOnClickListener { ensurePermissionsAndStart() }
        ensurePermissionsAndStart()
    }

    private fun requiredPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.NEARBY_WIFI_DEVICES
        if (Build.VERSION.SDK_INT >= 31) p += Manifest.permission.BLUETOOTH_SCAN
        return p.distinct().toTypedArray()
    }

    private fun ensurePermissionsAndStart() {
        val missing = requiredPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            if (!permissionRequestInProgress) {
                permissionRequestInProgress = true
                requestPermissions(missing.toTypedArray(), 42)
            }
            status.text = "Grant nearby-device permissions to start Sender."
        } else startRelay()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissionRequestInProgress = false
        if (requestCode == 42) {
            if (requiredPermissions().all {
                    checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
                }) startRelay()
            else status.text = "Permissions are missing. Tap Start / restore Sender to try again."
        }
    }

    private fun startRelay() {
        getSharedPreferences("mt_bridge_sender", MODE_PRIVATE).edit()
            .putBoolean("auto_start", true).apply()
        val intent = Intent(this, MeshRelayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = "Starting local Sender relay…"
        startupChecks = 0
        window.decorView.removeCallbacks(startupCheck)
        window.decorView.postDelayed(startupCheck, 1000)
    }

    private fun hideLauncherAndOpenAppInfo() {
        val alias = ComponentName(this, "$packageName.Launcher")
        try {
            packageManager.setComponentEnabledSetting(
                alias,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            // Android keeps the package visible in Settings > Apps even after its
            // launcher alias is disabled. Open that system page so the user can
            // inspect permissions, battery settings, storage, or uninstall it.
            val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(appInfo)
            finish()
        } catch (e: Exception) {
            status.text = "Sender is running. Its launcher icon is hidden; manage it in Settings > Apps."
        }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) {
            status.text = getSharedPreferences(MeshRelayService.PREFS, MODE_PRIVATE)
                .getString("status", status.text.toString()) ?: status.text
        }
    }
}
