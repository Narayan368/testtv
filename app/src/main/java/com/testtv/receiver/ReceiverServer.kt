package com.testtv.receiver

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

class ReceiverServer(context: Context, private val ui: Listener) {

    interface Listener {
        fun onCode(code: String)
        fun onStatus(text: String)
        fun onStreaming(active: Boolean)
        fun surface(): Surface?
    }

    private val rnd = SecureRandom()
    private val prefs = context.applicationContext.getSharedPreferences("testtv", Context.MODE_PRIVATE)

    @Volatile private var running = false
    @Volatile private var code = newCode()
    @Volatile private var client: Socket? = null
    private var serverSocket: ServerSocket? = null
    private var discoverySocket: DatagramSocket? = null

    private var totalFails = 0
    private val fails = HashMap<String, Int>()
    private val lockUntil = HashMap<String, Long>()

    private fun newCode(): String = String.format("%04d", rnd.nextInt(10000))

    fun start() {
        running = true
        ui.onCode(code)
        ui.onStatus("Waiting for a PC to connect")
        thread(name = "accept") { acceptLoop() }
        thread(name = "discovery") { discoveryLoop() }
    }

    fun stop() {
        running = false
        try { client?.close() } catch (_: IOException) {}
        try { serverSocket?.close() } catch (_: IOException) {}
        try { discoverySocket?.close() } catch (_: IOException) {}
    }

    fun disconnectClient() {
        try { client?.close() } catch (_: IOException) {}
    }

    // ---------------------------------------------------------------- accept / discovery

