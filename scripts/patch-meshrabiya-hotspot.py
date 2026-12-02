from pathlib import Path
import re

p = Path("vendor/Meshrabiya/lib-meshrabiya/src/main/java/com/ustadmobile/meshrabiya/vnet/wifi/LocalOnlyHotspotManager.kt")
s = p.read_text()

if "customConfigAttempted" not in s:
    anchor = "    private var localOnlyHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null"
    if anchor not in s:
        raise SystemExit("Meshrabiya source layout changed: reservation field not found")
    s = s.replace(anchor, anchor + "\n    private var customConfigAttempted = false", 1)

if "standard LocalOnlyHotspot fallback" not in s:
    start = s.find("        override fun onFailed(reason: Int) {")
    if start < 0:
        raise SystemExit("Meshrabiya source layout changed: onFailed callback not found")
    brace = s.find("{", start)
    depth = 0
    end = -1
    for i in range(brace, len(s)):
        if s[i] == "{":
            depth += 1
        elif s[i] == "}":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
    if end < 0:
        raise SystemExit("Could not parse onFailed callback")
    replacement = """        override fun onFailed(reason: Int) {
            logger(Log.ERROR, "$logPrefix localOnlyHotspotCallback : onFailed: " +
                    LocalOnlyHotspotState.errorCodeToString(reason), null
            )

            // Android 13/14 vendor Wi-Fi stacks can reject custom SoftAP settings.
            // Retry with the system-generated local-only hotspot configuration.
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
                prev.copy(status = HotspotStatus.STOPPED, error = reason)
            }
        }"""
    s = s[:start] + replacement + s[end:]

marker = "            wifiManager.startLocalOnlyHotspotWithConfig(config, null, localOnlyHotspotCallback)"
if marker not in s:
    raise SystemExit("Meshrabiya source layout changed: custom hotspot invocation not found")
if "customConfigAttempted = true" not in s:
    s = s.replace(marker, "            customConfigAttempted = true\n" + marker, 1)

p.write_text(s)
print("Applied Android 13/14 hotspot fallback patch")
