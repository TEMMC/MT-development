package com.mt.internetbridge.receiver

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; text = "Ready. Connect to a Sender over Wi-Fi Direct." }
        val vpn = Button(this).apply { text = "Review VPN permission" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "MT Internet Bridge Receiver"; textSize = 23f })
            addView(status)
            addView(vpn)
            addView(TextView(this@MainActivity).apply {
                text = "Build 0.1.0-alpha • VPN consent entry point only. No traffic tunnel is active in this build."
            })
        }
        setContentView(layout)
        vpn.setOnClickListener {
            val prepare = VpnService.prepare(this)
            if (prepare == null) status.text = "VPN permission was already granted."
            else startActivityForResult(prepare, 71)
        }
    }
    @Deprecated("Deprecated by Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 71) status.text =
            if (resultCode == RESULT_OK) "VPN permission granted. Tunnel engine is not included yet."
            else "VPN permission not granted."
    }
}
