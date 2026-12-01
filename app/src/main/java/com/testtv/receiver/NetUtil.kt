package com.testtv.receiver

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetUtil {

    private fun ifaces(): List<Pair<Inet4Address, Int>> {
        val out = ArrayList<Pair<Inet4Address, Int>>()
        try {
            val e = NetworkInterface.getNetworkInterfaces() ?: return out
            for (ni in e) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address
                    if (a is Inet4Address) out.add(a to ia.networkPrefixLength.toInt())
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun localIpv4(): String? = ifaces().firstOrNull()?.first?.hostAddress

    fun sameSubnet(client: InetAddress): Boolean {
        if (client !is Inet4Address) return false
        val cb = client.address
        return ifaces().any { (a, prefix) -> matches(a.address, cb, prefix) }
    }

    private fun matches(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
        var bits = prefix
        for (i in 0 until 4) {
            if (bits <= 0) break
            val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
            if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
            bits -= 8
        }
        return true
    }
}
