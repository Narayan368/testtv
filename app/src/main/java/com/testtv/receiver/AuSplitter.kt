package com.testtv.receiver

/**
 * Splits a raw H.264 Annex-B byte stream into access units.
 * The sender must emit an Access Unit Delimiter (NAL type 9) at the start of every frame
 * (x264: aud=1) and repeat SPS/PPS on keyframes (x264: repeat-headers=1).
 */
class AuSplitter(private val onUnit: (ByteArray) -> Unit) {
    private var buf = ByteArray(1 shl 20)
    private var len = 0

    fun push(data: ByteArray, n: Int) {
        if (len + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + n))
        System.arraycopy(data, 0, buf, len, n)
        len += n

        var prev = -1
        var i = 0
        while (i + 3 < len) {
            if (buf[i] == 0.toByte() && buf[i + 1] == 0.toByte() && buf[i + 2] == 1.toByte()) {
                val type = buf[i + 3].toInt() and 0x1F
                if (type == 9) {
                    val start = if (i > 0 && buf[i - 1] == 0.toByte()) i - 1 else i
                    if (prev >= 0) onUnit(buf.copyOfRange(prev, start))
                    prev = start
                }
                i += 3
            } else {
                i++
            }
        }

        if (prev > 0) {
            System.arraycopy(buf, prev, buf, 0, len - prev)
            len -= prev
        } else if (prev < 0 && len > 4 * 1024 * 1024) {
            len = 0 // no frame delimiter found in 4 MB: garbage, drop it
        }
    }
}
