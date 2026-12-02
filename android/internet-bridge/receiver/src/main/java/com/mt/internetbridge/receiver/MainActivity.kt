package com.mt.internetbridge.receiver

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status:TextView
    private lateinit var nearby:LinearLayout
    private var discovered=emptyList<android.net.wifi.ScanResult>()

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        status=TextView(this).apply{textSize=16f;text="Scan to find nearby MT Internet Bridge Senders."}
        nearby=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val scan=Button(this).apply{text="Scan for nearby Senders"}
        val start=Button(this).apply{text="Start background relay"}
        val layout=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setPadding(28,36,28,28)
            addView(TextView(this@MainActivity).apply{text="MT Internet Bridge Receiver";textSize=23f})
            addView(status);addView(scan);addView(nearby);addView(start)
            addView(TextView(this@MainActivity).apply{
                text="Select a nearby Sender, then enter the pairing password. The password is not prefilled. Wi-Fi mesh discovery is available; the Sender invitation exchange and Internet VPN gateway are not yet integrated."
            })
        }
        setContentView(layout)
        scan.setOnClickListener{withPermissions{scanNearby()}}
        start.setOnClickListener{withPermissions{startRelay()}}
        withPermissions{scanNearby()}
    }
    private fun withPermissions(action:()->Unit){
        val p=mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if(Build.VERSION.SDK_INT>=33)p+=Manifest.permission.NEARBY_WIFI_DEVICES
        if(Build.VERSION.SDK_INT>=31)p+=Manifest.permission.BLUETOOTH_SCAN
        val missing=p.distinct().filter{checkSelfPermission(it)!=android.content.pm.PackageManager.PERMISSION_GRANTED}
        if(missing.isEmpty())action() else requestPermissions(missing.toTypedArray(),41)
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==41 && grantResults.isNotEmpty() && grantResults.all{it==android.content.pm.PackageManager.PERMISSION_GRANTED})scanNearby()
        else if(requestCode==41)status.text="Grant nearby-device permissions, then scan again."
    }
    @Suppress("DEPRECATION")
    private fun scanNearby(){
        try{
            val wifi=getSystemService(WIFI_SERVICE) as WifiManager
            if(!wifi.isWifiEnabled){status.text="Turn on Wi-Fi to find nearby Senders.";return}
            wifi.startScan()
            discovered=wifi.scanResults.filter{!it.SSID.isNullOrBlank()}.sortedByDescending{it.SSID.startsWith("meshr-",true)}
            nearby.removeAllViews()
            if(discovered.isEmpty()){
                status.text="No nearby Wi-Fi access points found. Keep Sender running nearby and scan again."
                nearby.addView(TextView(this).apply{text="No nearby Wi-Fi access points found."})
                return
            }
            status.text="Found ${discovered.size} nearby Wi-Fi access point(s). Sender hotspots are listed first; select the Sender hotspot if visible."
            discovered.forEach{ap->
                val button=Button(this).apply{text="${if(ap.SSID.startsWith("meshr-",true)) "MT Sender" else ap.SSID}  •  ${ap.level} dBm"}
                button.setOnClickListener{requestPairingPassword(ap.SSID)}
                nearby.addView(button)
            }
        }catch(e:Exception){status.text="Sender scan failed: ${e.javaClass.simpleName}: ${e.message}"}
    }
    private fun requestPairingPassword(ssid:String){
        val input=EditText(this).apply{hint="Enter Sender pairing password";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        AlertDialog.Builder(this).setTitle("Connect to $ssid").setMessage("Enter the Sender's pairing password").setView(input)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Continue"){_,_-> 
                if(input.text.toString().toCharArray().contentEquals(BridgeSecurity.PAIRING_PASSWORD)){
                    status.text="Password accepted for $ssid. Secure mesh invitation exchange is not yet connected to this discovery screen."
                }else status.text="Incorrect Sender password."
            }.show()
    }
    private fun startRelay(){
        val i=android.content.Intent(this,MeshRelayService::class.java)
        if(Build.VERSION.SDK_INT>=26)startForegroundService(i) else startService(i)
        status.text="Starting Receiver mesh relay…"
    }
}
