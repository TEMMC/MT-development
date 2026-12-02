package com.mt.internetbridge.sender

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
    private lateinit var link: TextView
    private lateinit var password: EditText
    private var permissionRequestInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize=16f; text="Checking required permissions…" }
        link = TextView(this).apply { textSize=12f; setTextIsSelectable(true); text="Your nearby mesh invitation appears after startup." }
        password = EditText(this).apply { hint="Invitation password"; setText("1*#Getinhere"); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val start=Button(this).apply { text="Start / restore Sender" }
        val share=Button(this).apply { text="Share password-protected invitation" }
        val layout=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; setPadding(28,36,28,28)
            addView(TextView(this@MainActivity).apply { text="MT Internet Bridge Sender"; textSize=23f })
            addView(status); addView(start)
            addView(TextView(this@MainActivity).apply { text="Nearby invitation"; textSize=17f })
            addView(link); addView(TextView(this@MainActivity).apply { text="Link password (Receiver must enter the same password)" }); addView(password); addView(share)
            addView(TextView(this@MainActivity).apply { text="The mesh relay stays active as an Android foreground service. Internet gateway forwarding is not included in this build." })
        }
        setContentView(layout)
        start.setOnClickListener { ensurePermissionsAndStart() }
        share.setOnClickListener {
            val value=link.text.toString()
            if(value.startsWith("meshrabiya://")) {
                try {
                    val protected=InvitationCrypto.encrypt(value,password.text.toString().toCharArray())
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,protected),"Share password-protected MT Bridge link"))
                } catch(e:Exception) { status.text="Could not protect invitation: ${e.message}" }
            } else status.text="The Sender has not produced an invitation yet."
        }
        ensurePermissionsAndStart()
    }

    private fun requiredPermissions(): Array<String> {
        val p=mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if(Build.VERSION.SDK_INT>=33){ p+=Manifest.permission.NEARBY_WIFI_DEVICES; p+=Manifest.permission.POST_NOTIFICATIONS }
        if(Build.VERSION.SDK_INT>=31){ p+=Manifest.permission.BLUETOOTH_SCAN; p+=Manifest.permission.BLUETOOTH_CONNECT }
        return p.distinct().toTypedArray()
    }
    private fun ensurePermissionsAndStart() {
        val missing=requiredPermissions().filter { checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED }
        if(missing.isNotEmpty()) {
            if(!permissionRequestInProgress){ permissionRequestInProgress=true; requestPermissions(missing.toTypedArray(),42) }
            status.text="Grant the requested permissions to start local mesh sharing."
        } else startRelay()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults); permissionRequestInProgress=false
        if(requestCode==42) {
            if(requiredPermissions().all { checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }) startRelay()
            else status.text="Some permissions are still missing. Tap Start / restore Sender to review them."
        }
    }
    private fun startRelay() {
        getSharedPreferences("mt_bridge_sender",MODE_PRIVATE).edit().putBoolean("auto_start",true).apply()
        val i=Intent(this,MeshRelayService::class.java)
        if(Build.VERSION.SDK_INT>=26) startForegroundService(i) else startService(i)
        status.text="Starting local mesh relay…"
        window.decorView.postDelayed({
            refresh()
            if(status.text.toString().startsWith("Mesh node")) {
                packageManager.setComponentEnabledSetting(ComponentName(this,"$packageName.Launcher"),PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)
                status.text="Sender is running in the background. Its launcher icon is hidden."
            }
        },2500)
    }
    override fun onResume(){ super.onResume(); refresh() }
    private fun refresh(){
        val p=getSharedPreferences(MeshRelayService.PREFS,MODE_PRIVATE)
        status.text=p.getString("status",status.text.toString())
        link.text=p.getString("connect_uri",link.text.toString())
    }
}
