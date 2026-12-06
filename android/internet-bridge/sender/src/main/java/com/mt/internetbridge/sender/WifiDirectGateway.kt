package com.mt.internetbridge.sender

import android.content.Context
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Wi-Fi Direct group owner. This creates a P2P group only; it never enables
 * Android SoftAP/tethering. A P2P group does not itself share the upstream
 * Internet connection.
 *
 * ERROR_BUSY (2) is transient on several Android vendor implementations.
 * We inspect the current group before retrying so an already-created group
 * is reused instead of repeatedly asking the framework to create another.
 */
internal class WifiDirectGateway(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val handler = Handler(Looper.getMainLooper())
    private val channel = manager.initialize(appContext, Looper.getMainLooper()) {
        Log.e(TAG, "Wi-Fi Direct channel disconnected")
    }

    private var finished = false
    private var attempts = 0
    private var callback: ((Boolean, String) -> Unit)? = null

    fun createGroup(onReady: (Boolean, String) -> Unit) {
        if (callback != null && !finished) return
        callback = onReady
        finished = false
        attempts = 0
        inspectExistingGroup()
    }

    private fun inspectExistingGroup() {
        if (finished) return
        try {
            manager.requestGroupInfo(channel) { group ->
                if (group != null) {
                    complete(true, readyMessage(group))
                } else {
                    requestCreate()
                }
            }
        } catch (e: SecurityException) {
            complete(false, "Wi-Fi Direct permission is missing: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Could not inspect Wi-Fi Direct group", e)
            requestCreate()
        }
    }

    private fun requestCreate() {
        if (finished) return
        attempts++
        try {
            manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // Android reports success before all group details are
                    // necessarily available. Poll briefly rather than fail.
                    verifyCreatedGroup(0)
                }

                override fun onFailure(reason: Int) {
                    when (reason) {
                        WifiP2pManager.BUSY -> handleBusy()
                        WifiP2pManager.P2P_UNSUPPORTED ->
                            complete(false, "Wi-Fi Direct is not supported by this device (code $reason)")
                        else ->
                            complete(false, "Wi-Fi Direct group creation failed (code $reason)")
                    }
                }
            })
        } catch (e: SecurityException) {
            complete(false, "Wi-Fi Direct permission is missing: ${e.message}")
        } catch (e: Exception) {
            complete(false, "Could not request Wi-Fi Direct group: ${e.message}")
        }
    }

    private fun handleBusy() {
        if (finished) return
        // BUSY can mean another request is still completing or a group was
        // created despite the callback reporting BUSY. Always inspect first.
        try {
            manager.requestGroupInfo(channel) { group ->
                if (group != null) {
                    complete(true, readyMessage(group))
                } else if (attempts < MAX_ATTEMPTS) {
                    handler.postDelayed({ requestCreate() }, retryDelay(attempts))
                } else {
                    // Clear a stale/half-created group once, then make one
                    // final delayed attempt. Do not loop indefinitely.
                    manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { scheduleFinalAttempt() }
                        override fun onFailure(reason: Int) {
                            Log.w(TAG, "Cleanup after BUSY failed: $reason")
                            scheduleFinalAttempt()
                        }
                    })
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not inspect group after BUSY", e)
            if (attempts < MAX_ATTEMPTS) {
                handler.postDelayed({ requestCreate() }, retryDelay(attempts))
            } else {
                complete(false, "Wi-Fi Direct is busy. Turn Wi-Fi off and on, then tap Start / restore Sender again.")
            }
        }
    }

    private fun scheduleFinalAttempt() {
        handler.postDelayed({
            if (!finished) {
                attempts = 0
                requestCreate()
            }
        }, 1800L)
    }

    private fun verifyCreatedGroup(check: Int) {
        if (finished) return
        try {
            manager.requestGroupInfo(channel) { group ->
                if (group != null) {
                    complete(true, readyMessage(group))
                } else if (check < 5) {
                    handler.postDelayed({ verifyCreatedGroup(check + 1) }, 500L)
                } else {
                    complete(false, "Wi-Fi Direct accepted group creation but group details did not become available.")
                }
            }
        } catch (e: Exception) {
            complete(false, "Could not verify Wi-Fi Direct group: ${e.message}")
        }
    }

    private fun readyMessage(group: WifiP2pGroup): String {
        val name = group.networkName?.takeIf { it.isNotBlank() } ?: "Wi-Fi Direct group"
        return "Wi-Fi Direct group ready: $name"
    }

    private fun retryDelay(attempt: Int): Long =
        (700L * attempt.coerceAtLeast(1)).coerceAtMost(3000L)

    private fun complete(ok: Boolean, message: String) {
        if (finished) return
        finished = true
        callback?.invoke(ok, message)
        callback = null
    }

    fun removeGroup(onDone: (() -> Unit)? = null) {
        handler.removeCallbacksAndMessages(null)
        try {
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { onDone?.invoke() }
                override fun onFailure(reason: Int) {
                    Log.w(TAG, "removeGroup failed: $reason")
                    onDone?.invoke()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "removeGroup exception", e)
            onDone?.invoke()
        }
    }

    companion object {
        private const val TAG = "MTBridgeP2P"
        private const val MAX_ATTEMPTS = 6
    }
}
