package com.mt.internetbridge.receiver

import android.net.VpnService
import android.content.Intent

/** Reserved VPN service declaration. This alpha deliberately does not establish a TUN
 * interface until the authenticated transport and packet-forwarding engine are integrated. */
class BridgeVpnService : VpnService() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
}
