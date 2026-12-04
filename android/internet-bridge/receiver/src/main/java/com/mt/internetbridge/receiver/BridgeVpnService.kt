package com.mt.internetbridge.receiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import hev.htproxy.TProxyService
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-root VPN: Android supplies the TUN fd; HevSocks5Tunnel forwards its
 * IPv4/IPv6 TCP and UDP packets through the authenticated SOCKS5 peer.
 */
class BridgeVpnService : VpnService() {
    private val starting = AtomicBoolean(false)
    private var tun: ParcelFileDescriptor? = null
    private var boundNetwork: Network? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTunnel()
            stopSelf()
            return START_NOT_STICKY
        }
        val host = intent?.getStringExtra(EXTRA_HOST)
        if (host.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        if (starting.compareAndSet(false, true)) Thread({ startTunnel(host) }, "MTBridgeTun2Socks").start()
        return START_STICKY
    }

    private fun startTunnel(host: String) {
        try {
            val network = findPeerNetwork(host)
                ?: throw IllegalStateException("Wi-Fi Direct network for $host is not available")
            val connectivity = getSystemService(ConnectivityManager::class.java)
            if (!connectivity.bindProcessToNetwork(network)) {
                throw IllegalStateException("Could not bind SOCKS5 transport to Wi-Fi Direct")
            }
            boundNetwork = network

            val builder = Builder()
                .setSession("MT Internet Bridge")
                .setMtu(1500)
                .addAddress("10.77.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addAddress("fd77:7777:7777::2", 128)
                .addRoute("::", 0)
                .addDnsServer("2606:4700:4700::1111")
            // The tunnel engine's own SOCKS sockets must bypass this TUN.
            builder.addDisallowedApplication(packageName)
            builder.setUnderlyingNetworks(arrayOf(network))
            val descriptor = builder.establish()
                ?: throw IllegalStateException("Android did not grant a VPN TUN descriptor")
            tun = descriptor

            val config = File(cacheDir, "mt-bridge-tun2socks.yml")
            val yaml = """
                tunnel:
                  mtu: 1500
                  ipv4: 10.77.0.1
                  ipv6: 'fd77:7777:7777::1'
                  icmp: 'reply'
                socks5:
                  address: '$host'
                  port: 1080
                  username: 'mtbridge'
                  password: '${BridgeSecurity.PAIRING_PASSWORD.concatToString()}'
                  udp: 'udp'
                misc:
                  log-level: info
            """.trimIndent()
            FileOutputStream(config, false).use { it.write(yaml.toByteArray(Charsets.UTF_8)) }

            if (!TProxyService.TProxyStartService(config.absolutePath, descriptor.fd)) {
                throw IllegalStateException("Native tun2socks engine refused to start")
            }
            updateNotification("VPN connected • SOCKS5 transport active")
            Log.i(TAG, "Native tun2socks started for $host")
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start VPN tunnel", t)
            updateNotification("Connection failed: ${t.message ?: t.javaClass.simpleName}")
            stopTunnel()
            stopSelf()
        } finally {
            starting.set(false)
        }
    }

    private fun findPeerNetwork(host: String): Network? {
        val target = InetAddress.getByName(host).address
        val connectivity = getSystemService(ConnectivityManager::class.java)
        return connectivity.allNetworks.firstOrNull { network ->
            val links: LinkProperties = connectivity.getLinkProperties(network) ?: return@firstOrNull false
            links.linkAddresses.any { link ->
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
        }
    }

    private fun stopTunnel() {
        try { if (TProxyService.TProxyIsRunning()) TProxyService.TProxyStopService() } catch (t: Throwable) { Log.w(TAG, "Native stop failed", t) }
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        getSystemService(ConnectivityManager::class.java).bindProcessToNetwork(null)
        boundNetwork = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        stopTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "MT Internet Bridge VPN", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("MT Internet Bridge Receiver")
            .setContentText("Starting secure VPN tunnel")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
    }

    private fun updateNotification(message: String) {
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("MT Internet Bridge Receiver")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true).build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val EXTRA_HOST = "p2p_host"
        const val ACTION_STOP = "com.mt.internetbridge.receiver.STOP_VPN"
        private const val CHANNEL = "mt_bridge_vpn"
        private const val NOTIFICATION_ID = 4202
        private const val TAG = "MTBridgeVPN"
    }
}
