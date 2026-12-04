package com.mt.gnome

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import com.mt.os.x11.X11ServiceClient
import com.termux.x11.LorieView
import com.termux.x11.MainActivity
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the Android Surface and the real Termux:X11 server for Linux GUI sessions. */
class LinuxDisplayHostActivity : Activity() {
    private lateinit var display: LorieView
    private lateinit var status: TextView
    private var client: X11ServiceClient? = null
    private val launched = AtomicBoolean(false)
    private var distro: String = "debian"
    private var desktopId: String? = null
    private var appLabel: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        distro = intent.getStringExtra(EXTRA_DISTRO) ?: "debian"
        desktopId = intent.getStringExtra(EXTRA_DESKTOP_ID)?.takeIf { it.isNotBlank() }
        appLabel = intent.getStringExtra(EXTRA_APP_LABEL)?.takeIf { it.isNotBlank() }

        MainActivity.getInstance().initLorieView(this)
        display = MainActivity.getInstance().getLorieView()
            ?: throw IllegalStateException("Termux:X11 renderer could not be created")
        status = TextView(this).apply {
            text = "Starting MT-Desk X11 display…"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(16, 10, 16, 10)
            setBackgroundColor(0x99000000.toInt())
        }
        val frame = FrameLayout(this)
        frame.setBackgroundColor(Color.BLACK)
        frame.addView(display, FrameLayout.LayoutParams(-1, -1))
        frame.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        setContentView(frame)
        display.setOnTouchListener { view, event ->
            val x = event.x.coerceIn(0f, view.width.toFloat()).toInt()
            val y = event.y.coerceIn(0f, view.height.toFloat()).toInt()
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_MOVE -> display.sendMouseEvent(x.toFloat(), y.toFloat(), 1, true, false)
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> display.sendMouseEvent(x.toFloat(), y.toFloat(), 1, false, false)
            }
            true
        }
        display.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                finish()
                true
            } else {
                display.sendKeyEvent(event.scanCode, keyCode, event.action == android.view.KeyEvent.ACTION_DOWN)
            }
        }

        display.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                connectServer()
            }
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                display.triggerCallback()
            }
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {}
        })
        if (display.holder.surface.isValid) connectServer()
    }

    private fun connectServer() {
        if (client != null || isFinishing) return
        status.text = "Starting embedded Xorg server…"
        client = X11ServiceClient(this, { connection, logcat ->
            try {
                val fd = connection.detachFd()
                display.connect(fd)
                logcat?.let { display.startLogcat(it.detachFd()) }
                display.setZOrderOnTop(false)
                display.setZOrderMediaOverlay(false)
                display.requestFocus()
                display.triggerCallback()
                status.text = "Waiting for the X11 renderer…"
                // The X server socket can exist before LorieView has consumed
                // its renderer FD. Do not launch Linux clients until the native
                // renderer reports connected, otherwise the host can remain
                // on an empty black root surface.
                Thread({
                    val deadline = SystemClock.elapsedRealtime() + 8_000L
                    while (!isFinishing && !display.connected() &&
                        SystemClock.elapsedRealtime() < deadline) {
                        try { Thread.sleep(50) } catch (_: InterruptedException) { return@Thread }
                    }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (!display.connected()) {
                            showFailure("The X11 socket started, but the LorieView renderer never became ready. Check the X11 service log above.")
                            return@runOnUiThread
                        }
                        status.text = "X11 renderer connected · starting Linux application…"
                        display.triggerCallback()
                        listOf(100L, 250L, 600L, 1200L).forEach { delay ->
                            display.postDelayed({ if (!isFinishing) display.triggerCallback() }, delay)
                        }
                        launchLinuxTerminal()
                    }
                }, "MTDesk-X11-Ready").apply { isDaemon = true; start() }
            } catch (error: Throwable) {
                showFailure("Could not attach the X11 renderer: ${error.message}")
            }
        }, { message, error ->
            Log.e(TAG, message, error)
            showFailure(message + (error?.message?.let { "\n$it" } ?: ""))
        }).also { it.connect() }
    }

    private fun launchLinuxTerminal() {
        if (!launched.compareAndSet(false, true)) return
        Thread {
            val socket = File(filesDir, "tmp/.X11-unix/X0")
            var attempts = 0
            while (!socket.exists() && attempts < 40) {
                try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                attempts++
            }
            if (!socket.exists()) {
                runOnUiThread { showFailure("X11 server reported ready but did not create its Unix socket: ${socket.absolutePath}") }
                return@Thread
            }
            val targetId = desktopId
            val result = if (targetId.isNullOrBlank()) {
                LinuxDistroLauncher.launchGnomeTerminal(distro)
            } else {
                LinuxDistroLauncher.launchDesktopEntry(distro, targetId)
            }
            runOnUiThread {
                if (result.first != 0) {
                    showFailure(result.second.ifBlank { "Linux GUI application failed to launch (exit ${result.first})." })
                } else {
                    status.visibility = TextView.VISIBLE
                    status.text = if (targetId.isNullOrBlank()) "GNOME Terminal started · X11 display :0" else "${appLabel ?: targetId} launch requested · X11 display :0"
                    display.postDelayed({ status.visibility = TextView.GONE }, 4000)
                }
            }
        }.apply { isDaemon = true; name = "MTDesk-Linux-GUI"; start() }
    }

    private fun showFailure(message: String) {
        runOnUiThread {
            status.visibility = TextView.VISIBLE
            status.text = "DISPLAY STARTUP FAILED\n$message"
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Leave the Linux display/terminal screen and return to the MT-Desk desktop.
        finish()
    }

    override fun onDestroy() {
        client?.disconnect()
        client = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DISTRO = "com.mt.gnome.extra.DISTRO"
        const val EXTRA_DESKTOP_ID = "com.mt.gnome.extra.DESKTOP_ID"
        const val EXTRA_APP_LABEL = "com.mt.gnome.extra.APP_LABEL"
        private const val TAG = "MT-Desk.DisplayHost"
    }
}