    private fun acceptLoop() {
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(Config.PORT))
            }
        } catch (e: IOException) {
            ui.onStatus("Cannot open port ${Config.PORT}: ${e.message}")
            return
        }
        serverSocket = ss
        while (running) {
            val s = try { ss.accept() } catch (_: IOException) { break }
            val busy = synchronized(this) {
                if (client != null) true else { client = s; false }
            }
            if (busy) {
                reply(s, "DENY busy"); closeQuietly(s)
                continue
            }
            thread(name = "client") { handle(s) }
        }
    }

    private fun discoveryLoop() {
        try {
            val ds = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(Config.DISCOVERY_PORT))
            }
            discoverySocket = ds
            val buf = ByteArray(64)
            while (running) {
                val p = DatagramPacket(buf, buf.size)
                ds.receive(p)
                if (Config.SAME_SUBNET_ONLY && !NetUtil.sameSubnet(p.address)) continue
                if (String(p.data, 0, p.length).trim() == "TESTTV?") {
                    val r = "TESTTV!${Config.DEVICE_NAME};${Config.PORT}".toByteArray()
                    ds.send(DatagramPacket(r, r.size, p.address, p.port))
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- one client

    private fun handle(s: Socket) {
        val ip = s.inetAddress.hostAddress ?: "?"
        try {
            s.soTimeout = 10_000
            s.tcpNoDelay = true
            val input = s.getInputStream()

            if (Config.SAME_SUBNET_ONLY && !NetUtil.sameSubnet(s.inetAddress)) {
                reply(s, "DENY subnet"); return
            }
            if (isLocked(ip)) {
                reply(s, "DENY locked, try again later"); return
            }

            val hello = readLine(input) ?: return
            if (!hello.startsWith("HELLO ")) { reply(s, "DENY protocol"); return }
            val j = JSONObject(hello.substring(6))
            val mac = normalizeMac(j.optString("mac"))
            val pcName = j.optString("name", "PC").take(40)
            val w = j.optInt("w", 1280).coerceIn(160, Config.MAX_WIDTH)
            val h = j.optInt("h", 720).coerceIn(90, Config.MAX_HEIGHT)

            val trusted = mac != null && trustedMacs().contains(mac)
            if (!trusted) {
                reply(s, "CODE?")
                ui.onStatus("$pcName is asking to connect - enter the code on the PC")
                val line = readLine(input) ?: return
                val given = if (line.startsWith("CODE ")) line.substring(5).trim() else ""
                if (!MessageDigest.isEqual(given.toByteArray(), code.toByteArray())) {
                    registerFailure(ip)
                    reply(s, "DENY wrong code"); return
                }
                synchronized(this) {
                    code = newCode()
                    totalFails = 0
                    fails.remove(ip)
                }
                ui.onCode(code)
                if (Config.AUTO_REMEMBER && mac != null) remember(mac)
            }

            val surface = ui.surface()
            if (surface == null) { reply(s, "DENY tv screen not ready"); return }

            reply(s, "OK")
            ui.onStatus("Connected: $pcName")
            ui.onStreaming(true)
            s.soTimeout = 15_000
            stream(input, surface, w, h)
        } catch (_: Exception) {
            // disconnect, timeout, bad data: just end the session
        } finally {
            closeQuietly(s)
            synchronized(this) { client = null }
            ui.onStreaming(false)
            if (running) ui.onStatus("Waiting for a PC to connect")
        }
    }

    private fun stream(input: InputStream, surface: Surface, w: Int, h: Int) {
        val codec = MediaCodec.createDecoderByType("video/avc")
        try {
            val fmt = MediaFormat.createVideoFormat("video/avc", w, h)
            if (Build.VERSION.SDK_INT >= 30) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            codec.configure(fmt, surface, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var pts = 0L
            val splitter = AuSplitter { au ->
                val idx = codec.dequeueInputBuffer(20_000)
                if (idx >= 0) {
                    val ib = codec.getInputBuffer(idx)!!
                    if (au.size <= ib.capacity()) {
                        ib.clear()
                        ib.put(au)
                        codec.queueInputBuffer(idx, 0, au.size, pts, 0)
                        pts += 33_333
                    } else {
                        codec.queueInputBuffer(idx, 0, 0, pts, 0)
                    }
                }
                while (true) {
                    val out = codec.dequeueOutputBuffer(info, 0)
                    if (out >= 0) codec.releaseOutputBuffer(out, true)
                    else if (out == MediaCodec.INFO_TRY_AGAIN_LATER) break
                }
            }

            val chunk = ByteArray(64 * 1024)
            while (running) {
                val n = input.read(chunk)
                if (n < 0) break
                splitter.push(chunk, n)
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun trustedMacs(): Set<String> {
        val saved = prefs.getStringSet("trusted", emptySet()) ?: emptySet()
        return saved + Config.TRUSTED_MACS.mapNotNull { normalizeMac(it) }
    }

    private fun remember(mac: String) {
        val set = HashSet(prefs.getStringSet("trusted", emptySet()) ?: emptySet())
        set.add(mac)
        prefs.edit().putStringSet("trusted", set).apply()
    }

    private fun normalizeMac(raw: String?): String? {
        val m = raw?.trim()?.uppercase()?.replace('-', ':') ?: return null
        return if (Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(m)) m else null
    }

    private fun isLocked(ip: String): Boolean = synchronized(this) {
        (lockUntil[ip] ?: 0L) > SystemClock.elapsedRealtime()
    }

    private fun registerFailure(ip: String) {
        var rotated = false
        synchronized(this) {
            val n = (fails[ip] ?: 0) + 1
            fails[ip] = n
            if (n >= 3) {
                lockUntil[ip] = SystemClock.elapsedRealtime() + 60_000
                fails[ip] = 0
            }
            totalFails++
            if (totalFails >= 5) {
                totalFails = 0
                code = newCode()
                rotated = true
            }
        }
        if (rotated) ui.onCode(code)
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 512) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trim()
            sb.append(b.toChar())
        }
        return null
    }

    private fun reply(s: Socket, line: String) {
        try {
            s.getOutputStream().apply { write((line + "\n").toByteArray()); flush() }
        } catch (_: IOException) {
        }
    }

    private fun closeQuietly(s: Socket) {
        try { s.close() } catch (_: IOException) {}
    }
}
