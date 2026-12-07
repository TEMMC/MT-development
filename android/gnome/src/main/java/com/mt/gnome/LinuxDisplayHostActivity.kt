package com.mt.gnome

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import com.mt.os.x11.X11ServiceClient
import com.termux.x11.LorieView
import com.termux.x11.MainActivity
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hosts the Linux graphics session on the Android surface.
 *
 * Wayland is the preferred guest protocol. Weston is nested on the proven
 * Termux:X11 surface, and its Xwayland bridge handles legacy X11 clients.
 * Selecting X11 bypasses Weston and launches clients directly on Xorg.
 */
class LinuxDisplayHostActivity : Activity() {
    private lateinit var display: LorieView
    private lateinit var status: TextView
    private lateinit var backendToggle: TextView
    private var client: X11ServiceClient? = null
    private val launched = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private var distro: String = "debian"
    private var desktopId: String? = null
    private var appLabel: String? = null
    @Volatile private var waylandPrimary = true
    @Volatile private var recovering = false
    private var recoveryAttempts = 0
    private var lastHealthCheck = 0L

    private val healthCheck = object : Runnable {
        override fun run() {
            if (isFinishing || !waylandPrimary) return
            Thread({
                val now = SystemClock.elapsedRealtime()
                if (now - lastHealthCheck < 3500L) {
                    main.postDelayed(this, 5000L)
                    return@Thread
                }
                lastHealthCheck = now
                val health = LinuxDistroLauncher.checkWaylandCompositor(distro)
                if (health.first != 0 && !isFinishing && waylandPrimary) {
                    recoverWayland(health.second)
                } else if (!isFinishing) {
                    main.postDelayed(this, 5000L)
                }
            }, "MTDesk-Wayland-Health").apply { isDaemon = true; start() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        distro = intent.getStringExtra(EXTRA_DISTRO) ?: "debian"
        desktopId = intent.getStringExtra(EXTRA_DESKTOP_ID)?.takeIf { it.isNotBlank() }
        appLabel = intent.getStringExtra(EXTRA_APP_LABEL)?.takeIf { it.isNotBlank() }
        val backendPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        // One-time migration: older builds could persist Weston as the implicit
        // default. Reset that legacy choice to the bundled upstream Termux:X11
        // server; Wayland remains available only after the user explicitly selects it.
        if (backendPrefs.getInt(KEY_BACKEND_PREFS_VERSION, 0) < 1) {
            backendPrefs.edit()
                .putString(KEY_BACKEND, BACKEND_X11)
                .putBoolean(KEY_BACKEND_EXPLICIT, false)
                .putInt(KEY_BACKEND_PREFS_VERSION, 1)
                .apply()
        }
        waylandPrimary = backendPrefs.getBoolean(KEY_BACKEND_EXPLICIT, false) &&
            backendPrefs.getString(KEY_BACKEND, BACKEND_X11) == BACKEND_WAYLAND

        MainActivity.getInstance().initLorieView(this)
        display = MainActivity.getInstance().getLorieView()
            ?: throw IllegalStateException("Termux:X11 renderer could not be created")
        status = TextView(this).apply {
            text = "Starting MT-Desk X11 transport…"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(16, 10, 16, 10)
            setBackgroundColor(0x99000000.toInt())
        }
        backendToggle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(14, 10, 14, 10)
            setBackgroundColor(0xDD344563.toInt())
            setOnClickListener { toggleBackend() }
        }
        updateBackendToggle()
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(display, FrameLayout.LayoutParams(-1, -1))
        frame.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        frame.addView(backendToggle, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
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
            override fun surfaceCreated(holder: android.view.SurfaceHolder) { connectServer() }
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                display.triggerCallback()
            }
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {}
        })
        if (display.holder.surface.isValid) connectServer()
    }

    private fun updateBackendToggle() {
        backendToggle.text = if (waylandPrimary) "Use X11 fallback" else "Use Wayland"
    }

    private fun toggleBackend() {
        waylandPrimary = !waylandPrimary
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_BACKEND, if (waylandPrimary) BACKEND_WAYLAND else BACKEND_X11)
            .putBoolean(KEY_BACKEND_EXPLICIT, true)
            .apply()
        updateBackendToggle()
        main.removeCallbacks(healthCheck)
        recoveryAttempts = 0
        launched.set(false)
        status.visibility = TextView.VISIBLE
        status.text = if (waylandPrimary) "Switching to Wayland + Xwayland…" else "Switching to direct X11…"
        Thread({
            if (!waylandPrimary) LinuxDistroLauncher.stopWaylandCompositor(distro)
            if (!isFinishing) launchLinuxTerminal()
        }, "MTDesk-Backend-Switch").apply { isDaemon = true; start() }
    }

    private fun connectServer() {
        if (client != null || isFinishing) return
        status.text = "Starting embedded Xorg display transport…"
        client = X11ServiceClient(this, { connection, logcat ->
            try {
                display.connect(connection.detachFd())
                logcat?.let { display.startLogcat(it.detachFd()) }
                display.setZOrderOnTop(false)
                display.setZOrderMediaOverlay(false)
                display.requestFocus()
                display.triggerCallback()
                status.text = "Waiting for Android display renderer…"
                Thread({
                    val deadline = SystemClock.elapsedRealtime() + 12_000L
                    while (!isFinishing && !display.connected() &&
                        SystemClock.elapsedRealtime() < deadline) {
                        try { Thread.sleep(50) } catch (_: InterruptedException) { return@Thread }
                    }
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (!display.connected()) {
                            showFailure("The Android X11 renderer did not become ready. The Linux compositor has not been started.")
                            return@runOnUiThread
                        }
                        status.text = "Android display renderer ready · preparing Linux graphics…"
                        display.triggerCallback()
                        listOf(100L, 250L, 600L, 1200L).forEach { delay ->
                            display.postDelayed({ if (!isFinishing) display.triggerCallback() }, delay)
                        }
                        launchLinuxTerminal()
                    }
                }, "MTDesk-Display-Ready").apply { isDaemon = true; start() }
            } catch (error: Throwable) {
                showFailure("Could not attach the Android display renderer: ${error.message}")
            }
        }, { message, error ->
            Log.e(TAG, message, error)
            showFailure(message + (error?.message?.let { "\n$it" } ?: ""))
        }).also { it.connect() }
    }

    private fun launchLinuxTerminal() {
        if (!launched.compareAndSet(false, true) || isFinishing) return
        Thread({
            val socket = File(filesDir, "tmp/.X11-unix/X0")
            var attempts = 0
            while (!socket.exists() && attempts < 60) {
                try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                attempts++
            }
            if (!socket.exists()) {
                runOnUiThread { showFailure("The X11 transport socket was not created: ${socket.absolutePath}") }
                return@Thread
            }
            statusOnMain("Checking and preparing Linux graphics dependencies…")
            val provision = LinuxDistroLauncher.ensureGraphicsPackages(distro, waylandPrimary)
            if (provision.first != 0) {
                runOnUiThread {
                    showFailure("Could not prepare the Linux graphics runtime.\n" +
                        provision.second.ifBlank { "Package installation failed with exit " + provision.first + "." })
                }
                return@Thread
            }

            statusOnMain("Checking the Android-hosted X11 display connection…")
            val x11Health = LinuxDistroLauncher.checkX11Display(distro)
            if (x11Health.first != 0) {
                runOnUiThread {
                    showFailure("The X11 renderer is not accepting Linux application connections. " +
                        "Neither Wayland's nested backend nor X11 fallback can render until this is fixed.\n" +
                        x11Health.second)
                }
                return@Thread
            }

            val targetId = desktopId
            val result: Pair<Int, String>
            if (waylandPrimary) {
                statusOnMain("Starting Weston Wayland compositor with Xwayland…")
                val compositor = LinuxDistroLauncher.startWaylandCompositor(distro)
                if (compositor.first != 0) {
                    runOnUiThread {
                        showFailure("Wayland startup failed. Install the 'weston' and 'xwayland' packages in this distribution, or choose X11 fallback.\n${compositor.second}")
                    }
                    return@Thread
                }
                result = if (targetId.isNullOrBlank()) {
                    LinuxDistroLauncher.launchGnomeTerminalWayland(distro)
                } else {
                    LinuxDistroLauncher.launchDesktopEntryWayland(distro, targetId)
                }
                if (result.first == 0) {
                    recoveryAttempts = 0
                    main.removeCallbacks(healthCheck)
                    main.postDelayed(healthCheck, 7000L)
                }
            } else {
                statusOnMain("Starting lightweight Openbox window manager on the Android X11 display…")
                val windowManager = LinuxDistroLauncher.startX11WindowManager(distro)
                if (windowManager.first != 0) {
                    runOnUiThread {
                        showFailure("X11 connected, but the Linux window manager failed to start.\\n${windowManager.second}")
                    }
                    return@Thread
                }
                result = if (targetId.isNullOrBlank()) {
                    LinuxDistroLauncher.launchGnomeTerminal(distro)
                } else {
                    LinuxDistroLauncher.launchDesktopEntry(distro, targetId)
                }
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (result.first != 0) {
                    showFailure(result.second.ifBlank { "Linux GUI application failed to launch (exit ${result.first})." })
                } else {
                    status.visibility = TextView.VISIBLE
                    status.text = if (waylandPrimary) {
                        if (targetId.isNullOrBlank()) "GNOME Terminal · Wayland + Xwayland" else "${appLabel ?: targetId} · Wayland + Xwayland"
                    } else {
                        if (targetId.isNullOrBlank()) "GNOME Terminal · X11 fallback" else "${appLabel ?: targetId} · X11 fallback"
                    }
                    display.postDelayed({ if (!isFinishing) status.visibility = TextView.GONE }, 5000)
                }
            }
        }, "MTDesk-Linux-GUI").apply { isDaemon = true; start() }
    }

    private fun statusOnMain(value: String) = runOnUiThread {
        if (!isFinishing) { status.visibility = TextView.VISIBLE; status.text = value }
    }

    private fun recoverWayland(reason: String) {
        if (recovering || isFinishing || !waylandPrimary) return
        if (recoveryAttempts >= MAX_RECOVERY_ATTEMPTS) {
            showFailure("Wayland compositor stopped responding after $recoveryAttempts recovery attempts. X11 fallback is available.\n$reason")
            return
        }
        recovering = true
        recoveryAttempts++
        launched.set(false)
        statusOnMain("Wayland renderer unhealthy · recovering ($recoveryAttempts/$MAX_RECOVERY_ATTEMPTS)…")
        Thread({
            LinuxDistroLauncher.stopWaylandCompositor(distro)
            val restarted = LinuxDistroLauncher.startWaylandCompositor(distro)
            if (restarted.first == 0 && !isFinishing && waylandPrimary) {
                val target = desktopId
                val app = if (target.isNullOrBlank()) LinuxDistroLauncher.launchGnomeTerminalWayland(distro)
                    else LinuxDistroLauncher.launchDesktopEntryWayland(distro, target)
                runOnUiThread {
                    recovering = false
                    if (app.first != 0) showFailure("Wayland recovered, but the Linux application could not be relaunched.\n${app.second}")
                    else {
                        status.text = "Wayland session recovered"
                        main.removeCallbacks(healthCheck)
                        main.postDelayed(healthCheck, 5000L)
                    }
                }
            } else {
                runOnUiThread {
                    recovering = false
                    showFailure("Wayland recovery failed. Choose X11 fallback.\n${restarted.second.ifBlank { reason }}")
                }
            }
        }, "MTDesk-Wayland-Recovery").apply { isDaemon = true; start() }
    }

    private fun showFailure(message: String) {
        runOnUiThread {
            status.visibility = TextView.VISIBLE
            status.text = "DISPLAY STARTUP FAILED\n$message"
        }
    }

    override fun onResume() {
        super.onResume()
        if (waylandPrimary && launched.get()) main.postDelayed(healthCheck, 3000L)
    }

    override fun onPause() {
        main.removeCallbacks(healthCheck)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() { finish() }

    override fun onDestroy() {
        main.removeCallbacks(healthCheck)
        client?.disconnect()
        client = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DISTRO = "com.mt.gnome.extra.DISTRO"
        const val EXTRA_DESKTOP_ID = "com.mt.gnome.extra.DESKTOP_ID"
        const val EXTRA_APP_LABEL = "com.mt.gnome.extra.APP_LABEL"
        private const val PREFS = "mt_gnome"
        private const val KEY_BACKEND = "linux_display_backend"
        private const val KEY_BACKEND_EXPLICIT = "linux_display_backend_explicit"
        private const val KEY_BACKEND_PREFS_VERSION = "linux_display_backend_prefs_version"
        private const val BACKEND_WAYLAND = "wayland"
        private const val BACKEND_X11 = "x11"
        private const val MAX_RECOVERY_ATTEMPTS = 2
        private const val TAG = "MT-Desk.DisplayHost"
    }
}
