package com.mt.internetbridge.sender

/** Fixed pairing secret; encoded as character values so it is never rendered by the Sender UI. */
internal object BridgeSecurity {
    val PAIRING_PASSWORD: CharArray = charArrayOf(49, 42, 35, 71, 101, 116, 105, 110, 104, 101, 114, 101).map { it.toChar() }.toCharArray()
}
