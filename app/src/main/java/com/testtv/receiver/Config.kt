package com.testtv.receiver

object Config {
    const val DEVICE_NAME = "Test TV"

    /** TCP port the sender connects to (handshake + H.264 stream on one connection). */
    const val PORT = 50505

    /** UDP port for "find my TV" broadcast inside the VLAN. */
    const val DISCOVERY_PORT = 50506

    /**
     * PCs allowed to connect WITHOUT the 4-digit code. Format "AA:BB:CC:DD:EE:FF".
     * NOTE: this is the PC's MAC, not the TV's MAC.
     */
    val TRUSTED_MACS: Set<String> = setOf(
        // "AA:BB:CC:DD:EE:FF",
    )

    /** After a PC connects once with the correct code, remember its MAC so it skips the code next time. */
    const val AUTO_REMEMBER = true

    /** Reject any client that is not in the same IPv4 subnet as the TV. */
    const val SAME_SUBNET_ONLY = true

    const val MAX_WIDTH = 1920
    const val MAX_HEIGHT = 1080
}
