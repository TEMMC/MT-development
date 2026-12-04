package com.mt.internetbridge.sender

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** Root-only IPv4 gateway for a Wi-Fi Direct p2p* group-owner interface.
 * Does not invoke Android tethering or turn on the normal hotspot.
 */
internal class RootNatController {
    @Volatile private var enabled = false
    data class Result(val success: Boolean, val message: String)

    fun enable(): Result {
        if (enabled) return Result(true, "Internet forwarding is already active")
        val script = """
            set -eu
            P2P_LINE="$(ip -o -4 addr show | awk '\$2 ~ /^p2p/ && \$3 == "inet" {print \$2, \$4; exit}')"
            [ -n "$P2P_LINE" ] || { echo "No active Wi-Fi Direct p2p interface"; exit 21; }
            set -- $P2P_LINE
            DOWN="$1"; CIDR="$2"
            UP="$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if(\$i=="dev"){print \$(i+1); exit}}')"
            [ -n "$UP" ] || { echo "No active internet route"; exit 22; }
            [ "$UP" != "$DOWN" ] || { echo "Upstream and Wi-Fi Direct interfaces are identical"; exit 23; }
            echo 1 > /proc/sys/net/ipv4/ip_forward
            iptables -w -N MTBRIDGE_FWD 2>/dev/null || iptables -w -F MTBRIDGE_FWD
            iptables -w -C FORWARD -j MTBRIDGE_FWD 2>/dev/null || iptables -w -I FORWARD 1 -j MTBRIDGE_FWD
            iptables -w -A MTBRIDGE_FWD -i "$DOWN" -o "$UP" -s "$CIDR" -j ACCEPT
            iptables -w -A MTBRIDGE_FWD -i "$UP" -o "$DOWN" -d "$CIDR" -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
            iptables -w -t nat -N MTBRIDGE_NAT 2>/dev/null || iptables -w -t nat -F MTBRIDGE_NAT
            iptables -w -t nat -C POSTROUTING -j MTBRIDGE_NAT 2>/dev/null || iptables -w -t nat -I POSTROUTING 1 -j MTBRIDGE_NAT
            iptables -w -t nat -A MTBRIDGE_NAT -s "$CIDR" -o "$UP" -j MASQUERADE
            echo "MTBRIDGE_NAT_OK $DOWN $CIDR $UP"
        """.trimIndent()
        val result = runRoot(script)
        if (result.first == 0 && result.second.contains("MTBRIDGE_NAT_OK")) {
            enabled = true
            return Result(true, "Internet forwarding active: " + result.second.substringAfter("MTBRIDGE_NAT_OK").trim())
        }
        return Result(false, result.second.ifBlank { "Root NAT setup failed (exit ${result.first})" })
    }

    fun disable(): Result {
        val script = """
            set +e
            P2P_LINE="$(ip -o -4 addr show | awk '\$2 ~ /^p2p/ && \$3 == "inet" {print \$2, \$4; exit}')"
            if [ -n "$P2P_LINE" ]; then set -- $P2P_LINE; CIDR="$2"; else CIDR=""; fi
            UP="$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if(\$i=="dev"){print \$(i+1); exit}}')"
            if [ -n "$CIDR" ] && [ -n "$UP" ]; then
              iptables -w -t nat -D POSTROUTING -s "$CIDR" -o "$UP" -j MASQUERADE 2>/dev/null
            fi
            iptables -w -D FORWARD -j MTBRIDGE_FWD 2>/dev/null
            iptables -w -F MTBRIDGE_FWD 2>/dev/null
            iptables -w -X MTBRIDGE_FWD 2>/dev/null
            echo "MTBRIDGE_NAT_CLEANED"
        """.trimIndent()
        val result = runRoot(script)
        enabled = false
        return Result(result.first == 0, result.second.ifBlank { "NAT rules cleaned" })
    }

    private fun runRoot(command: String): Pair<Int, String> = try {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            -1 to "Root command timed out"
        } else process.exitValue() to output.trim()
    } catch (e: Exception) {
        Log.e("MTBridgeNAT", "Root command failed", e)
        -1 to "${e.javaClass.simpleName}: ${e.message}"
    }
}
