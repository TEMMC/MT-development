package com.mt.internetbridge.receiver

/** Fixed pairing secret shared by the Sender/Receiver app builds. Do not display or edit it in UI. */
internal object BridgeSecurity {
    val PAIRING_PASSWORD:CharArray = "1*#Getinhere".toCharArray()
}
