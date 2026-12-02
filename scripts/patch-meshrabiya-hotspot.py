from pathlib import Path

p = Path("vendor/Meshrabiya/lib-meshrabiya/src/main/java/com/ustadmobile/meshrabiya/vnet/wifi/LocalOnlyHotspotManager.kt")
s = p.read_text()
needle = "    private var localOnlyHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null\n"
assert needle in s
s = s.replace(needle, needle + "    private var customConfigAttempted = false\n", 1)
needle = """        override fun onFailed(reason: Int) {
            logger(Log.ERROR, "$logPrefix localOnlyHotspotCallback : onFailed: " +
                    LocalOnlyHotspotState.errorCodeToString(reason), null
            )

            _state.update { prev ->
                prev.copy(
                    status = HotspotStatus.STOPPED,
                    error = reason,
                )
            }
        }
"""
replacement = """        override fun onFailed(reason: Int) {
            logger(Log.ERROR, "$logPrefix localOnlyHotspotCallback : onFailed: " +
                    LocalOnlyHotspotState.errorCodeToString(reason), null
            )

            // Some Android 13/14 vendor Wi-Fi stacks reject the custom SoftAP
            // configuration with ERROR_GENERIC. Retry using the public,
            // system-generated LocalOnlyHotspot API instead of abandoning relay.
            if (Build.VERSION.SDK_INT >= 33 && customConfigAttempted &&
                reason == WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC) {
                customConfigAttempted = false
                _state.update { prev -> prev.copy(status = HotspotStatus.STARTING, error = 0) }
                try {
                    logger(Log.WARN, "$logPrefix custom SoftAP rejected; retrying standard LocalOnlyHotspot", null)
                    wifiManager.startLocalOnlyHotspot(this, null)
                    return
                } catch (e: Exception) {
                    logger(Log.ERROR, "$logPrefix standard LocalOnlyHotspot fallback failed", e)
                }
            }

            _state.update { prev ->
                prev.copy(
                    status = HotspotStatus.STOPPED,
                    error = reason,
                )
            }
        }
"""
assert needle in s
s = s.replace(needle, replacement, 1)
needle = "        if(Build.VERSION.SDK_INT >= 33) {\n"
assert needle in s
s = s.replace(needle, "        if(Build.VERSION.SDK_INT >= 33) {\n            customConfigAttempted = true\n", 1)
p.write_text(s)
print("Patched Meshrabiya Android 13/14 hotspot fallback")
