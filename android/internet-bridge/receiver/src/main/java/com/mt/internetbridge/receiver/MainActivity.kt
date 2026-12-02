package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.mt.internetbridge.security.InvitationCrypto

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var link: EditText
    private lateinit var password: EditText
    private lateinit var nodes: TextView
    private lateinit var nearby: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize=16f; text="Not connected. Scan for a nearby Sender or join by invitation." }
        link = EditText(this).apply { hint="Paste a password-protected mtbridge:// link" }
        password = EditText(this).apply { hint="Link password"; setText("1*#Getinhere"); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        nodes = TextView(this).apply { textSize=14f; text="Reachable mesh nodes will appear here." }
        nearby = TextView(this).apply { textSize=14f; text="Nearby Wi-Fi networks have not been scanned." }
        val start=Button(this).apply { text="Start automatic background relay" }
        val scan=Button(this).apply { text="Scan for nearby Sender hotspots" }
        val connect=Button(this).apply { text="Decrypt link and join Sender" }
        val vpn=Button(this).apply { text="Review VPN permission" }
        val layout=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; setPadding(28,36,28,28)
            addView(TextView(this@MainActivity).apply { text="MT Internet Bridge Receiver"; textSize=23f })
            addView(status); addView(start); addView(scan); addView(nearby); addView(link); addView(password); addView(connect)
            addView(TextView(this@MainActivity).apply { text="Reachable mesh nodes"; textSize=17f })
            addView(nodes); addView(vpn)
            addView(TextView(this@MainActivity).apply { text="Wi-Fi mesh transport is active in this build. Bluetooth IP relaying and device-wide Internet VPN forwarding are not implemented yet." })
        }
        setContentView(layout)
        start.setOnClickListener { withPermissions(43) { startRelay(null) } }
        connect.setOnClickListener {
            try {
                val invitation=InvitationCrypto.decrypt(link.text.toString().trim(),password.text.toString().toCharArray())
                withPermissions(44) { startRelay(invitation) }
            } catch(e:Exception) { status.text="Link/password invalid: ${e.message ?: e.javaClass.simpleName}" }
        }
        scan.setOnClickListener { withPermissions(45) { scanNearby() } }
        vpn.setOnClickListener {
            val prepare=VpnService.prepare(this)
            if(prepare==null) status.text="VPN permission is granted, but the traffic tunnel is not integrated yet."
            else startActivityForResult(prepare,71)
        }
    }

    private fun withPermissions(code:Int, action:()->Unit) {
        val required=mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if(Build.VERSION.SDK_INT>=33){ required+=Manifest.permission.NEARBY_WIFI_DEVICES; required+=Manifest.permission.POST_NOTIFICATIONS }
        if(Build.VERSION.SDK_INT>=31){ required+=Manifest.permission.BLUETOOTH_SCAN; required+=Manifest.permission.BLUETOOTH_CONNECT }
        val missing=required.distinct().filter { checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED }
        if(missing.isEmpty()) action() else { pendingAction=action; requestPermissions(missing.toTypedArray(),code) }
    }
    private var pendingAction:(()->Unit)?=null
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(grantResults.isNotEmpty() && grantResults.all { it==PackageManager.PERMISSION_GRANTED }) pendingAction?.invoke()
        else if(requestCode in 43..45) status.text="Grant the requested location and nearby-device permissions, then retry."
        pendingAction=null
    }
    @Suppress("DEPRECATION")
    private fun scanNearby() {
        try {
            val wifi=getSystemService(WIFI_SERVICE) as WifiManager
            if(!wifi.isWifiEnabled){ status.text="Turn on Wi-Fi to scan for nearby Sender hotspots."; return }
            wifi.startScan()
            val results=wifi.scanResults
            val names=results.mapNotNull { ap -> ap.SSID?.takeIf { it.isNotBlank() }?.let { "$it  •  ${ap.level} dBm" } }.distinct().sorted()
            nearby.text=if(names.isEmpty()) "No nearby Wi-Fi access points found. Keep Wi-Fi and Location enabled and scan again." else names.joinToString("\n")
            status.text="Found ${names.size} nearby Wi-Fi access points. Join using the Sender's protected link."
        } catch(e:SecurityException) { status.text="Wi-Fi scan permission denied: ${e.message}" }
        catch(e:Exception) { status.text="Wi-Fi scan failed: ${e.javaClass.simpleName}: ${e.message}" }
    }
    private fun startRelay(invitation:String?) {
        val i=Intent(this,MeshRelayService::class.java)
        if(invitation!=null) i.putExtra(MeshRelayService.EXTRA_CONNECT_LINK,invitation)
        if(Build.VERSION.SDK_INT>=26) startForegroundService(i) else startService(i)
        status.text=if(invitation==null) "Starting relay…" else "Joining Sender mesh…"
        window.decorView.postDelayed({ refresh() },1800)
    }
    override fun onResume(){ super.onResume(); refresh() }
    private fun refresh(){
        val p=getSharedPreferences(MeshRelayService.PREFS,MODE_PRIVATE)
        status.text=p.getString("status",status.text.toString())
        nodes.text=p.getString("nodes","").takeUnless { it.isNullOrBlank() } ?: "No reachable mesh nodes yet."
    }
    @Deprecated("Deprecated by Android API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==71) status.text=if(resultCode==RESULT_OK) "VPN permission granted. VPN traffic forwarding is not active yet." else "VPN permission not granted."
    }
}
