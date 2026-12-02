package com.mt.internetbridge.receiver

/** Fixed pairing secret compiled into the Receiver. It is never prefilled in the password field. */
internal object BridgeSecurity {
    val PAIRING_PASSWORD: CharArray = charArrayOf(49, 42, 35, 71, 101, 116, 105, 110, 104, 101, 114, 101).map { it.toChar() }.toCharArray()
}
