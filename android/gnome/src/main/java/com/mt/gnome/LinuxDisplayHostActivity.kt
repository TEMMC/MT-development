package com.mt.gnome

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.WindowManager
import com.termux.x11.input.InputEventSender
import com.termux.x11.input.TouchInputHandler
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
    private lateinit var frame: FrameLayout
    private lateinit var status: TextView
    private lateinit var logScroll: android.widget.ScrollView
    private val startupLogs = StringBuilder()
    private lateinit var backendToggle: TextView
    private lateinit var titleBar: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var maximizeButton: TextView
    private var maximized = false
    private var savedWindowWidth = 0
    private var savedWindowHeight = 0
    private lateinit var touchInput: TouchInputHandler
    private var client: X11ServiceClient? = null
    private val launched = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private var distro: String = "debian"
    private var desktopId: String? = null
    private var appLabel: String? = null
    private var desktopExec: String = ""
    private var desktopTerminal: Boolean = false
    @Volatile private var waylandPrimary = false
    @Volatile private var recovering = false
    private var recoveryAttempts = 0
    private var lastHealthCheck = 0L
    private var lockScreenLaunching = false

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
        desktopExec = intent.getStringExtra(EXTRA_DESKTOP_EXEC) ?: ""
        desktopTerminal = intent.getBooleanExtra(EXTRA_DESKTOP_TERMINAL, false)
        val backendPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        // Use the Android-hosted X11 server directly. Weston-on-X11 created
        // a second nested desktop surface instead of a normal MT-Desk window.
        // Migrate old installs to the direct X11 path on the next launch.
        if (backendPrefs.getInt(KEY_BACKEND_PREFS_VERSION, 0) < 3) {
            backendPrefs.edit()
                .putString(KEY_BACKEND, BACKEND_X11)
                .putBoolean(KEY_BACKEND_EXPLICIT, false)
                .putInt(KEY_BACKEND_PREFS_VERSION, 3)
                .apply()
        }
        waylandPrimary = false
        backendPrefs.edit().putString(KEY_BACKEND, BACKEND_X11).apply()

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
        // Use the upstream Termux:X11 gesture pipeline. A raw mouse listener here
        // swallowed tap/drag gestures and prevented clicks inside GTK applications.
        touchInput = TouchInputHandler(this, InputEventSender(display))
        // Termux:X11 defaults to trackpad emulation. MT-Desk runs on a phone
        // touchscreen, so forward real XI2 touch begin/update/end events instead
        // of moving a virtual mouse cursor.
        touchInput.setInputMode(TouchInputHandler.InputMode.TOUCH)
        display.isFocusable = true
        display.isFocusableInTouchMode = true
        display.setOnTouchListener { view, event ->
            touchInput.handleTouchEvent(view, view, event)
            true
        }

        frame = FrameLayout(this).apply { setBackgroundColor(Color.rgb(23, 32, 51)) }
        frame.addView(display, FrameLayout.LayoutParams(-1, -1))
        logScroll = android.widget.ScrollView(this).apply {
            isFillViewport = false
            setBackgroundColor(0xCC080B12.toInt())
            isVerticalScrollBarEnabled = true
            clipToPadding = false
        }
        logScroll.addView(status, FrameLayout.LayoutParams(-1, -2))
        logScroll.visibility = View.GONE
        status.visibility = View.GONE
        frame.addView(logScroll, FrameLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.62f).toInt(), Gravity.TOP or Gravity.START))
        val copyLogs = TextView(this).apply {
            text = "COPY LOGS"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundColor(0xFF344563.toInt())
            elevation = dp(4).toFloat()
            setOnClickListener {
                val text = synchronized(startupLogs) { startupLogs.toString() }.ifBlank { status.text.toString() }
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MT-Desk startup logs", text))
                android.widget.Toast.makeText(this@LinuxDisplayHostActivity, "Startup logs copied", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        copyLogs.visibility = View.GONE
        frame.addView(copyLogs, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(23, 32, 51))
        }
        titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 3, 8, 3)
            setBackgroundColor(0xFF202838.toInt())
        }
        titleText = TextView(this).apply {
            text = appLabel ?: "MT-Desk Linux desktop"
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            setPadding(8, 0, 8, 0)
        }
        titleBar.addView(titleText, LinearLayout.LayoutParams(0, -1, 1f))
        titleBar.addView(backendToggle)
        fun windowButton(caption: String, action: () -> Unit) = TextView(this).apply {
            text = caption
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(14, 5, 14, 5)
            setOnClickListener { action() }
        }
        val minimize = windowButton("—") {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_MINIMIZED, true)
                .putString(KEY_MINIMIZED_LABEL, appLabel ?: "Linux applications")
                .apply()
            moveTaskToBack(true)
        }
        maximizeButton = windowButton("□") { toggleMaximize() }
        val close = windowButton("×") {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_MINIMIZED, false)
                .remove(KEY_MINIMIZED_LABEL)
                .apply()
            finish()
        }
        titleBar.addView(minimize)
        titleBar.addView(maximizeButton)
        titleBar.addView(close)
        // Linux applications draw their own X11/Wayland window decorations.
        // Do not place a second MT-Desk titlebar over the guest desktop.
        titleBar.visibility = View.GONE
        content.addView(frame, LinearLayout.LayoutParams(-1, -1))
        setContentView(content)
        val sizePreset = getSharedPreferences("mt_gnome", MODE_PRIVATE).getInt("linux_window_size", 1).coerceIn(0, 2)
        val widthRatio = when (sizePreset) { 0 -> .75f; 2 -> .96f; else -> .88f }
        val heightRatio = when (sizePreset) { 0 -> .72f; 2 -> .94f; else -> .84f }
        window.setLayout((resources.displayMetrics.widthPixels * widthRatio).toInt(), (resources.displayMetrics.heightPixels * heightRatio).toInt())
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        display.requestFocus()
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

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        distro = intent.getStringExtra(EXTRA_DISTRO) ?: distro
        desktopId = intent.getStringExtra(EXTRA_DESKTOP_ID)?.takeIf { it.isNotBlank() }
        appLabel = intent.getStringExtra(EXTRA_APP_LABEL)?.takeIf { it.isNotBlank() }
        desktopExec = intent.getStringExtra(EXTRA_DESKTOP_EXEC) ?: ""
        desktopTerminal = intent.getBooleanExtra(EXTRA_DESKTOP_TERMINAL, false)
        if (::titleText.isInitialized) titleText.text = appLabel ?: "MT-Desk Linux desktop"
        // Reuse the already-connected LorieView/Xorg session. Each Linux client becomes
        // another Openbox-managed window instead of creating a second Android renderer.
        if (launched.get() && display.connected()) {
            launched.set(false)
            launchLinuxTerminal()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun toggleMaximize() {
        val params = window.attributes
        if (!maximized) {
            savedWindowWidth = params.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels * .82f).toInt()
            savedWindowHeight = params.height.takeIf { it > 0 } ?: (resources.displayMetrics.heightPixels * .82f).toInt()
            window.setLayout(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            maximizeButton.text = "❐"
            maximized = true
        } else {
            window.setLayout(savedWindowWidth.coerceAtLeast(dp(320)), savedWindowHeight.coerceAtLeast(dp(240)))
            maximizeButton.text = "□"
            maximized = false
        }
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
            val socketDir = socket.parentFile
            var attempts = 0
            while (!isFinishing && !isUnixSocket(socket) && attempts < 80) {
                try { Thread.sleep(250) } catch (_: InterruptedException) { return@Thread }
                attempts++
            }
            if (isFinishing) return@Thread
            if (!isUnixSocket(socket)) {
                val detail = "X11 server did not publish a valid Unix socket after 20 seconds: " +
                    socket.absolutePath + "\\nSocket directory: " + socketDir?.absolutePath +
                    "\\nDirectory exists: " + (socketDir?.isDirectory == true) +
                    "\\nStale lock exists: " + File(filesDir, "tmp/.X0-lock").exists() +
                    "\\nA regular file named X0 is not accepted as a display socket."
                runOnUiThread { showFailure(detail) }
                return@Thread
            }
            appendStartupLog("Validated host X11 socket: " + socket.absolutePath)
            appendStartupLog("Checking first-launch graphics readiness (quiet mode).")
            val reportedBootCount = try { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT).toLong() } catch (_: Exception) { -1L }
            // Samsung builds may not expose BOOT_COUNT. This fallback is stable
            // during a boot and changes after the next restart.
            val bootIdentity = if (reportedBootCount >= 0L) reportedBootCount else try {
                java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().hashCode().toLong()
            } catch (_: Exception) {
                // Rounded boot-time fallback avoids millisecond sampling jitter.
                (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000L
            }
            val provisionKey = "linux_graphics_ready_" + distro + "_x11"
            val backendPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            val provisionCached = backendPrefs.getLong(provisionKey, Long.MIN_VALUE) == bootIdentity
            val provision = if (provisionCached) {
                Pair(0, "Linux graphics dependencies already verified for this boot.")
            } else LinuxDistroLauncher.ensureGraphicsPackages(distro, waylandPrimary) { line ->
                appendStartupLog(line)
            }
            if (provision.first != 0) {
                runOnUiThread {
                    showFailure("Could not prepare the Linux graphics runtime.\n" +
                        provision.second.ifBlank { "Package installation failed with exit " + provision.first + "." })
                }
                return@Thread
            }
            // Cache successful dependency verification for this boot. A reboot
            // invalidates the marker; launching more apps in this session does not
            // repeat package installation or dpkg checks.
            backendPrefs.edit().putLong(provisionKey, bootIdentity).apply()
            if (!provisionCached) {
                // First-time provisioning can add launchers (GNOME Terminal, xterm,
                // CLI tools); request one catalogue refresh when returning home.
                getSharedPreferences("mt_gnome", MODE_PRIVATE).edit().putLong("linux_apps_scan_time", 0L).apply()
            }

            appendStartupLog("Checking the Android-hosted X11 display connection…")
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
                val existingWayland = LinuxDistroLauncher.checkWaylandCompositor(distro)
                val compositor = if (existingWayland.first == 0) {
                    Pair(0, "Existing Wayland/Xwayland session reused")
                } else {
                    LinuxDistroLauncher.startWaylandCompositor(distro) { line -> appendStartupLog(line) }
                }
                if (compositor.first != 0) {
                    runOnUiThread {
                        showFailure("Wayland startup failed. Install the 'weston' and 'xwayland' packages in this distribution, or choose X11 fallback.\n${compositor.second}")
                    }
                    return@Thread
                }
                result = if (targetId.isNullOrBlank()) {
                    LinuxDistroLauncher.launchGnomeTerminalWayland(distro)
                } else {
                    LinuxDistroLauncher.launchDesktopEntryWayland(distro, targetId, desktopTerminal, desktopExec)
                }
                if (result.first == 0) {
                    recoveryAttempts = 0
                    main.removeCallbacks(healthCheck)
                    main.postDelayed(healthCheck, 7000L)
                }
            } else {
                appendStartupLog("Starting Linux window manager on the Android X11 display…")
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
                    LinuxDistroLauncher.launchDesktopEntry(distro, targetId, desktopTerminal, desktopExec)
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
                    display.postDelayed({
                        if (!isFinishing) {
                            status.visibility = View.GONE
                            logScroll.visibility = View.GONE
                            if (frame.childCount > 2) frame.getChildAt(2).visibility = View.GONE
                            titleBar.visibility = View.GONE
                        }
                    }, 1200)
                }
            }
        }, "MTDesk-Linux-GUI").apply { isDaemon = true; start() }
    }

    /** Accept only a real Unix-domain socket; an empty file named X0 is not a display. */
    private fun isUnixSocket(file: File): Boolean = try {
        if (!file.exists()) false
        else {
            val mode = Os.lstat(file.absolutePath).st_mode
            (mode and OsConstants.S_IFMT) == OsConstants.S_IFSOCK
        }
    } catch (_: Exception) {
        false
    }

    private fun appendStartupLog(line: String) {
        synchronized(startupLogs) {
            startupLogs.append(line).append('\n')
            if (startupLogs.length > 240_000) startupLogs.delete(0, startupLogs.length - 200_000)
        }
        runOnUiThread {
            if (!isFinishing && ::status.isInitialized) {
                status.text = synchronized(startupLogs) { startupLogs.toString() }
                if (::logScroll.isInitialized) logScroll.post { logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
            }
        }
    }

    private fun statusOnMain(value: String) {
        appendStartupLog("[${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}] $value")
        runOnUiThread {
            if (!isFinishing) {
                status.visibility = TextView.VISIBLE
                status.text = synchronized(startupLogs) { startupLogs.toString() }
                if (::logScroll.isInitialized) logScroll.post { logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
            }
        }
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
        appendStartupLog("DISPLAY STARTUP FAILED")
        appendStartupLog(message)
        runOnUiThread {
            logScroll.visibility = View.VISIBLE
            status.visibility = TextView.VISIBLE
            status.text = synchronized(startupLogs) { startupLogs.toString() }
            if (frame.childCount > 2) frame.getChildAt(2).visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        val lockPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (lockPrefs.getBoolean(LockSecurityActivity.KEY_ENABLED, false) &&
            !lockPrefs.getBoolean(LockSecurityActivity.KEY_SESSION_UNLOCKED, false)) {
            main.removeCallbacks(healthCheck)
            try { stopService(Intent(this, DesktopDockService::class.java)) } catch (_: Exception) {}
            try { stopService(Intent(this, PointerOverlayService::class.java)) } catch (_: Exception) {}
            if (!lockScreenLaunching) {
                lockScreenLaunching = true
                startActivityForResult(Intent(this, LockSecurityActivity::class.java)
                    .putExtra(LockSecurityActivity.EXTRA_LOCKED, true), LOCK_REQUEST_CODE)
            }
            return
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_MINIMIZED, false).apply()
        if (waylandPrimary && launched.get()) main.postDelayed(healthCheck, 3000L)
    }

    @Deprecated("Deprecated in Android; retained for the minimum supported API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == LOCK_REQUEST_CODE) {
            lockScreenLaunching = false
            if (resultCode != RESULT_OK &&
                getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(LockSecurityActivity.KEY_ENABLED, false)) {
                main.post { if (!isFinishing) onResume() }
            }
        }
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
        const val EXTRA_DESKTOP_EXEC = "com.mt.gnome.extra.DESKTOP_EXEC"
        const val EXTRA_DESKTOP_TERMINAL = "com.mt.gnome.extra.DESKTOP_TERMINAL"
        private const val PREFS = "mt_gnome"
        const val KEY_BACKEND = "linux_display_backend"
        private const val KEY_BACKEND_EXPLICIT = "linux_display_backend_explicit"
        private const val KEY_BACKEND_PREFS_VERSION = "linux_display_backend_prefs_version"
        const val KEY_MINIMIZED = "linux_display_minimized"
        const val KEY_MINIMIZED_LABEL = "linux_display_minimized_label"
        const val BACKEND_WAYLAND = "wayland"
        const val BACKEND_X11 = "x11"
        private const val MAX_RECOVERY_ATTEMPTS = 2
        private const val LOCK_REQUEST_CODE = 7310
        private const val TAG = "MT-Desk.DisplayHost"
    }
}
