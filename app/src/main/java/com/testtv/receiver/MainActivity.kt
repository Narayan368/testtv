package com.testtv.receiver

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.TextView

class MainActivity : Activity(), SurfaceHolder.Callback, ReceiverServer.Listener {

    private var server: ReceiverServer? = null
    @Volatile private var surf: Surface? = null
    @Volatile private var streaming = false

    private lateinit var overlay: View
    private lateinit var codeView: TextView
    private lateinit var statusView: TextView
    private lateinit var addressView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        overlay = findViewById(R.id.overlay)
        codeView = findViewById(R.id.code)
        statusView = findViewById(R.id.status)
        addressView = findViewById(R.id.address)
        findViewById<SurfaceView>(R.id.surface).holder.addCallback(this)
        hideSystemUi()
    }

    override fun onStart() {
        super.onStart()
        val ip = NetUtil.localIpv4() ?: "no network"
        addressView.text = "$ip : ${Config.PORT}"
        server = ReceiverServer(this, this).also { it.start() }
    }

    override fun onStop() {
        server?.stop()
        server = null
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /** BACK while mirroring = disconnect the PC and show the code screen again. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && streaming) {
            server?.disconnectClient()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---- SurfaceHolder.Callback
    override fun surfaceCreated(holder: SurfaceHolder) { surf = holder.surface }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { surf = null }

    // ---- ReceiverServer.Listener (called from background threads)
    override fun onCode(code: String) { runOnUiThread { codeView.text = code } }
    override fun onStatus(text: String) { runOnUiThread { statusView.text = text } }
    override fun surface(): Surface? = surf
    override fun onStreaming(active: Boolean) {
        streaming = active
        runOnUiThread { overlay.visibility = if (active) View.GONE else View.VISIBLE }
    }
}
