package com.mt.internetbridge.sender

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var permissionRequestInProgress=false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status=TextView(this).apply { textSize=16f; text="Checking permissions…" }
        val start=Button(this).apply { text="Start / restore Sender" }
        val layout=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; setPadding(28,36,28,28)
            addView(TextView(this@MainActivity).apply { text="MT Internet Bridge Sender"; textSize=23f })
            addView(status); addView(start)
            addView(TextView(this@MainActivity).apply {
                text="Sender discovery is local. Keep this service running to be found by nearby Receivers. The pairing password is built into the app and is not displayed here."
            })
        }
        setContentView(layout)
        start.setOnClickListener { ensurePermissionsAndStart() }
        ensurePermissionsAndStart()
    }
    private fun requiredPermissions():Array<String>{
        val p=mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if(Build.VERSION.SDK_INT>=33) p+=Manifest.permission.NEARBY_WIFI_DEVICES
        if(Build.VERSION.SDK_INT>=31) p+=Manifest.permission.BLUETOOTH_SCAN
        return p.distinct().toTypedArray()
    }
    private fun ensurePermissionsAndStart(){
        val missing=requiredPermissions().filter { checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED }
        if(missing.isNotEmpty()){
            if(!permissionRequestInProgress){ permissionRequestInProgress=true; requestPermissions(missing.toTypedArray(),42) }
            status.text="Grant nearby-device permissions to start Sender."
        }else startRelay()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults); permissionRequestInProgress=false
        if(requestCode==42){
            if(requiredPermissions().all { checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }) startRelay()
            else status.text="Permissions are missing. Tap Start / restore Sender to try again."
        }
    }
    private fun startRelay(){
        getSharedPreferences("mt_bridge_sender",MODE_PRIVATE).edit().putBoolean("auto_start",true).apply()
        val i=android.content.Intent(this,MeshRelayService::class.java)
        if(Build.VERSION.SDK_INT>=26) startForegroundService(i) else startService(i)
        status.text="Starting local Sender relay…"
        window.decorView.postDelayed({
            val p=getSharedPreferences(MeshRelayService.PREFS,MODE_PRIVATE)
            status.text=p.getString("status","Sender is starting…") ?: "Sender is starting…"
            if(status.text.startsWith("Mesh node")){
                packageManager.setComponentEnabledSetting(ComponentName(this,"$packageName.Launcher"),PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)
                status.text="Sender is active in the background. Its launcher icon is hidden."
            }
        },2500)
    }
    override fun onResume(){ super.onResume(); if(::status.isInitialized) status.text=getSharedPreferences(MeshRelayService.PREFS,MODE_PRIVATE).getString("status",status.text.toString()) ?: status.text }
}
