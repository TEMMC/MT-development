package com.mt.gnome

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.mt.os.x11.X11ServiceClient
import com.termux.x11.LorieView
import com.termux.x11.MainActivity
import com.termux.x11.input.InputEventSender
import com.termux.x11.input.TouchInputHandler
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Linux X11 surface hosted directly inside an MTWindowManager window.
 *
 * This is a View, not an Activity. It attaches the bundled Lorie renderer to
 * the native MT window body, then starts guest Linux clients on the shared X11
 * server. Closing the MT window releases the renderer's service connection.
 */
internal class MTLinuxDisplayView(
    private val activity: Activity,
    private val distro: String,
    private val desktopId: String?,
    private val appLabel: String,
    private val desktopExec: String = "",
    private val desktopTerminal: Boolean = false
) : FrameLayout(activity) {
    private val main = Handler(Looper.getMainLooper())
    private val disposed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val logs = StringBuilder()
    private lateinit var renderer: LorieView
    private lateinit var status: TextView
    private var touch: TouchInputHandler? = null
    private var client: X11ServiceClient? = null

    init {
        setBackgroundColor(Color.rgb(12, 17, 26))
        status = TextView(activity).apply {
            text = "Preparing embedded Linux display…"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xCC111827.toInt())
            gravity = Gravity.TOP or Gravity.START
        }
        MainActivity.getInstance().initLorieView(activity)
        renderer = requireNotNull(MainActivity.getInstance().lorieViewForMtDesk()) {
            "The bundled Lorie renderer could not be initialized"
        }
        (renderer.parent as? ViewGroup)?.removeView(renderer)
        renderer.isFocusable = true
        renderer.isFocusableInTouchMode = true
        renderer.setOnTouchListener { view, event ->
            touch?.handleTouchEvent(view, view, event) ?: false
        }
        touch = TouchInputHandler(activity, InputEventSender(renderer)).apply {
            setInputMode(TouchInputHandler.InputMode.TOUCH)
        }
        addView(renderer, LayoutParams(-1, -1))
        addView(status, LayoutParams(-1, -2, Gravity.TOP))
        renderer.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) = connectRenderer()
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                renderer.triggerCallback()
            }
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
        })
        renderer.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) false
            else renderer.sendKeyEvent(event.scanCode, keyCode, event.action == KeyEvent.ACTION_DOWN)
        }
        if (renderer.holder.surface.isValid) connectRenderer()
    }

    private fun connectRenderer() {
        if (disposed.get() || client != null) return
        status("Connecting embedded X11 renderer…")
        client = X11ServiceClient(activity, { connection, logcat ->
            try {
                renderer.connect(connection.detachFd())
                logcat?.let { renderer.startLogcat(it.detachFd()) }
                renderer.setZOrderOnTop(false)
                renderer.setZOrderMediaOverlay(false)
                renderer.requestFocus()
                renderer.triggerCallback()
                Thread({
                    val deadline = android.os.SystemClock.elapsedRealtime() + 12_000L
                    while (!disposed.get() && !renderer.connected() &&
                        android.os.SystemClock.elapsedRealtime() < deadline) {
                        try { Thread.sleep(60) } catch (_: InterruptedException) { return@Thread }
                    }
                    if (disposed.get()) return@Thread
                    if (!renderer.connected()) {
                        status("X11 renderer did not become ready. Close this MT window and retry.")
                        return@Thread
                    }
                    renderer.triggerCallback()
                    listOf(100L, 300L, 700L, 1200L).forEach { delay ->
                        renderer.postDelayed({ if (!disposed.get()) renderer.triggerCallback() }, delay)
                    }
                    prepareLinuxSession()
                }, "MT-Desk-Embedded-X11-Ready").apply { isDaemon = true; start() }
            } catch (error: Throwable) {
                status("Could not attach X11 renderer: ${error.message}")
            }
        }, { message, error ->
            status(message + (error?.message?.let { ": $it" } ?: ""))
        }).also { it.connect() }
    }

    private fun prepareLinuxSession() {
        if (!started.compareAndSet(false, true) || disposed.get()) return
        Thread({
            val socket = File(activity.filesDir, "tmp/.X11-unix/X0")
            var tries = 0
            while (!disposed.get() && !isUnixSocket(socket) && tries < 80) {
                try { Thread.sleep(250) } catch (_: InterruptedException) { return@Thread }
                tries++
            }
            if (disposed.get()) return@Thread
            if (!isUnixSocket(socket)) {
                status("The embedded X11 server did not publish a valid Unix socket: ${socket.absolutePath}")
                return@Thread
            }
            status("Preparing Linux graphics dependencies…")
            val ready = LinuxDistroLauncher.ensureGraphicsPackages(distro, false) { append(it) }
            if (ready.first != 0) {
                status("Linux graphics setup failed (exit ${ready.first}): ${ready.second}")
                return@Thread
            }
            if (disposed.get()) return@Thread
            status("Starting Linux window manager…")
            val wm = LinuxDistroLauncher.startX11WindowManager(distro)
            if (wm.first != 0) {
                status("Linux window manager failed: ${wm.second}")
                return@Thread
            }
            status("Launching $appLabel inside this MT window…")
            val result = if (desktopId.isNullOrBlank()) {
                LinuxDistroLauncher.launchGnomeTerminal(distro)
            } else {
                LinuxDistroLauncher.launchDesktopEntry(distro, desktopId, desktopTerminal, desktopExec)
            }
            if (result.first != 0) status("Linux application failed (exit ${result.first}): ${result.second}")
            else main.postDelayed({
                if (!disposed.get()) status("")
            }, 1800L)
        }, "MT-Desk-Embedded-Linux-Session").apply { isDaemon = true; start() }
    }

    private fun isUnixSocket(file: File): Boolean = try {
        file.exists() && (Os.lstat(file.absolutePath).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFSOCK
    } catch (_: Exception) { false }

    private fun append(line: String) {
        synchronized(logs) {
            logs.append(line).append('\n')
            if (logs.length > 100_000) logs.delete(0, logs.length - 80_000)
        }
    }

    private fun status(message: String) {
        main.post {
            if (!disposed.get()) {
                status.text = message
                status.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onDetachedFromWindow() {
        dispose()
        super.onDetachedFromWindow()
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        client?.disconnect()
        client = null
        touch = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
