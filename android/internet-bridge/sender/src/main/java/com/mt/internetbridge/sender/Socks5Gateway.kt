package com.mt.internetbridge.sender

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * RFC 1928 SOCKS5 server with RFC 1929 username/password authentication.
 * TCP CONNECT and UDP ASSOCIATE are supported. All destination sockets are
 * created on the selected upstream Network, never on the Wi-Fi Direct link.
 */
internal class Socks5Gateway(context: Context) : Closeable {
    private val app = context.applicationContext
    private val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val running = AtomicBoolean(false)
    private val workers = Executors.newCachedThreadPool()
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var upstream: Network? = null
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun start(onStatus: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress(PORT))
            listener = server

            // Track the actual Internet uplink continuously. Wi-Fi Direct is
            // not an upstream Internet network and VPN networks are excluded.
            val request = android.net.NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshUpstream(onStatus)
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    refreshUpstream(onStatus)
                }
                override fun onLost(network: Network) {
                    if (upstream == network) upstream = null
                    refreshUpstream(onStatus)
                }
            }
            networkCallback = callback
            connectivity.registerNetworkCallback(request, callback)
            refreshUpstream(onStatus)

            workers.execute {
                while (running.get()) {
                    try {
                        val client = server.accept()
                        workers.execute {
                            val network = upstream
                            if (network == null) {
                                try { client.close() } catch (_: Throwable) {}
                            } else handleClient(client, network)
                        }
                    } catch (e: java.net.SocketException) {
                        if (running.get()) Log.w(TAG, "SOCKS listener socket closed unexpectedly", e)
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            running.set(false)
            Log.e(TAG, "SOCKS5 gateway startup failed", t)
            onStatus("SOCKS5 gateway startup error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun refreshUpstream(onStatus: (String) -> Unit) {
        val selected = try { selectUpstream() } catch (_: Throwable) { null }
        val previous = upstream
        upstream = selected
        if (selected == null) {
            onStatus("Waiting for Internet uplink — turn on Wi-Fi or mobile data")
        } else if (selected != previous) {
            val caps = connectivity.getNetworkCapabilities(selected)
            val type = when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "mobile data"
                else -> "Internet"
            }
            onStatus("Internet uplink ready ($type); authenticated SOCKS5 gateway listening on port $PORT")
        }
    }

    /**
     * Pick a usable upstream network. Prefer Android's default network, then
     * fall back to an available Wi-Fi, cellular, or Ethernet network.
     * Wi-Fi Direct P2P and VPN transports are deliberately not selected.
     */
    private fun selectUpstream(): Network? {
        fun usable(network: Network?): Boolean {
            if (network == null) return false
            val caps = connectivity.getNetworkCapabilities(network) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)) return false
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }

        val active = connectivity.activeNetwork
        if (usable(active)) return active
        return connectivity.allNetworks.firstOrNull { usable(it) }
    }

    private fun handleClient(socket: Socket, network: Network) {
        socket.use { client ->
            client.soTimeout = 30_000
            val input = DataInputStream(BufferedInputStream(client.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))
            if (input.readUnsignedByte() != 5) return
            val methods = input.readUnsignedByte()
            var hasPassword = false
            repeat(methods) { if (input.readUnsignedByte() == 2) hasPassword = true }
            if (!hasPassword) { output.write(byteArrayOf(5, 0xff.toByte())); output.flush(); return }
            output.write(byteArrayOf(5, 2)); output.flush()

            if (input.readUnsignedByte() != 1) return
            val userLen = input.readUnsignedByte()
            val username = ByteArray(userLen); input.readFully(username)
            val passLen = input.readUnsignedByte()
            val password = ByteArray(passLen); input.readFully(password)
            val valid = constantTimeEquals(username, USERNAME.toByteArray(Charsets.UTF_8)) && constantTimeEquals(password, BridgeSecurity.PAIRING_PASSWORD.concatToString().toByteArray())
            output.write(byteArrayOf(1, if (valid) 0 else 1)); output.flush()
            if (!valid) return

            if (input.readUnsignedByte() != 5) return
            val command = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()
            val host = readAddress(input, atyp) ?: return
            val port = input.readUnsignedShort()
            when (command) {
                1 -> tcpConnect(client, output, network, host, port)
                3 -> udpAssociate(client, input, output, network)
                else -> reply(output, 7)
            }
        }
    }

    private fun tcpConnect(client: Socket, out: DataOutputStream, network: Network, host: String, port: Int) {
        var remote: Socket? = null
        try {
            remote = network.socketFactory.createSocket()
            remote.connect(InetSocketAddress(host, port), 15_000)
            reply(out, 0)
            val upstreamSocket = remote
            val down = workers.submit { copy(client, upstreamSocket) }
            copy(upstreamSocket, client)
            down.cancel(true)
        } catch (t: Throwable) {
            Log.w(TAG, "SOCKS CONNECT failed: ${t.message}")
            try { reply(out, 5) } catch (_: Throwable) {}
        } finally { try { remote?.close() } catch (_: Throwable) {} }
    }

    private fun udpAssociate(client: Socket, input: DataInputStream, out: DataOutputStream, network: Network) {
        val relay = DatagramSocket(null)
        relay.reuseAddress = true
        relay.bind(InetSocketAddress(0))
        relay.soTimeout = 1_000
        val relayAddress = client.localAddress ?: InetAddress.getByName("0.0.0.0")
        reply(out, 0, relayAddress, relay.localPort)
        val clientAddress = client.inetAddress
        val upstreamSockets = mutableListOf<DatagramSocket>()
        try {
            val buffer = ByteArray(65507)
            while (running.get() && !client.isClosed && !relay.isClosed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    relay.receive(packet)
                    if (packet.address != clientAddress) continue
                    val parsed = parseUdp(packet.data, packet.length) ?: continue
                    val remote = DatagramSocket(null).apply { network.bindSocket(this); bind(InetSocketAddress(0)) }
                    upstreamSockets.add(remote)
                    remote.soTimeout = 3_000
                    remote.send(DatagramPacket(parsed.payload, parsed.payload.size, InetAddress.getByName(parsed.host), parsed.port))
                    workers.execute {
                        try {
                            val response = ByteArray(65507)
                            val result = DatagramPacket(response, response.size)
                            remote.receive(result)
                            val wrapped = wrapUdp(result.address, result.port, result.data.copyOf(result.length))
                            relay.send(DatagramPacket(wrapped, wrapped.size, packet.address, packet.port))
                        } catch (_: Throwable) {
                        } finally { remote.close(); synchronized(upstreamSockets) { upstreamSockets.remove(remote) } }
                    }
                } catch (_: SocketTimeoutException) {
                    if (client.isClosed) break
                }
            }
        } finally {
            relay.close()
            synchronized(upstreamSockets) { upstreamSockets.forEach { it.close() }; upstreamSockets.clear() }
        }
    }

    private data class UdpTarget(val host: String, val port: Int, val payload: ByteArray)
    private fun parseUdp(data: ByteArray, length: Int): UdpTarget? {
        return try {
        if (length < 10 || data[0].toInt() != 0 || data[1].toInt() != 0 || data[2].toInt() != 0) return null
        var p = 4
        val host = when (data[3].toInt() and 0xff) {
            1 -> { val b = data.copyOfRange(p, p + 4); p += 4; InetAddress.getByAddress(b).hostAddress }
            3 -> { val n = data[p++].toInt() and 0xff; val s = String(data, p, n, Charsets.US_ASCII); p += n; s }
            4 -> { val b = data.copyOfRange(p, p + 16); p += 16; InetAddress.getByAddress(b).hostAddress }
            else -> return null
        }
        val port = ((data[p].toInt() and 0xff) shl 8) or (data[p + 1].toInt() and 0xff)
        p += 2
        UdpTarget(host, port, data.copyOfRange(p, length))
    } catch (_: Throwable) { null }
    }

    private fun wrapUdp(address: InetAddress, port: Int, payload: ByteArray): ByteArray {
        val raw = address.address
        val header = if (raw.size == 4) byteArrayOf(0, 0, 0, 1) + raw else byteArrayOf(0, 0, 0, 4) + raw
        return header + byteArrayOf((port shr 8).toByte(), port.toByte()) + payload
    }

    private fun readAddress(input: DataInputStream, atyp: Int): String? = try {
        when (atyp) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
            3 -> ByteArray(input.readUnsignedByte()).also(input::readFully).toString(Charsets.US_ASCII)
            4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
            else -> null
        }
    } catch (_: Throwable) { null }

    private fun reply(out: DataOutputStream, code: Int, address: InetAddress = InetAddress.getByName("0.0.0.0"), port: Int = 0) {
        val raw = address.address
        out.write(byteArrayOf(5, code.toByte(), 0, if (raw.size == 16) 4 else 1))
        out.write(raw); out.writeShort(port); out.flush()
    }

    private fun copy(from: Socket, to: Socket) {
        try {
            val buffer = ByteArray(32 * 1024)
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (running.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count); output.flush()
            }
        } catch (_: Throwable) {
        } finally { try { to.shutdownOutput() } catch (_: Throwable) {} }
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        var diff = a.size xor b.size
        for (i in 0 until maxOf(a.size, b.size)) diff = diff or ((a.getOrElse(i) { 0 }.toInt()) xor (b.getOrElse(i) { 0 }.toInt()))
        return diff == 0
    }

    override fun close() {
        running.set(false)
        try { listener?.close() } catch (_: Throwable) {}
        listener = null
        try { networkCallback?.let { connectivity.unregisterNetworkCallback(it) } } catch (_: Throwable) {}
        networkCallback = null
        upstream = null
        workers.shutdownNow()
    }

    companion object {
        const val PORT = 1080
        private const val USERNAME = "mtbridge"
        private const val TAG = "MTBridgeSOCKS5"
    }
}
