package com.mt.gnome

import com.mt.os.x11.X11ServiceClient

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.ClipData
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.net.Uri
import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowManager
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import com.mt.gnome.window.MTWindowManager
import com.mt.gnome.window.MTManagedDialog
import com.mt.gnome.plugins.MTAppDescriptor
import com.mt.gnome.plugins.MTAppFactory
import com.mt.gnome.plugins.MTAppRegistration
import com.mt.gnome.plugins.MTAppRegistry
import com.mt.gnome.plugins.MTAppsHost
import com.mt.gnome.plugins.MTTerminalAppView

class GnomeHomeActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("mt_gnome", MODE_PRIVATE) }
    private val muted = Color.rgb(174, 180, 199)
    private lateinit var desktop: LinearLayout
    private var desktopHost: FrameLayout? = null
    private var desktopLayer: LinearLayout? = null
    private var mtWindowManager: MTWindowManager? = null
    private val mtAppRegistry = MTAppRegistry()
    private var mtAppsHost: MTAppsHost? = null
    private lateinit var appGrid: GridLayout
    private lateinit var search: EditText
    private lateinit var clock: TextView
    private lateinit var resolution: TextView
    private lateinit var rootStatus: TextView
    private var apps: List<ResolveInfo> = emptyList()
    private var wallpaperName = "Aurora"
    private var activeWorkspace = 1
    private val wallpaperRequest = 4102
    companion object { private const val KEY_SCREEN_OFF_LOCK_DELAY = "screen_off_lock_delay_seconds" }
    private data class LinuxDesktopApp(val distro: String, val name: String, val desktopId: String, val exec: String, val categories: String = "", val iconBitmap: android.graphics.Bitmap? = null, val terminal: Boolean = false)
    private var linuxApps: List<LinuxDesktopApp> = emptyList()
    private var linuxScanRunning = false
    private var pendingApplicationDrawer = false
    private var linuxScanSummary = ""
    private var lastLinuxScanAt = 0L
    private var applicationDrawerRefresh: (() -> Unit)? = null
    private var lockScreenLaunching = false
    private val screenLockHandler = Handler(Looper.getMainLooper())
    private val screenOffLock = Runnable {
        if (prefs.getBoolean(LockSecurityActivity.KEY_ENABLED, false)) {
            prefs.edit().putBoolean(LockSecurityActivity.KEY_SESSION_UNLOCKED, false).apply()
        }
    }
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenLockHandler.removeCallbacks(screenOffLock)
                    val seconds = prefs.getInt(KEY_SCREEN_OFF_LOCK_DELAY, 5).coerceIn(0, 300)
                    if (seconds == 0) screenLockHandler.post(screenOffLock)
                    else screenLockHandler.postDelayed(screenOffLock, seconds * 1000L)
                }
                Intent.ACTION_USER_PRESENT -> screenLockHandler.removeCallbacks(screenOffLock)
            }
        }
    }
    private var screenReceiverRegistered = false
    private var graphicsBootstrapStarted = false
    private var graphicsBootstrapClient: X11ServiceClient? = null

    /**
     * Start the Android-hosted X11 server once on the first MT-Desk launch of
     * each boot. The service stays alive after this Activity unbinds; Linux
     * application launches can attach their own renderer later without paying
     * the native X server startup cost again.
     */
    private fun startGraphicsBootstrapIfNeeded() {
        if (graphicsBootstrapStarted) return
        val bootCount = try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT).toLong()
        } catch (_: Exception) { -1L }
        val bootIdentity = if (bootCount >= 0L) bootCount else try {
            java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().hashCode().toLong()
        } catch (_: Exception) {
            (System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()) / 60_000L
        }
        if (prefs.getLong("graphics_server_boot_identity", Long.MIN_VALUE) == bootIdentity) return
        graphicsBootstrapStarted = true
        val client = X11ServiceClient(this, { connection, logcat ->
            try { connection.close() } catch (_: Exception) {}
            try { logcat?.close() } catch (_: Exception) {}
            prefs.edit().putLong("graphics_server_boot_identity", bootIdentity).apply()
            graphicsBootstrapClient?.disconnect()
            graphicsBootstrapClient = null
        }, { _, _ ->
            // Do not interrupt the desktop or show a blocking dependency screen.
            // Leave the marker unset so a later MT-Desk process start can retry.
            graphicsBootstrapClient?.disconnect()
            graphicsBootstrapClient = null
        })
        graphicsBootstrapClient = client
        client.connect()
    }
    private val distroIds = listOf("alpine", "debian", "ubuntu", "arch", "fedora", "void", "kali", "nixos", "gentoo", "opensuse", "rocky", "openwrt")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenStateReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenStateReceiver, screenFilter)
            }
            screenReceiverRegistered = true
        } catch (_: Exception) { screenReceiverRegistered = false }
        activeWorkspace = prefs.getInt("active_workspace", 1).coerceIn(1, 4)
        wallpaperName = prefs.getString(workspacePrefKey("wallpaper"), prefs.getString("wallpaper", prefs.getString("theme", "Aurora"))) ?: "Aurora"
        applyOrientationPreference()
        window.statusBarColor = themeColors()[0]
        window.navigationBarColor = themeColors()[0]
        enterDesktopMode()
        startGraphicsBootstrapIfNeeded()
        buildDesktop()
        mtAppsHost = MTAppsHost(this, requireNotNull(mtWindowManager), mtAppRegistry)
        registerBuiltinMTApps()
        loadApps()
        linuxApps = loadCachedLinuxApps()
        lastLinuxScanAt = prefs.getLong("linux_apps_scan_time", 0L)
        refreshLinuxApps()
        updateRootStatus()
        showFirstRunSetupIfNeeded()
        if (intent.getBooleanExtra("open_settings", false)) desktop.post { showAppearance() }
        desktop.post { handleTerminalControlIntent(intent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::desktop.isInitialized) desktop.post { handleTerminalControlIntent(intent) }
    }

    private fun handleTerminalControlIntent(source: Intent) {
        val command = source.getStringExtra("mt_desk_command")?.trim()?.lowercase(Locale.ROOT) ?: return
        val argument = source.getStringExtra("mt_desk_argument")?.trim().orEmpty()
        when (command) {
            "help" -> AlertDialog.Builder(this).setTitle("MT-Desk terminal commands")
                .setMessage("mtdesk settings | apps | files | tools | workspaces | refresh-linux | workspace 1-4 | lock")
                .setPositiveButton("OK", null).show()
            "settings" -> showAppearance()
            "apps" -> showApplicationDrawer()
            "files" -> openInternalWindow(FileManagerActivity::class.java)
            "tools" -> openInternalWindow(DesktopToolsActivity::class.java)
            "workspaces" -> showWorkspaceSwitcher()
            "refresh-linux" -> refreshLinuxApps(force = true)
            "workspace" -> {
                val number = argument.toIntOrNull()
                if (number != null && number in 1..4) {
                    activeWorkspace = number
                    prefs.edit().putInt("active_workspace", activeWorkspace).apply()
                    wallpaperName = prefs.getString(workspacePrefKey("wallpaper"), "Aurora") ?: "Aurora"
                    buildDesktop()
                    toast("Workspace " + activeWorkspace + " selected")
                } else toast("Usage: mtdesk workspace 1-4")
            }
            "lock" -> {
                prefs.edit().putBoolean(LockSecurityActivity.KEY_SESSION_UNLOCKED, false).apply()
                startActivity(Intent(this, LockSecurityActivity::class.java).putExtra(LockSecurityActivity.EXTRA_LOCKED, true))
            }
            else -> toast("Unknown MT-Desk command. Run: mtdesk help")
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        buildDesktop()
        updateResolution()
        updateRootStatus()
        refreshLinuxApps()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getBoolean(LockSecurityActivity.KEY_ENABLED, false) &&
            !prefs.getBoolean(LockSecurityActivity.KEY_SESSION_UNLOCKED, false)) {
            // Do not bring the desktop, dock, pointer, or Linux windows back while locked.
            try { stopService(Intent(this, DesktopDockService::class.java)) } catch (_: Exception) {}
            try { stopService(Intent(this, PointerOverlayService::class.java)) } catch (_: Exception) {}
            if (!lockScreenLaunching) {
                lockScreenLaunching = true
                startActivityForResult(Intent(this, LockSecurityActivity::class.java)
                    .putExtra(LockSecurityActivity.EXTRA_LOCKED, true), 7302)
            }
            return
        }
        enterDesktopMode()
        if (android.provider.Settings.canDrawOverlays(this)) {
            try { startService(Intent(this, DesktopDockService::class.java)) } catch (_: Exception) {}
            if (prefs.getString("input_mode", "direct") == "trackpad") {
                try { startService(Intent(this, PointerOverlayService::class.java)) } catch (_: Exception) {}
            }
        }
        if (::clock.isInitialized) updateClock()
        if (::desktop.isInitialized) {
            if (prefs.getBoolean(LinuxDisplayHostActivity.KEY_MINIMIZED, false)) buildDesktop()
            // Reload the timestamp invalidated by package provisioning in a
            // Linux display window before deciding whether the cached menu is fresh.
            lastLinuxScanAt = prefs.getLong("linux_apps_scan_time", 0L)
            refreshLinuxApps()
        }
        if (::resolution.isInitialized) updateResolution()
        if (::rootStatus.isInitialized) updateRootStatus()
    }

    override fun onDestroy() {
        screenLockHandler.removeCallbacks(screenOffLock)
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenStateReceiver) } catch (_: Exception) {}
            screenReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7302) {
            lockScreenLaunching = false
            if (resultCode != RESULT_OK && prefs.getBoolean(LockSecurityActivity.KEY_ENABLED, false)) {
                desktop.post { if (!isFinishing) onResume() }
            }
        }
        if(requestCode==wallpaperRequest && resultCode==RESULT_OK) {
            val uri=data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                prefs.edit().putString(workspacePrefKey("wallpaper_uri"),uri.toString()).remove("wallpaper_uri").apply()
                buildDesktop(); toast("Selected wallpaper applied")
            } catch(e:Exception) { toast("Could not apply wallpaper: ${e.message}") }
        }
        if (requestCode == 4103 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFileShortcut(uri)
            } catch (e: Exception) { toast("Could not retain file access: ${e.message}") }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterDesktopMode()
    }

    @Suppress("DEPRECATION")
    private fun enterDesktopMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        )
    }

    // Nature photographs are bundled into the APK, so wallpaper switching works offline.
    private fun wallpaperBackground(): Drawable {
        val custom = prefs.getString(workspacePrefKey("wallpaper_uri"), null) ?: if (activeWorkspace == 1) prefs.getString("wallpaper_uri", null) else null
        if (!custom.isNullOrBlank()) { try { return android.graphics.drawable.Drawable.createFromStream(contentResolver.openInputStream(Uri.parse(custom)), null) ?: GradientDrawable() } catch (_: Exception) {} }
        val imageName = when (wallpaperName) {
            "Forest" -> "forest.jpg"
            "Mountain Peaks" -> "mountain_peaks.jpg"
            "Tropical Beach" -> "tropical_beach.jpg"
            "Open Landscape" -> "open_landscape.jpg"
            else -> "mountain_lake.jpg"
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            assets.open("wallpapers/$imageName").use { BitmapFactory.decodeStream(it, null, bounds) }
            val targetW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val targetH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = assets.open("wallpapers/$imageName").use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw IllegalStateException("Wallpaper image could not be decoded")
            BitmapDrawable(resources, bitmap).apply { gravity = Gravity.FILL }
        } catch (_: Exception) {
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.rgb(35, 55, 78), Color.rgb(12, 24, 42)
            ))
        }
    }

    private fun workspacePrefKey(base: String, workspace: Int = activeWorkspace): String = "workspace_${workspace}_${base}"

    /**
     * Keep one MT-Desk-owned desktop root alive. Rebuilding the wallpaper and
     * desktop shortcuts replaces only the background layer; open MT windows
     * and their taskbar entries survive those refreshes.
     */
    private fun installDesktopRoot() {
        val host = desktopHost ?: FrameLayout(this).also {
            desktopHost = it
            setContentView(it)
        }
        desktopLayer?.let { host.removeView(it) }
        desktopLayer = desktop
        host.addView(desktop, 0, FrameLayout.LayoutParams(-1, -1))
        if (mtWindowManager == null) {
            mtWindowManager = MTWindowManager(this, host)
        }
    }

    private fun buildDesktop() {
        desktop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = wallpaperBackground()
        }

        // Desktop top panel: app menu, workspace, quick controls and live clock.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.argb(prefs.getInt("panel_opacity", 82).coerceIn(10, 100) * 255 / 100, 18, 23, 34), 14)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        val menu = Button(this).apply {
            text = "MT  ▾"; isAllCaps = false; textSize = 12f
            setTextColor(Color.WHITE); background = rounded(themeColors()[1], 10)
            setOnClickListener { showDesktopMenu(this) }
        }
        top.addView(menu, LinearLayout.LayoutParams(-2, dp(38)))
        if (prefs.getBoolean(LinuxDisplayHostActivity.KEY_MINIMIZED, false)) {
            val minimized = Button(this).apply {
                text = "▣  " + (prefs.getString(LinuxDisplayHostActivity.KEY_MINIMIZED_LABEL, "Linux apps") ?: "Linux apps")
                isAllCaps = false
                textSize = 10f
                setTextColor(Color.WHITE)
                background = rounded(themeColors()[1], 9)
                setOnClickListener {
                    val task = try {
                        (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).appTasks
                            .firstOrNull { it.taskInfo.topActivity?.className?.endsWith("LinuxDisplayHostActivity") == true }
                    } catch (_: Exception) { null }
                    try {
                        if (task != null) task.moveToFront()
                        else startActivity(Intent(this@GnomeHomeActivity, LinuxDisplayHostActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    } catch (_: Exception) { toast("Could not restore Linux display window") }
                }
            }
            top.addView(minimized, LinearLayout.LayoutParams(-2, dp(36)).apply { rightMargin = dp(6) })
        }
        top.addView(label(prefs.getString("desktop_profile_name", "Desktop") ?: "Desktop", 12, Color.WHITE, true).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -1, 1f))
        val workspace = Button(this).apply {
            text = prefs.getString(workspacePrefKey("name"), "Workspace $activeWorkspace") ?: "Workspace $activeWorkspace"; isAllCaps = false; textSize = 10f
            setTextColor(Color.WHITE); background = rounded(Color.TRANSPARENT, 8)
            setOnClickListener { showWorkspaceSwitcher() }
        }
        if (prefs.getBoolean("show_workspace_button", true)) top.addView(workspace)
        if (prefs.getBoolean("show_top_clock", true)) {
            val clockView = label(now(), 11, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0)
            }
            clock = clockView
            top.addView(clockView)
        }
        if (prefs.getBoolean("show_top_settings", true)) {
            val quick = Button(this).apply {
                text = "⚙"; isAllCaps = false; textSize = 16f
                setTextColor(Color.WHITE); background = rounded(Color.TRANSPARENT, 8)
                setOnClickListener { showAppearance() }
            }
            top.addView(quick, LinearLayout.LayoutParams(dp(42), dp(38)))
        }
        desktop.addView(top, LinearLayout.LayoutParams(-1, dp(44)))

        // PC-style desktop: only shortcuts explicitly added by the user are placed here.
        val surface = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(8))
        }
        val section = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        section.addView(label(prefs.getString(workspacePrefKey("name"), "Workspace $activeWorkspace") ?: "Workspace $activeWorkspace", 16, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        section.addView(Button(this).apply {
            text = "＋ Add"; isAllCaps = false; textSize = 10f
            setTextColor(Color.WHITE); background = rounded(Color.argb(175, 36, 48, 68), 9)
            setOnClickListener { showAddToDesktopMenu() }
        })
        surface.addView(section)
        val showAndroidApps = prefs.getBoolean("show_android_apps", true)
        val showLinuxApps = prefs.getBoolean("show_linux_apps", true)
        val shortcuts = prefs.getStringSet(workspacePrefKey("desktop_shortcuts"), emptySet()) ?: emptySet()
        val hidden = prefs.getStringSet(workspacePrefKey("hidden_desktop_shortcuts"), emptySet()) ?: emptySet()
        appGrid = GridLayout(this).apply {
            columnCount = prefs.getInt("desktop_columns", if (resources.configuration.screenWidthDp >= 700) 6 else 4).coerceIn(3, 8)
        }
        if (showAndroidApps) apps.forEach { app ->
            val key = "android:${app.activityInfo.packageName}/${app.activityInfo.name}"
            if (shortcuts.contains(key) && !hidden.contains(key)) addAndroidDesktopIcon(appGrid, app, key)
        }
        if (showLinuxApps) linuxApps.forEach { app ->
            val key = "linux:${app.distro}:${app.desktopId}"
            if (shortcuts.contains(key) && !hidden.contains(key)) addLinuxDesktopIcon(appGrid, app, key)
        }
        loadFileShortcuts().forEach { addFileDesktopIcon(appGrid, it) }
        appGrid.setOnDragListener { _, event ->
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> event.clipDescription?.label == "mt-desktop-app"
                android.view.DragEvent.ACTION_DROP -> {
                    val key = event.clipData?.getItemAt(0)?.text?.toString()
                    val entry = applicationMenuEntries().firstOrNull { it.key == key }
                    if (entry != null) addShortcut(entry)
                    true
                }
                else -> true
            }
        }
        val scroller = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER; addView(appGrid) }
        if (shortcuts.isEmpty() && loadFileShortcuts().isEmpty()) {
            surface.addView(label("Your desktop is clean. Open Applications and choose “Add to desktop” to place shortcuts here.",
                12, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(dp(20), dp(18), dp(20), dp(18)) })
        } else {
            surface.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        if (linuxScanRunning && showLinuxApps) surface.addView(label("Discovering Linux applications…", 10, Color.LTGRAY))
        desktop.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))

        // A familiar bottom dock. Each item can be hidden or restored in Customize.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(Color.argb(prefs.getInt("dock_surface_opacity", 88).coerceIn(10, 100) * 255 / 100, 18, 23, 34), 18)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            elevation = dp(12).toFloat()
        }
        data class DockEntry(val id: String, val glyph: String, val caption: String, val action: () -> Unit)
        val dockItems = listOf(
            DockEntry("apps", "▦", "Apps") { showApplicationDrawer() },
            DockEntry("files", "▤", "Files") { openInternalWindow(FileManagerActivity::class.java) },
            DockEntry("tools", "▣", "Tools") { openInternalWindow(DesktopToolsActivity::class.java) },
            DockEntry("workspaces", "▦", "Spaces") { showWorkspaceSwitcher() }
        )
        dockItems.forEach { (id, glyph, caption, action) ->
            if (prefs.getBoolean("dock_$id", true)) addDockButton(dock, glyph, caption, action)
        }
        val pinnedDock = prefs.getStringSet("dock_pinned_apps", emptySet()) ?: emptySet()
        pinnedDock.forEach { key ->
            val entry = applicationMenuEntries().firstOrNull { it.key == key }
            if (entry != null) {
                addDockIconButton(dock, entry.name.take(10),
                    entry.androidApp?.loadIcon(packageManager) ?: entry.linuxApp?.iconBitmap?.let { android.graphics.drawable.BitmapDrawable(resources, it) },
                    if (entry.linuxApp != null) "🐧" else "●") {
                    entry.androidApp?.let { launchApp(it) }
                    entry.linuxApp?.let { launchLinuxApp(it) }
                }
                dock.getChildAt(dock.childCount - 1)?.setOnLongClickListener { unpinDock(key); true }
            }
        }
        desktop.addView(dock, LinearLayout.LayoutParams(-2, dp(62)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(3)
            bottomMargin = dp(2)
        })
        installDesktopRoot()
    }

    private fun addAndroidDesktopIcon(grid: GridLayout, info: ResolveInfo, key: String) {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(7))
            background = rounded(Color.argb(35, 225, 232, 255), 12)
            setOnClickListener { launchApp(info) }
            setOnLongClickListener { confirmRemoveShortcut(key, info.loadLabel(packageManager).toString()); true }
        }
        cell.addView(ImageView(this).apply {
            setImageDrawable(info.loadIcon(packageManager)); scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(prefs.getInt("desktop_icon_size", 42).coerceIn(28, 64)), dp(prefs.getInt("desktop_icon_size", 42).coerceIn(28, 64))))
        if (prefs.getBoolean("desktop_icon_labels", true)) cell.addView(label(info.loadLabel(packageManager).toString(), 9, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, dp(32)))
        grid.addView(cell, GridLayout.LayoutParams().apply {
            width = dp(92); height = dp(94); columnSpec = GridLayout.spec(GridLayout.UNDEFINED)
            setMargins(dp(4), dp(4), dp(4), dp(4))
        })
    }

    private fun addLinuxDesktopIcon(grid: GridLayout, app: LinuxDesktopApp, key: String) {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(7))
            background = rounded(Color.argb(55, 42, 67, 77), 12)
            setOnClickListener { launchLinuxApp(app) }
            setOnLongClickListener { confirmRemoveShortcut(key, app.name); true }
        }
        if (app.iconBitmap != null) {
            val iconSize = prefs.getInt("desktop_icon_size", 42).coerceIn(28, 64)
            cell.addView(ImageView(this).apply {
                setImageBitmap(app.iconBitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)))
            if (prefs.getBoolean("desktop_icon_labels", true)) cell.addView(label(app.name, 9, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, dp(32)))
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = dp(92); height = dp(94); columnSpec = GridLayout.spec(GridLayout.UNDEFINED)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
            return
        }
        // Never substitute an Android launcher icon for a Linux application.
        // Use the Linux penguin whenever the distro has no packaged icon.
        val glyph = "🐧"
        // Linux shortcuts use the same icon footprint and cell geometry as Android shortcuts.
        val iconSize = prefs.getInt("desktop_icon_size", 42).coerceIn(28, 64)
        cell.addView(label(glyph, iconSize, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)))
        if (prefs.getBoolean("desktop_icon_labels", true)) cell.addView(label(app.name, 9, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, dp(32)))
        grid.addView(cell, GridLayout.LayoutParams().apply {
            width = dp(92); height = dp(94); columnSpec = GridLayout.spec(GridLayout.UNDEFINED)
            setMargins(dp(4), dp(4), dp(4), dp(4))
        })
    }

    private fun loadCachedLinuxApps(): List<LinuxDesktopApp> {
        val raw = prefs.getString("linux_apps_cache_json", null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val distro = item.optString("distro")
                val name = item.optString("name")
                val desktopId = item.optString("desktopId")
                val exec = item.optString("exec")
                if (distro.isBlank() || name.isBlank() || desktopId.isBlank()) return@mapNotNull null
                LinuxDesktopApp(distro, name, desktopId, exec, item.optString("categories"), null, item.optBoolean("terminal", false))
            }.distinctBy { it.distro + ":" + it.desktopId }.sortedBy { it.name.lowercase(Locale.ROOT) }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveCachedLinuxApps(items: List<LinuxDesktopApp>, scannedAt: Long) {
        val array = JSONArray()
        items.forEach { app -> array.put(JSONObject().apply {
            put("distro", app.distro); put("name", app.name); put("desktopId", app.desktopId)
            put("exec", app.exec); put("categories", app.categories); put("terminal", app.terminal)
        }) }
        prefs.edit().putString("linux_apps_cache_json", array.toString())
            .putLong("linux_apps_scan_time", scannedAt).apply()
    }
    private fun refreshLinuxApps(force: Boolean = false) {
        if (linuxScanRunning) return
        val bootCount = try { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT) } catch (_: Exception) { -1 }
        val scannedBoot = prefs.getInt("linux_apps_scan_boot_count", -2)
        if (!force && lastLinuxScanAt > 0L && scannedBoot == bootCount) return
        linuxScanRunning = true
        linuxScanSummary = "Scanning installed Linux distributions…"
        Thread {
            // XDG desktop entries are the application-menu source. Verify TryExec/Exec
            // inside each distro before exposing an item as launchable.
            val roots = distroIds.joinToString(" ") { "/data/local/mt-os/distros/$it" }
            val script = "set +e; set -f; for R in $roots; do " +
                "[ -x \"\$R/bin/sh\" ] || continue; D=\$(basename \"\$R\"); " +
                "mkdir -p \"\$R/usr/local/share/applications\"; " +
                "for T in xterm xfce4-terminal gnome-terminal kgx kitty alacritty konsole lxterminal mate-terminal tilix; do " +
                "chroot \"\$R\" /bin/sh -c 'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export PATH; command -v \"\$1\" >/dev/null 2>&1' _ \"\$T\" || continue; " +
                "case \"\$T\" in xterm) N='XTerm';; xfce4-terminal) N='XFCE Terminal';; gnome-terminal) N='GNOME Terminal';; kgx) N='GNOME Console';; kitty) N='Kitty';; alacritty) N='Alacritty';; konsole) N='Konsole';; lxterminal) N='LXTerminal';; mate-terminal) N='MATE Terminal';; tilix) N='Tilix';; esac; " +
                "cat > \"\$R/usr/local/share/applications/mt-terminal-\$T.desktop\" <<EOF\n[Desktop Entry]\nType=Application\nName=\$N\nExec=\$T\nIcon=utilities-terminal\nCategories=System;TerminalEmulator;\nTerminal=false\nEOF\n" +
                "done; " +
                "LIST=\"\$R/tmp/mt-desk-app-scan.list\"; mkdir -p \"\$R/tmp\"; : > \"\$LIST\"; " +
                "for P in \"\$R/usr/share/applications\" \"\$R/usr/local/share/applications\" \"\$R/root/.local/share/applications\"; do " +
                "[ -d \"\$P\" ] || continue; find \"\$P\" -type f -name '*.desktop' 2>/dev/null >> \"\$LIST\"; done; " +
                "sort -u \"\$LIST\" -o \"\$LIST\"; " +
                "while IFS= read -r F; do " +
                "N=\$(awk -F= '/^Name=/{print substr(\$0,index(\$0,\"=\")+1);exit}' \"\$F\"); " +
                "E=\$(awk -F= '/^Exec=/{print substr(\$0,index(\$0,\"=\")+1);exit}' \"\$F\"); " +
                "T=\$(awk -F= 'tolower(\$1)==\"terminal\"{print tolower(\$2);exit}' \"\$F\"); " +
                "TRY=\$(awk -F= '/^TryExec=/{print substr(\$0,index(\$0,\"=\")+1);exit}' \"\$F\"); " +
                "C=\$(awk -F= '/^Categories=/{print substr(\$0,index(\$0,\"=\")+1);exit}' \"\$F\"); " +
                "I=\$(awk -F= '/^Icon=/{print substr(\$0,index(\$0,\"=\")+1);exit}' \"\$F\"); " +
                "H=\$(awk -F= '/^(NoDisplay|Hidden)=/{v=tolower(\$2);if(v==\"true\"||v==\"1\")print \"yes\"}' \"\$F\" | head -n1); " +
                "DB=\$(awk -F= 'tolower(\$1)==\"dbusactivatable\"{print tolower(\$2);exit}' \"\$F\"); " +
                "[ -n \"\$N\" ] && [ -z \"\$H\" ] || continue; " +
                "if [ -n \"\$TRY\" ]; then chroot \"\$R\" /bin/sh -c 'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export PATH; command -v \"\$1\" >/dev/null 2>&1' _ \"\$TRY\" || continue; fi; " +
                "if [ -n \"\$E\" ]; then set -- \$E; BIN=\$1; " +
                "if [ \"\$BIN\" = env ]; then shift; while [ \"\$#\" -gt 0 ]; do case \"\$1\" in *=*) shift;; *) break;; esac; done; BIN=\$1; fi; " +
                "[ -n \"\$BIN\" ] || continue; chroot \"\$R\" /bin/sh -c 'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export PATH; command -v \"\$1\" >/dev/null 2>&1' _ \"\$BIN\" || continue; " +
                "elif [ \"\$DB\" != true ] || ! chroot \"\$R\" /bin/sh -c 'command -v gtk-launch >/dev/null 2>&1'; then continue; fi; " +
                "if [ \"\$T\" = true ]; then chroot \"\$R\" /bin/sh -c 'command -v xterm >/dev/null 2>&1 || command -v gnome-terminal >/dev/null 2>&1' || continue; fi; " +
                "ICONFILE=\"\"; case \"\$I\" in /*) [ -f \"\$R\$I\" ] && ICONFILE=\"\$R\$I\";; ?*) " +
                "for Q in \"\$R/usr/share/icons/hicolor/128x128/apps/\$I.png\" \"\$R/usr/share/icons/hicolor/64x64/apps/\$I.png\" \"\$R/usr/share/icons/hicolor/48x48/apps/\$I.png\" \"\$R/usr/share/pixmaps/\$I.png\" \"\$R/usr/share/pixmaps/\$I\"; do " +
                "[ -f \"\$Q\" ] && { ICONFILE=\"\$Q\"; break; }; done;; esac; " +
                "ICON64=\"\"; [ -z \"\$ICONFILE\" ] || ICON64=\$(base64 \"\$ICONFILE\" 2>/dev/null | tr -d '\\n'); " +
                "B=\$(basename \"\$F\" .desktop); printf '%s\\t%s\\t%s\\t%s\\t%s\\t%s\\t%s\\n' \"\$D\" \"\$N\" \"\$B\" \"\$E\" \"\$C\" \"\$ICON64\" \"\$T\"; " +
                "done < \"\$LIST\"; " +
                // Also expose useful interactive CLI programs as launchable menu
                // entries. They are opened in a managed xterm window, not executed
                // invisibly in the background.
                "for T in cmatrix sl htop btop top bashtop bpytop neofetch fastfetch ncdu ranger nnn mc nano vim nvim less tty-clock cava python python3 ipython pypy3 node ruby lua; do " +
                "chroot \"\$R\" /bin/sh -c 'PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export PATH; command -v \"\$1\" >/dev/null 2>&1' _ \"\$T\" || continue; " +
                "case \"\$T\" in cmatrix) N='CMatrix';; sl) N='Steam Locomotive (sl)';; python) N='Python';; python3) N='Python 3';; ipython) N='IPython';; pypy3) N='PyPy 3';; node) N='Node.js REPL';; ruby) N='Ruby';; lua) N='Lua';; htop) N='htop';; btop) N='btop';; top) N='System Monitor (top)';; bashtop) N='BashTop';; bpytop) N='Bpytop';; neofetch) N='Neofetch';; fastfetch) N='Fastfetch';; ncdu) N='NCurses Disk Usage';; ranger) N='Ranger File Manager';; nnn) N='nnn File Manager';; mc) N='Midnight Commander';; nano) N='Nano Editor';; vim) N='Vim Editor';; nvim) N='Neovim';; less) N='Pager (less)';; tty-clock) N='Terminal Clock';; cava) N='Cava Audio Visualizer';; esac; " +
                "printf '%s\\t%s\\t%s\\t%s\\t%s\\t%s\\ttrue\\n' \"\$D\" \"\$N\" \"cli-\$T\" \"\$T\" 'TerminalEmulator;System;' ''; " +
                "done; rm -f \"\$LIST\"; done"
            val result = RootWindowBridge(this).runRoot(script)
            val parsed: List<LinuxDesktopApp> = result.lineSequence().mapNotNull { line ->
                val p = line.split('\t', limit = 7)
                if (p.size >= 4 && p[0].isNotBlank() && p[1].isNotBlank() && p[2].isNotBlank()) {
                    val icon = p.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { encoded ->
                        try {
                            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } catch (_: Exception) { null }
                    }
                    LinuxDesktopApp(p[0], p[1], p[2], p[3], p.getOrElse(4) { "" }, icon,
                        p.getOrElse(6) { "false" }.equals("true", ignoreCase = true))
                } else null
            }.distinctBy { it.distro + ":" + it.desktopId }
                .sortedBy { it.name.lowercase(Locale.getDefault()) }
                .toList()
            runOnUiThread {
                val scanSucceeded = result.contains("exit=0")
                val scannedAt = System.currentTimeMillis()
                linuxApps = if (scanSucceeded || linuxApps.isEmpty()) parsed else linuxApps
                if (scanSucceeded) {
                    saveCachedLinuxApps(parsed, scannedAt)
                    prefs.edit().putInt("linux_apps_scan_boot_count", bootCount).apply()
                }
                linuxScanRunning = false
                lastLinuxScanAt = if (scanSucceeded) scannedAt else 0L
                linuxScanSummary = if (!scanSucceeded) { "Linux application scan failed; showing the last saved catalogue when available: " + result.takeLast(1200) } else if (parsed.isEmpty()) {
                    "No launchable desktop entries were found. Entries with missing executables, hidden flags, or unavailable terminal emulators are excluded."
                } else {
                    "Found ${parsed.size} launchable Linux applications across ${parsed.map { it.distro }.distinct().size} installed distributions."
                }
                if (!isFinishing && !isDestroyed) {
                    buildDesktop()
                    applicationDrawerRefresh?.invoke()
                    applicationDrawerRefresh = null
                    if (pendingApplicationDrawer) {
                        pendingApplicationDrawer = false
                        showApplicationDrawer()
                    }
                }
            }
        }.apply { isDaemon = true; name = "MT-Desk-LinuxAppScan"; start() }
    }

    private fun launchLinuxApp(app: LinuxDesktopApp) {
        val manager = mtWindowManager ?: return toast("MT window manager is not ready")
        val windowId = "linux.${app.distro}.${app.desktopId.ifBlank { "terminal" }}"
            .replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val surface = try {
            MTLinuxDisplayView(
                activity = this,
                distro = app.distro,
                desktopId = app.desktopId.takeIf { it.isNotBlank() },
                appLabel = app.name,
                desktopExec = app.exec,
                desktopTerminal = app.terminal
            )
        } catch (error: Throwable) {
            toast("Could not create embedded Linux surface: ${error.message}")
            return
        }
        try {
            manager.open(
                MTWindowManager.WindowSpec(
                    id = windowId,
                    title = app.name,
                    widthDp = 760,
                    heightDp = 520,
                    minWidthDp = 320,
                    minHeightDp = 220
                ),
                surface
            )
        } catch (error: Throwable) {
            surface.dispose()
            toast("Could not open Linux MT window: ${error.message}")
        }
    }

    private fun confirmRemoveShortcut(key: String, title: String) {
        AlertDialog.Builder(this).setTitle("Remove desktop shortcut?")
            .setMessage("\"$title\" will be removed from this desktop only. The installed app is not uninstalled.")
            .setNegativeButton("Cancel", null).setPositiveButton("Remove") { _, _ ->
                val hidden = (prefs.getStringSet(workspacePrefKey("hidden_desktop_shortcuts"), emptySet()) ?: emptySet()).toMutableSet()
                hidden.add(key); prefs.edit().putStringSet(workspacePrefKey("hidden_desktop_shortcuts"), hidden).apply(); buildDesktop()
            }.show()
    }

    private fun registerBuiltinMTApps() {
        if (mtAppRegistry.find("mt.settings") == null) mtAppsHost?.register(
            MTAppRegistration(
                MTAppDescriptor(
                    id = "mt.settings",
                    name = "MT Settings",
                    version = "1.0.0",
                    description = "Configure the MT-Desk desktop"
                ),
                MTAppFactory { context ->
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(18), dp(18), dp(18), dp(18))
                        setBackgroundColor(Color.rgb(20, 29, 43))
                        addView(label("MT Settings", 19, Color.WHITE, true))
                        addView(label("Open the full desktop control center in its own managed window.", 12, muted))
                        addView(Button(context).apply {
                            text = "Open MT Settings"
                            isAllCaps = false
                            setOnClickListener { showAppearance() }
                        })
                    }
                }
            )
        )
        if (mtAppRegistry.find("mt.terminal") == null) mtAppsHost?.register(
            MTAppRegistration(
                MTAppDescriptor(
                    id = "mt.terminal",
                    name = "MT Terminal",
                    version = "1.0.0",
                    description = "GNOME Terminal for the selected Linux distribution",
                    icon = "terminal"
                ),
                MTAppFactory { context ->
                    MTTerminalAppView(
                        context,
                        onLaunch = { launchGnomeTerminalFromMTApp() },
                        onManageDistributions = { startActivity(Intent(this, DistroCatalogActivity::class.java)) }
                    )
                }
            )
        )
    }

    /** Launch the real GNOME Terminal desktop entry from an installed distro. */
    private fun launchGnomeTerminalFromMTApp() {
        val selected = prefs.getString("active_distro", null)
        val app = linuxApps.firstOrNull {
            (selected == null || it.distro == selected) &&
                (it.exec.contains("gnome-terminal") || it.desktopId.contains("gnome-terminal", true))
        } ?: linuxApps.firstOrNull {
            it.exec.contains("gnome-terminal") || it.desktopId.contains("gnome-terminal", true)
        }
        if (app != null) {
            launchLinuxApp(app)
        } else {
            toast("GNOME Terminal is not installed in an available Linux distribution. Open Linux Distributions to install it.")
            startActivity(Intent(this, DistroCatalogActivity::class.java))
        }
    }

    private fun showMTApps() {
        val host = mtAppsHost ?: return toast("MT Apps host is not ready yet")
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setBackgroundColor(Color.rgb(20, 29, 43))
            addView(label("MT Apps", 19, Color.WHITE, true))
            addView(label("Installed MT-Desk extensions", 11, muted).apply {
                setPadding(0, dp(3), 0, dp(10))
            })
        }
        host.descriptors().forEach { app ->
            content.addView(Button(this).apply {
                text = app.name
                isAllCaps = false
                setOnClickListener {
                    try { host.launch(app.id) }
                    catch (error: Exception) { toast("Could not open ${app.name}: ${error.message}") }
                }
            }, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(6) })
        }
        mtWindowManager?.open(
            MTWindowManager.WindowSpec("mt.apps", "MT Apps", 380, 420),
            content
        )
    }

    private fun showDesktopMenu(anchor: View) {
        val items = arrayOf("Applications", "Files", "Desktop settings", "Refresh Linux apps", "Workspaces", "Linux graphics diagnostics", "System settings", "MT Apps")
        AlertDialog.Builder(this).setTitle("MT-Desk").setItems(items) { _, which ->
            when (which) {
                0 -> showApplicationDrawer()
                1 -> openInternalWindow(FileManagerActivity::class.java)
                2 -> showDesktopCustomizer()
                3 -> refreshLinuxApps(force = true)
                4 -> showWorkspaceSwitcher()
                5 -> startActivity(Intent(this, LinuxGraphicsTestActivity::class.java))
                6 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                7 -> showMTApps()
            }
        }.show()
    }

    private data class AppMenuEntry(
        val name: String, val category: String, val source: String,
        val key: String, val androidApp: ResolveInfo? = null, val linuxApp: LinuxDesktopApp? = null
    )

    private fun androidAppCategory(app: ResolveInfo): String {
        val text = (app.loadLabel(packageManager).toString() + " " + app.activityInfo.packageName).lowercase(Locale.ROOT)
        return when {
            listOf("browser", "chrome", "firefox", "internet", "mail", "email", "messag", "telegram", "whatsapp", "signal").any { text.contains(it) } -> "Internet"
            listOf("camera", "gallery", "photo", "video", "music", "audio", "youtube", "media").any { text.contains(it) } -> "Multimedia"
            listOf("word", "office", "document", "sheet", "pdf", "reader", "notes").any { text.contains(it) } -> "Office"
            listOf("settings", "file", "manager", "terminal", "backup", "security", "system").any { text.contains(it) } -> "System"
            listOf("developer", "ide", "code", "editor", "git", "debug").any { text.contains(it) } -> "Development"
            listOf("game", "play").any { text.contains(it) } -> "Games"
            listOf("calculator", "calendar", "clock", "contacts", "weather", "download", "maps").any { text.contains(it) } -> "Utilities"
            else -> "Other"
        }
    }

    private fun linuxAppCategory(app: LinuxDesktopApp): String {
        val categories = app.categories.lowercase(Locale.ROOT)
        val identity = (app.name + " " + app.desktopId).lowercase(Locale.ROOT)
        fun has(vararg values: String) = values.any { categories.contains(it) || identity.contains(it) }
        return when {
            categories.contains("terminalemulator") || categories.contains("terminal") -> "Command Line"
            has("information-gathering", "information_gathering", "information gathering", "reconnaissance", "01-") -> "Information Gathering"
            has("vulnerability-analysis", "vulnerability_analysis", "vulnerability analysis", "02-") -> "Vulnerability Analysis"
            has("web-application-analysis", "web_application_analysis", "web application analysis", "03-") -> "Web Application Analysis"
            has("database-assessment", "database_assessment", "database assessment", "04-") -> "Database Assessment"
            has("password-attacks", "password_attacks", "password attacks", "05-") -> "Password Attacks"
            has("wireless-attacks", "wireless_attacks", "wireless attacks", "06-") -> "Wireless Attacks"
            has("reverse-engineering", "reverse_engineering", "reverse engineering", "07-") -> "Reverse Engineering"
            has("exploitation-tools", "exploitation_tools", "exploitation tools", "08-") -> "Exploitation Tools"
            has("sniffing-spoofing", "sniffing_spoofing", "sniffing & spoofing", "09-") -> "Sniffing & Spoofing"
            has("post-exploitation", "post_exploitation", "post exploitation", "10-") -> "Post Exploitation"
            has("forensics", "forensic", "11-") -> "Forensics"
            has("reporting", "report", "12-") -> "Reporting"
            has("social-engineering", "social_engineering", "social engineering", "13-") -> "Social Engineering"
            has("system-services", "system_services", "system services", "14-") -> "System Services"
            has("hardware-hacking", "hardware_hacking", "hardware hacking", "15-") -> "Hardware Hacking"
            categories.contains("security") || categories.contains("pentest") -> "Security Tools"
            categories.contains("development") || categories.contains("ide") -> "Development"
            categories.contains("network") || categories.contains("webbrowser") -> "Internet & Networking"
            categories.contains("audio") || categories.contains("video") || categories.contains("graphics") -> "Multimedia"
            categories.contains("office") || categories.contains("publishing") -> "Office"
            categories.contains("system") || categories.contains("settings") -> "System"
            categories.contains("utility") || categories.contains("accessibility") -> "Utilities"
            categories.contains("game") -> "Games"
            categories.contains("education") -> "Education"
            else -> "Other Linux Applications"
        }
    }
    private fun applicationMenuEntries(): List<AppMenuEntry> {
        val result = mutableListOf<AppMenuEntry>()
        if (prefs.getBoolean("show_android_apps", true)) apps.forEach { app ->
            val key = "android:${app.activityInfo.packageName}/${app.activityInfo.name}"
            result.add(AppMenuEntry(app.loadLabel(packageManager).toString(), androidAppCategory(app), "Android", key, androidApp = app))
        }
        if (prefs.getBoolean("show_linux_apps", true)) linuxApps.forEach { app ->
            val key = "linux:${app.distro}:${app.desktopId}"
            result.add(AppMenuEntry(app.name, linuxAppCategory(app), "Linux", key, linuxApp = app))
        }
        return result.sortedWith(compareBy<AppMenuEntry> { it.category }.thenBy { it.name.lowercase(Locale.ROOT) })
    }


    private data class DesktopFileShortcut(val uri: String, val label: String, val mime: String)

    private fun showAddToDesktopMenu() {
        AlertDialog.Builder(this).setTitle("Add to desktop")
            .setItems(arrayOf("Choose any file (PDF, document, image, video…)", "Add Android or Linux application")) { _, which ->
                if (which == 0) {
                    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        type = "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    try { startActivityForResult(picker, 4103) } catch (_: Exception) { toast("No file picker is available") }
                } else showApplicationDrawer()
            }.show()
    }

    private fun addFileShortcut(uri: Uri) {
        val name = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: Exception) { null } ?: uri.lastPathSegment ?: "File"
        val mime = contentResolver.getType(uri) ?: "*/*"
        val items = loadFileShortcuts().filterNot { it.uri == uri.toString() } + DesktopFileShortcut(uri.toString(), name, mime)
        val json = JSONArray()
        items.forEach { json.put(JSONObject().put("uri", it.uri).put("label", it.label).put("mime", it.mime)) }
        prefs.edit().putString(workspacePrefKey("file_shortcuts"), json.toString()).apply()
        buildDesktop()
        toast("$name added to this workspace")
    }

    private fun loadFileShortcuts(): List<DesktopFileShortcut> {
        val raw = prefs.getString(workspacePrefKey("file_shortcuts"), null) ?: return emptyList()
        return try {
            val json = JSONArray(raw)
            (0 until json.length()).mapNotNull { index ->
                val item = json.optJSONObject(index) ?: return@mapNotNull null
                val uri = item.optString("uri")
                if (uri.isBlank()) null else DesktopFileShortcut(uri, item.optString("label", "File"), item.optString("mime", "*/*"))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun addFileDesktopIcon(grid: GridLayout, file: DesktopFileShortcut) {
        val uri = Uri.parse(file.uri)
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(7))
            background = rounded(Color.argb(45, 225, 232, 255), 12)
            setOnClickListener {
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, file.mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try { startActivity(Intent.createChooser(view, "Open " + file.label)) }
                catch (_: Exception) { toast("No application can open " + file.label) }
            }
            setOnLongClickListener {
                AlertDialog.Builder(this@GnomeHomeActivity).setTitle(file.label)
                    .setItems(arrayOf("Open", "Remove from desktop")) { _, which ->
                        if (which == 0) performClick() else {
                            val keep = loadFileShortcuts().filterNot { it.uri == file.uri }
                            val json = JSONArray()
                            keep.forEach { json.put(JSONObject().put("uri", it.uri).put("label", it.label).put("mime", it.mime)) }
                            prefs.edit().putString(workspacePrefKey("file_shortcuts"), json.toString()).apply()
                            buildDesktop()
                        }
                    }.show()
                true
            }
        }
        cell.addView(createFileTypeIcon(file), LinearLayout.LayoutParams(dp(56), dp(56)))
        if (prefs.getBoolean("desktop_icon_labels", true)) {
            cell.addView(label(file.label, 9, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, dp(32)))
        }
        grid.addView(cell, GridLayout.LayoutParams().apply {
            width = dp(92); height = dp(94)
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED)
            setMargins(dp(4), dp(4), dp(4), dp(4))
        })
    }

    /**
     * Draw a recognisable document tile with a folded corner and a file-type badge.
     * Resolve by MIME first, then extension so providers returning a
     * generic or unknown MIME type still get the correct icon.
     */
    private fun createFileTypeIcon(file: DesktopFileShortcut): View {
        val extension = file.label.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = file.mime.lowercase(Locale.ROOT)
        val kind = when {
            mime == "application/pdf" || extension == "pdf" -> "PDF" to Color.rgb(205, 55, 55)
            mime.startsWith("video/") || extension in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v") ->
                "VIDEO" to Color.rgb(112, 83, 190)
            mime.startsWith("audio/") || extension in setOf("mp3", "wav", "ogg", "m4a", "flac", "aac", "opus") ->
                "AUDIO" to Color.rgb(28, 145, 132)
            mime.startsWith("image/") || extension in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic") ->
                "IMAGE" to Color.rgb(45, 137, 105)
            mime.contains("word") || extension in setOf("doc", "docx", "odt", "rtf") ->
                "DOC" to Color.rgb(55, 111, 190)
            mime.contains("sheet") || mime.contains("excel") || extension in setOf("xls", "xlsx", "ods", "csv") ->
                "SHEET" to Color.rgb(45, 139, 91)
            mime.contains("presentation") || mime.contains("powerpoint") || extension in setOf("ppt", "pptx", "odp") ->
                "SLIDE" to Color.rgb(205, 112, 55)
            mime.contains("zip") || mime.contains("compressed") || extension in setOf("zip", "7z", "rar", "tar", "gz", "xz") ->
                "ARCHIVE" to Color.rgb(153, 116, 55)
            mime.startsWith("text/") || extension in setOf("txt", "md", "log", "json", "xml", "kt", "java", "py", "sh") ->
                "TEXT" to Color.rgb(82, 126, 160)
            mime.contains("apk") || extension == "apk" -> "APK" to Color.rgb(50, 150, 105)
            else -> (extension.takeIf { it.isNotBlank() }?.take(5)?.uppercase(Locale.ROOT) ?: "FILE") to Color.rgb(91, 105, 130)
        }
        return object : View(this@GnomeHomeActivity) {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat()
                val h = height.toFloat()
                val page = android.graphics.RectF(w * .19f, h * .07f, w * .80f, h * .91f)
                paint.color = Color.argb(235, 247, 249, 255)
                canvas.drawRoundRect(page, w * .09f, w * .09f, paint)
                val fold = android.graphics.Path().apply {
                    moveTo(w * .60f, h * .07f)
                    lineTo(w * .80f, h * .27f)
                    lineTo(w * .60f, h * .27f)
                    close()
                }
                paint.color = Color.rgb(205, 213, 229)
                canvas.drawPath(fold, paint)
                paint.color = kind.second
                canvas.drawRoundRect(android.graphics.RectF(w * .13f, h * .48f, w * .87f, h * .78f),
                    w * .055f, w * .055f, paint)
                paint.color = Color.WHITE
                paint.textAlign = android.graphics.Paint.Align.CENTER
                paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                paint.textSize = when (kind.first.length) { in 1..3 -> w * .19f; in 4..5 -> w * .145f; else -> w * .115f }
                canvas.drawText(kind.first, w * .50f, h * .675f, paint)
                paint.color = Color.rgb(178, 188, 205)
                paint.strokeWidth = w * .025f
                canvas.drawLine(w * .29f, h * .36f, w * .66f, h * .36f, paint)
                canvas.drawLine(w * .29f, h * .42f, w * .58f, h * .42f, paint)
            }
        }.apply { contentDescription = "${kind.first.lowercase(Locale.ROOT)} file: ${file.label}" }
    }

    private fun pinDock(entry: AppMenuEntry) {
        val pins = (prefs.getStringSet("dock_pinned_apps", emptySet()) ?: emptySet()).toMutableSet()
        pins.add(entry.key)
        prefs.edit().putStringSet("dock_pinned_apps", pins).apply()
        buildDesktop()
        toast(entry.name + " pinned to bottom bar")
    }

    private fun unpinDock(key: String) {
        val pins = (prefs.getStringSet("dock_pinned_apps", emptySet()) ?: emptySet()).toMutableSet()
        pins.remove(key)
        prefs.edit().putStringSet("dock_pinned_apps", pins).apply()
        buildDesktop()
    }

    private fun addShortcut(entry: AppMenuEntry) {
        val shortcuts = (prefs.getStringSet(workspacePrefKey("desktop_shortcuts"), emptySet()) ?: emptySet()).toMutableSet()
        shortcuts.add(entry.key)
        val hidden = (prefs.getStringSet("hidden_desktop_shortcuts", emptySet()) ?: emptySet()).toMutableSet()
        hidden.remove(entry.key)
        prefs.edit().putStringSet(workspacePrefKey("desktop_shortcuts"), shortcuts).putStringSet(workspacePrefKey("hidden_desktop_shortcuts"), hidden).apply()
        buildDesktop()
        toast("${entry.name} added to desktop")
    }

    private fun showApplicationDrawer() {
        var entries = applicationMenuEntries()
        if (entries.isEmpty()) {
            if (linuxScanRunning && prefs.getBoolean("show_linux_apps", true)) {
                pendingApplicationDrawer = true
                AlertDialog.Builder(this).setTitle("Loading Linux applications")
                    .setMessage("MT-Desk is checking installed desktop launchers and terminal emulators. The application menu will open automatically when the scan finishes.")
                    .setNegativeButton("Close") { _, _ -> pendingApplicationDrawer = false }
                    .setOnCancelListener { pendingApplicationDrawer = false }
                    .show()
            } else {
                AlertDialog.Builder(this).setTitle("Applications")
                    .setMessage(linuxScanSummary.ifBlank {
                        "No applications are currently visible. Turn Android apps or Linux apps on in Settings → Applications."
                    })
                    .setPositiveButton("Refresh") { _, _ -> refreshLinuxApps(force = true) }
                    .setNeutralButton("Settings") { _, _ -> showAppearance() }
                    .setNegativeButton("Close", null).show()
            }
            return
        }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(25, 29, 39), 18)
        }
        root.addView(label(if (linuxApps.any { it.distro == "kali" }) "KALI LINUX  ·  APPLICATIONS" else "Applications", 20, Color.WHITE, true).apply { setPadding(dp(4), dp(4), dp(4), dp(8)) })
        val searchBox = EditText(this).apply {
            hint = "Search applications…"
            isSingleLine = true
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            background = rounded(Color.rgb(43, 48, 61), 10)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(searchBox, LinearLayout.LayoutParams(-1, dp(46)))
        var selectedSource = if (linuxApps.isNotEmpty() || linuxScanRunning) "Linux" else "Android"
        var visibleLimit = 80
        val sourceBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(sourceBar, LinearLayout.LayoutParams(-1, dp(44)))
        var categories = (listOf("All") + entries.filter { it.source == selectedSource }.map { it.category }.distinct().sorted()).toMutableList()
        var selectedCategory = "All"
        val categoryBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val categoryScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(categoryBar)
        }
        root.addView(categoryScroll, LinearLayout.LayoutParams(-1, dp(48)))
        val appList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val appScroll = ScrollView(this).apply { addView(appList); isFillViewport = true }
        root.addView(appScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        fun renderApps() {
            // Always rebuild the drawer model from the current catalogue. The Linux
            // scan may finish after the drawer was created, and a captured snapshot
            // can otherwise leave the Linux tab showing a count but no rows.
            entries = applicationMenuEntries()
            val currentCategories = listOf("All") + entries
                .filter { it.source.equals(selectedSource, ignoreCase = true) }
                .map { it.category }.distinct().sorted()
            if (selectedCategory !in currentCategories) selectedCategory = "All"
            categories = currentCategories.toMutableList()
            sourceBar.removeAllViews()
            listOf("Android", "Linux").forEach { source ->
                val sourceButton = Button(this).apply {
                    text = if (source == "Android") "Android apps (${apps.size})" else "Linux apps (${linuxApps.size})"
                    isAllCaps = false; textSize = 11f; setTextColor(Color.WHITE)
                    background = rounded(if (selectedSource == source) themeColors()[1] else Color.rgb(45,51,66), 9)
                    setOnClickListener {
                        selectedSource = source
                        visibleLimit = 80
                        categories = (listOf("All") + entries.filter { it.source == selectedSource }.map { it.category }.distinct().sorted()).toMutableList()
                        selectedCategory = "All"
                        renderApps()
                    }
                }
                sourceBar.addView(sourceButton, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(3),dp(2),dp(3),dp(2)) })
            }
            categoryBar.removeAllViews()
            categories.forEach { category ->
                val chip = Button(this).apply {
                    text = category
                    isAllCaps = false
                    textSize = 10f
                    setTextColor(Color.WHITE)
                    background = rounded(if (selectedCategory == category) themeColors()[1] else Color.rgb(45, 51, 66), 9)
                    setOnClickListener { selectedCategory = category; visibleLimit = 80; renderApps() }
                }
                categoryBar.addView(chip, LinearLayout.LayoutParams(-2, dp(38)).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) })
            }
            appList.removeAllViews()
            val term = searchBox.text.toString().trim().lowercase(Locale.ROOT)
            val filtered = entries.filter { it.source.equals(selectedSource, ignoreCase = true) &&
                (selectedCategory == "All" || it.category == selectedCategory) &&
                (term.isEmpty() || it.name.lowercase(Locale.ROOT).contains(term) ||
                    it.category.lowercase(Locale.ROOT).contains(term) ||
                    (it.linuxApp?.distro?.lowercase(Locale.ROOT)?.contains(term) == true)) }
            if (filtered.isEmpty()) appList.addView(label(if (linuxScanRunning && selectedSource == "Linux") "Scanning installed Linux applications…" else "No launchable applications found", 12, muted).apply { setPadding(dp(12), dp(18), dp(12), dp(18)) })
            filtered.take(visibleLimit).forEach { entry ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(Color.rgb(38, 44, 57), 10)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
                if (entry.androidApp != null) {
                    val icon = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        try { setImageDrawable(entry.androidApp.loadIcon(packageManager)) } catch (_: Exception) {}
                        contentDescription = entry.name
                    }
                    row.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)))
                } else {
                    val linuxIcon = entry.linuxApp?.iconBitmap
                    if (linuxIcon != null) {
                        row.addView(ImageView(this).apply {
                            setImageBitmap(linuxIcon)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = entry.name
                        }, LinearLayout.LayoutParams(dp(42), dp(42)))
                    } else {
                        row.addView(label("🐧", 24, Color.WHITE, true).apply { gravity = Gravity.CENTER },
                            LinearLayout.LayoutParams(dp(42), dp(42)))
                    }
                }
                val textColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, dp(4), 0) }
                textColumn.addView(label(entry.name, 12, Color.WHITE, true))
                textColumn.addView(label(entry.linuxApp?.let { "${entry.category}  ·  Linux · ${it.distro}" } ?: "${entry.category}  ·  ${entry.source}", 9, muted))
                row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
                row.setOnClickListener {
                    dialog.dismiss()
                    entry.androidApp?.let { launchApp(it) }
                    entry.linuxApp?.let { launchLinuxApp(it) }
                }
                row.setOnLongClickListener {
                    val clip = ClipData.newPlainText("mt-desktop-app", entry.key)
                    row.startDragAndDrop(clip, View.DragShadowBuilder(row), entry.key, 0)
                    true
                }
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(Button(this).apply {
                    text = "＋"
                    contentDescription = "Add ${entry.name} to desktop"
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = rounded(themeColors()[1], 8)
                    setOnClickListener { addShortcut(entry) }
                }, LinearLayout.LayoutParams(dp(38), dp(40)).apply { rightMargin = dp(3) })
                actions.addView(Button(this).apply {
                    text = "⌖"
                    contentDescription = "Pin ${entry.name} to bottom bar"
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = rounded(Color.rgb(55, 95, 82), 8)
                    setOnClickListener { pinDock(entry) }
                }, LinearLayout.LayoutParams(dp(38), dp(40)))
                row.addView(actions)
                appList.addView(row, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(5) })
            }
            if (filtered.size > visibleLimit) {
                appList.addView(Button(this).apply {
                    text = "Load more (${visibleLimit} of ${filtered.size})"
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = rounded(themeColors()[1], 9)
                    setOnClickListener {
                        visibleLimit = (visibleLimit + 80).coerceAtMost(filtered.size)
                        renderApps()
                    }
                }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
            }
        }
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { visibleLimit = 80; renderApps() }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderApps()
        root.addView(Button(this).apply {
            text = "Close"; isAllCaps = false
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, dp(42)))
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * .94f).toInt(),
            (resources.displayMetrics.heightPixels * .86f).toInt())
        if (linuxScanRunning || linuxApps.isEmpty()) {
            applicationDrawerRefresh = {
                entries = applicationMenuEntries()
                if (linuxApps.isNotEmpty()) selectedSource = "Linux"
                categories = (listOf("All") + entries.filter { it.source == selectedSource }.map { it.category }.distinct().sorted()).toMutableList()
                selectedCategory = "All"
                renderApps()
            }
            if (!linuxScanRunning && linuxApps.isEmpty()) refreshLinuxApps(force = true)
        }
    }

    private fun showDesktopCustomizer() {
        val options = arrayOf("Show desktop icon labels", "Show Android apps", "Show Linux apps",
            "Show clock in top panel", "Show workspace button", "Show settings button",
            "Show Apps in dock", "Show Files in dock", "Show Tools in dock", "Show Workspaces in dock")
        val keys = arrayOf("desktop_icon_labels", "show_android_apps", "show_linux_apps",
            "show_top_clock", "show_workspace_button", "show_top_settings",
            "dock_apps", "dock_files", "dock_tools", "dock_workspaces")
        val defaults = BooleanArray(options.size) { true }
        val checked = BooleanArray(options.size) { i -> prefs.getBoolean(keys[i], defaults[i]) }
        AlertDialog.Builder(this).setTitle("Customize desktop")
            .setMultiChoiceItems(options, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNeutralButton("More options") { _, _ -> showDesktopAdvancedOptions() }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply") { _, _ ->
                val edit = prefs.edit()
                keys.forEachIndexed { i, key -> edit.putBoolean(key, checked[i]) }
                edit.apply()
                buildDesktop()
            }.show()
    }

    private fun showDesktopAdvancedOptions() {
        val options = arrayOf("Change desktop icon size", "Rename desktop", "Change wallpaper",
            "Restore removed shortcuts", "Reset desktop layout")
        AlertDialog.Builder(this).setTitle("Advanced desktop options").setItems(options) { _, which ->
            when (which) {
                0 -> {
                    val sizes = arrayOf("Small", "Medium", "Large", "Extra large")
                    val values = intArrayOf(32, 42, 52, 62)
                    val current = prefs.getInt("desktop_icon_size", 42)
                    val selected = values.indices.minByOrNull { kotlin.math.abs(values[it] - current) } ?: 1
                    AlertDialog.Builder(this).setTitle("Desktop icon size").setSingleChoiceItems(sizes, selected) { dialog, index ->
                        prefs.edit().putInt("desktop_icon_size", values[index]).apply()
                        dialog.dismiss(); buildDesktop()
                    }.setNegativeButton("Cancel", null).show()
                }
                1 -> {
                    val input = EditText(this).apply {
                        setSingleLine(true)
                        setText(prefs.getString("desktop_profile_name", "Desktop"))
                        hint = "Desktop name"
                    }
                    AlertDialog.Builder(this).setTitle("Rename desktop").setView(input)
                        .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                            val name = input.text.toString().trim().take(28)
                            if (name.isNotEmpty()) prefs.edit().putString("desktop_profile_name", name).apply()
                            buildDesktop()
                        }.show()
                }
                2 -> chooseWorkspaceWallpaper()
                3 -> {
                    prefs.edit().remove(workspacePrefKey("hidden_desktop_shortcuts")).apply()
                    buildDesktop()
                }
                4 -> {
                    val edit = prefs.edit().remove("hidden_desktop_shortcuts")
                    listOf("dock_terminal", "dock_files", "dock_tools", "dock_workspaces", "dock_customize",
                        "show_android_apps", "show_linux_apps", "desktop_icon_labels",
                        "show_top_clock", "show_workspace_button", "show_top_settings").forEach { edit.putBoolean(it, true) }
                    edit.putInt("desktop_icon_size", 42).apply()
                    buildDesktop()
                }
            }
        }.show()
    }

    /** Four persistent desktop spaces; Android continues to own launched app tasks. */
    private fun showWorkspaceSwitcher() {
        val names = (1..4).map { index ->
            val name = prefs.getString("workspace_${index}_name", "Workspace $index") ?: "Workspace $index"
            if (index == activeWorkspace) "✓  $name  ·  Active" else name
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Switch desktop workspace").setItems(names) { _, which ->
            activeWorkspace = which + 1
            wallpaperName = prefs.getString(workspacePrefKey("wallpaper"), prefs.getString("wallpaper", "Aurora")) ?: "Aurora"
            prefs.edit().putInt("active_workspace", activeWorkspace).apply()
            buildDesktop()
            Toast.makeText(this, (prefs.getString(workspacePrefKey("name"), "Workspace $activeWorkspace") ?: "Workspace $activeWorkspace") + " selected", Toast.LENGTH_SHORT).show()
        }.setNeutralButton("Rename") { _, _ -> renameWorkspace() }
            .setPositiveButton("Wallpaper") { _, _ -> chooseWorkspaceWallpaper() }.show()
    }

    private fun renameWorkspace() {
        val choices = (1..4).map { index -> prefs.getString("workspace_${index}_name", "Workspace $index") ?: "Workspace $index" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Rename which workspace?").setItems(choices) { _, which ->
            val index = which + 1
            val input = EditText(this).apply { setText(prefs.getString("workspace_${index}_name", "Workspace $index")) }
            AlertDialog.Builder(this).setTitle("Workspace name").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                    val name = input.text.toString().trim().take(32)
                    if (name.isNotEmpty()) { prefs.edit().putString("workspace_${index}_name", name).apply(); if (index == activeWorkspace) buildDesktop() }
                }.show()
        }.show()
    }

    private fun chooseWorkspaceWallpaper() {
        showWallpaperPicker()
    }
    private fun showWallpaperPicker(onSelected: (() -> Unit)? = null) {
        val choices = listOf(
            "Mountain Lake" to "mountain_lake.jpg",
            "Forest" to "forest.jpg",
            "Mountain Peaks" to "mountain_peaks.jpg",
            "Tropical Beach" to "tropical_beach.jpg",
            "Open Landscape" to "open_landscape.jpg"
        )
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(24, 28, 38), 18)
        }
        root.addView(label("Choose a wallpaper", 19, Color.WHITE, true).apply {
            setPadding(dp(4), dp(4), dp(4), dp(10))
        })
        root.addView(label("Tap an image to apply it to your desktop.", 10, muted).apply {
            setPadding(dp(4), 0, dp(4), dp(8))
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        choices.forEach { (name, asset) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.rgb(40, 46, 60), 12)
                setPadding(dp(7), dp(7), dp(7), dp(7))
            }
            val preview = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "$name wallpaper preview"
                try {
                    val options = BitmapFactory.Options().apply { inSampleSize = 3 }
                    assets.open("wallpapers/$asset").use { stream ->
                        setImageBitmap(BitmapFactory.decodeStream(stream, null, options))
                    }
                } catch (_: Exception) { setBackgroundColor(Color.DKGRAY) }
            }
            card.addView(preview, LinearLayout.LayoutParams(-1, dp(118)))
            card.addView(label(if (wallpaperName == name) "✓  $name  ·  Current" else name,
                12, Color.WHITE, true).apply { setPadding(dp(5), dp(7), dp(5), dp(4)) })
            card.setOnClickListener {
                wallpaperName = name
                prefs.edit().putString("wallpaper", name)
                    .putString(workspacePrefKey("wallpaper"), name)
                    .remove(workspacePrefKey("wallpaper_uri"))
                    .remove("wallpaper_uri").apply()
                buildDesktop()
                dialog.dismiss()
                onSelected?.invoke()
                toast("$name wallpaper applied")
            }
            list.addView(card, LinearLayout.LayoutParams(-1, dp(158)).apply { bottomMargin = dp(9) })
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "Choose image from phone"; isAllCaps = false
            setOnClickListener {
                dialog.dismiss()
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(pick, wallpaperRequest)
            }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(Button(this).apply { text = "Close"; isAllCaps = false; setOnClickListener { dialog.dismiss() } },
            LinearLayout.LayoutParams(-1, dp(40)))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * .92f).toInt(),
            (resources.displayMetrics.heightPixels * .86f).toInt())
    }

    @Suppress("DEPRECATION")
    private fun loadApps() {
        val flags = android.content.pm.PackageManager.MATCH_ALL
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val discovered = packageManager.queryIntentActivities(query, flags).toMutableList()
        val represented = discovered.mapNotNull { it.activityInfo?.packageName }.toMutableSet()

        // Some OEM launcher activities are omitted from the launcher query. Include
        // only packages that Android can resolve to a real launch activity; never
        // synthesize a menu row that merely opens the package's App Info page.
        val installed = try { packageManager.getInstalledApplications(flags) } catch (_: Exception) { emptyList() }
        installed.forEach { appInfo ->
            val pkg = appInfo.packageName ?: return@forEach
            if (pkg == packageName || represented.contains(pkg) || !appInfo.enabled) return@forEach
            val launchIntent = try { packageManager.getLaunchIntentForPackage(pkg) } catch (_: Exception) { null }
                ?: return@forEach
            val resolved = try { packageManager.resolveActivity(launchIntent, flags) } catch (_: Exception) { null }
                ?: return@forEach
            if (resolved.activityInfo == null || !resolved.activityInfo.enabled) return@forEach
            discovered.add(resolved)
            represented.add(pkg)
        }
        apps = discovered
            .filter {
                val info = it.activityInfo
                info != null && info.packageName != packageName && info.enabled &&
                    !info.name.isNullOrBlank() &&
                    packageManager.getLaunchIntentForPackage(info.packageName) != null
            }
            .distinctBy { it.activityInfo?.packageName + "/" + it.activityInfo?.name }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase(Locale.getDefault()) }
        buildDesktop()
    }

    private fun renderApps() {
        // Rebuild the unified desktop grid so a refresh never drops Linux shortcuts.
        if (::appGrid.isInitialized) buildDesktop()
    }

    private fun launchApp(info: ResolveInfo) {
        val pkg = info.activityInfo?.packageName ?: return
        val launchIntent = try { packageManager.getLaunchIntentForPackage(pkg) } catch (_: Exception) { null }
        if (launchIntent == null) {
            toast("This installed package has no launchable activity. Opening its app details.")
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }
            catch (_: Exception) { toast("Android does not expose a launch activity for $pkg") }
            return
        }
        val component = launchIntent.component?.flattenToString()
            ?: packageManager.resolveActivity(launchIntent, android.content.pm.PackageManager.MATCH_ALL)
                ?.activityInfo?.let { "${it.packageName}/${it.name}" }
        if (component.isNullOrBlank()) {
            try { startActivity(launchIntent) } catch (_: Exception) { toast("Unable to launch $pkg") }
            return
        }
        val orientation = prefs.getString("orientation", "landscape") ?: "landscape"
        RootWindowBridge(this).launchFreeformComponent(component, orientation) {
            try { startActivity(launchIntent) } catch (_: Exception) { toast("Unable to launch $pkg") }
        }
    }

    private fun openInternalWindow(activityClass: Class<out Activity>) {
        // Give each tool its own task so Files, Tools and Terminal can remain open together.
        val intent = Intent(this, activityClass).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val component = "$packageName/${activityClass.name}"
        val orientation = prefs.getString("orientation", "landscape") ?: "landscape"
        RootWindowBridge(this).launchFreeformComponent(component, orientation) {
            try { startActivity(intent) } catch (_: Exception) { toast("Could not open ${activityClass.simpleName}") }
        }
    }

    private fun openTerminalWindow() {
        openInternalWindow(DistroCatalogActivity::class.java)
    }

    private fun focusSearch() {
        if (!::search.isInitialized) return
        search.requestFocus()
        search.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun showQuickSettings() {
        val names = arrayOf("Enable Linux-style app windows", "System settings", "Wi-Fi", "Bluetooth", "Display", "Notifications")
        AlertDialog.Builder(this).setTitle("MT desktop controls").setItems(names) { _, which ->
            if (which == 0) {
                enableLinuxWindows()
                return@setItems
            }
            val action = when (which) {
                2 -> Settings.ACTION_WIFI_SETTINGS
                3 -> Settings.ACTION_BLUETOOTH_SETTINGS
                4 -> Settings.ACTION_DISPLAY_SETTINGS
                5 -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                else -> Settings.ACTION_SETTINGS
            }
            try { startActivity(Intent(action)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }.show()
    }

    private fun showFirstRunSetupIfNeeded() {
        if (prefs.getBoolean("setup_seen", false)) return
        desktop.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            AlertDialog.Builder(this)
                .setTitle("Set up MT-Desk desktop")
                .setMessage(
                    "MT-Desk does not need ordinary Android runtime permissions for its current features. " +
                    "To enable Linux-style floating app windows, it needs your approval for root access in Magisk. " +
                    "Android/Samsung still controls each app's actual window frame and may restrict freeform mode."
                )
                .setPositiveButton("Enable desktop windows") { _, _ ->
                    prefs.edit().putBoolean("setup_seen", true).apply()
                    enableLinuxWindows()
                }
                .setNegativeButton("Not now") { _, _ ->
                    prefs.edit().putBoolean("setup_seen", true).apply()
                }
                .setOnCancelListener { prefs.edit().putBoolean("setup_seen", true).apply() }
                .show()
        }, 450)
    }

    private fun enableLinuxWindows() {
        Thread {
            val result = RootWindowBridge(this).runRoot(
                "settings put global enable_freeform_support 1 && " +
                "settings put global force_resizable_activities 1"
            )
            runOnUiThread {
                val success = result.contains("exit=0")
                AlertDialog.Builder(this)
                    .setTitle(if (success) "Desktop window mode enabled" else "Root access required")
                    .setMessage(
                        if (success) "Android accepted the freeform/resizable window settings. " +
                            "Open apps from MT-Desk to try floating windows. Samsung firmware may still restrict some apps."
                        else "Approve MT-Desk in the Magisk prompt, then try again.\n\n$result"
                    )
                    .setPositiveButton("OK", null)
                    .show()
                updateRootStatus()
            }
        }.start()
    }

    private fun showAppearance() {
        val dialog = MTManagedDialog(this, requireNotNull(mtWindowManager), "mt.settings", "MT Settings")
        val cyberAccent = Color.rgb(65, 232, 166)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(9, 17, 25), Color.rgb(16, 28, 39), Color.rgb(10, 16, 25))
            ).apply { cornerRadius = dp(18).toFloat(); setStroke(dp(1), Color.argb(150, 65, 232, 166)) }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.rgb(13, 37, 42), 10)
            setPadding(dp(10), dp(5), dp(8), dp(5))
        }
        val titleText = label("MT-DESK  //  CONTROL CENTER", 15, cyberAccent, true).apply {
            typeface = Typeface.create(prefs.getString("ui_font_family", "sans-serif"), Typeface.BOLD)
        }
        heading.addView(titleText,LinearLayout.LayoutParams(0,dp(40),1f))
        var minimized = false
        var maximized = false
        var savedWidth = (resources.displayMetrics.widthPixels*.78f).toInt()
        var savedHeight = (resources.displayMetrics.heightPixels*.72f).toInt()
        var dragStartX=0f; var dragStartY=0f; var dragWindowX=0; var dragWindowY=0
        val minimizeButton = label("—",19,Color.WHITE,true)
        val maximizeButton = label("□",18,Color.WHITE,true)
        val closeButton = label("✕",18,Color.WHITE,true)
        listOf(minimizeButton,maximizeButton,closeButton).forEach { it.gravity=Gravity.CENTER; it.setPadding(dp(9),dp(5),dp(9),dp(5)); heading.addView(it) }
        closeButton.setOnClickListener { dialog.dismiss() }
        lateinit var body: LinearLayout
        lateinit var footer: Button
        val restoreSettings = {
            if (minimized) {
                minimized = false
                body.visibility = View.VISIBLE
                footer.visibility = View.VISIBLE
                root.getChildAt(1).visibility = View.VISIBLE
                dialog.window?.setLayout(savedWidth,savedHeight)
                titleText.text = "MT-Desk Settings"
            }
        }
        minimizeButton.setOnClickListener {
            if (!minimized) {
                savedWidth = dialog.window?.attributes?.width?.takeIf { it > 0 } ?: savedWidth
                savedHeight = dialog.window?.attributes?.height?.takeIf { it > 0 } ?: savedHeight
                minimized = true
                body.visibility = View.GONE
                footer.visibility = View.GONE
                root.getChildAt(1).visibility = View.GONE
                dialog.window?.setLayout(dp(260),dp(58))
                titleText.text = "MT-Desk Settings  ·  minimized"
            } else restoreSettings()
        }
        maximizeButton.setOnClickListener {
            restoreSettings()
            if (!maximized) {
                savedWidth = dialog.window?.attributes?.width?.takeIf { it > 0 } ?: savedWidth
                savedHeight = dialog.window?.attributes?.height?.takeIf { it > 0 } ?: savedHeight
                dialog.window?.setLayout(-1,-1)
                maximized = true
                maximizeButton.text = "❐"
            } else {
                dialog.window?.setLayout(savedWidth,savedHeight)
                maximized = false
                maximizeButton.text = "□"
            }
        }
        heading.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> { dragStartX=event.rawX; dragStartY=event.rawY; dragWindowX=dialog.window?.attributes?.x ?: 0; dragWindowY=dialog.window?.attributes?.y ?: 0; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val w=dialog.window ?: return@setOnTouchListener true
                    val a=w.attributes
                    a.gravity=Gravity.TOP or Gravity.START
                    a.x=(dragWindowX+event.rawX-dragStartX).toInt().coerceAtLeast(0)
                    a.y=(dragWindowY+event.rawY-dragStartY).toInt().coerceAtLeast(0)
                    w.attributes=a
                    true
                }
                else -> true
            }
        }
        titleText.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> { dragStartX=event.rawX; dragStartY=event.rawY; dragWindowX=dialog.window?.attributes?.x ?: 0; dragWindowY=dialog.window?.attributes?.y ?: 0; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val w=dialog.window ?: return@setOnTouchListener true
                    val a=w.attributes; a.gravity=Gravity.TOP or Gravity.START
                    a.x=(dragWindowX+event.rawX-dragStartX).toInt().coerceAtLeast(0)
                    a.y=(dragWindowY+event.rawY-dragStartY).toInt().coerceAtLeast(0)
                    w.attributes=a; true
                }
                android.view.MotionEvent.ACTION_UP -> { if (minimized) restoreSettings(); true }
                else -> true
            }
        }
        root.addView(heading)
        root.addView(label("Desktop configuration",10,muted).apply { setPadding(0,dp(4),0,dp(10)) })
        body=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        val nav=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; background=rounded(Color.rgb(36,38,49),12); setPadding(dp(4),dp(4),dp(4),dp(4)) }
        val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(10),0,dp(5),dp(12)) }
        val scroll=ScrollView(this).apply {
            isFillViewport = true
            isSmoothScrollingEnabled = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToPadding = false
            addView(panel, android.view.ViewGroup.LayoutParams(-1, -2))
        }
        val navScroll = ScrollView(this).apply {
            isFillViewport = true
            isSmoothScrollingEnabled = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            addView(nav, android.view.ViewGroup.LayoutParams(-1, -2))
        }
        body.addView(navScroll,LinearLayout.LayoutParams(dp(108),-1))
        body.addView(scroll,LinearLayout.LayoutParams(0,-1,1f))
        root.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        fun page(title:String,desc:String) {
            panel.removeAllViews()
            panel.addView(label("▸  $title", 17, cyberAccent, true).apply { typeface = Typeface.create(prefs.getString("ui_font_family", "sans-serif"), Typeface.BOLD) })
            panel.addView(label(desc, 10, Color.rgb(157, 183, 190)).apply { setPadding(0, dp(4), 0, dp(12)) })
        }
        fun item(title:String,desc:String="",click:()->Unit) {
            val v=LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.rgb(17, 31, 39)); cornerRadius = dp(9).toFloat()
                    setStroke(dp(1), Color.argb(65, 65, 232, 166))
                }
                setPadding(dp(10), dp(9), dp(10), dp(9))
                setOnClickListener { click() }
            }
            v.addView(label(title, 12, Color.WHITE, true).apply { typeface = Typeface.create(prefs.getString("ui_font_family", "sans-serif"), Typeface.BOLD) })
            if(desc.isNotBlank()) v.addView(label(desc,9,muted).apply { setPadding(0,dp(3),0,0) })
            panel.addView(v,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(7) })
        }
        fun navItem(name:String,open:()->Unit) {
            nav.addView(label("›  $name", 10, cyberAccent, true).apply {
                typeface = Typeface.create(prefs.getString("ui_font_family", "sans-serif"), Typeface.BOLD)
                setPadding(dp(7), dp(11), dp(3), dp(11))
                setOnClickListener { open() }
            })
        }
        navItem("Desktop Layout") {
            page("Desktop Layout", "Customize shortcuts, desktop panels, visibility and layout")
            item("Customize desktop", "Choose which app types and controls appear on the desktop") {
                showDesktopCustomizer()
            }
            item("Advanced desktop options", "Icon sizing, wallpaper, workspace name and shortcut recovery") {
                showDesktopAdvancedOptions()
            }
            item("Refresh Linux application list", "Rescan installed distributions for .desktop launchers") {
                refreshLinuxApps()
            }
        }
        navItem("Appearance") {
            page("Appearance","Themes, wallpaper, accent colours and translucent surfaces")
            item("Custom accent colour", "Current: ${prefs.getString("custom_accent", "Theme default") ?: "Theme default"} · changes highlighted desktop controls") {
                val names = arrayOf("Theme default", "Sky blue", "Violet", "Mint", "Coral", "Amber", "Pink", "White")
                val values = arrayOf("", "#7DAAFF", "#B69CFF", "#66D9B5", "#FF8A75", "#FFBF5F", "#F08CCB", "#FFFFFF")
                val current = prefs.getString("custom_accent", "") ?: ""
                val selected = values.indexOf(current).coerceAtLeast(0)
                AlertDialog.Builder(this).setTitle("Choose accent colour")
                    .setSingleChoiceItems(names, selected) { d, i ->
                        prefs.edit().putString("custom_accent", values[i]).apply()
                        window.statusBarColor = themeColors()[0]
                        window.navigationBarColor = themeColors()[0]
                        buildDesktop(); d.dismiss(); toast("Accent colour updated")
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Top panel transparency", "Current: ${prefs.getInt("panel_opacity", 82)}% · lower values reveal more wallpaper") {
                val values = intArrayOf(20, 30, 40, 50, 60, 70, 82, 90, 100)
                AlertDialog.Builder(this).setTitle("Top panel opacity")
                    .setSingleChoiceItems(values.map { "$it%" }.toTypedArray(), values.indexOf(prefs.getInt("panel_opacity", 82)).coerceAtLeast(0)) { d, i ->
                        prefs.edit().putInt("panel_opacity", values[i]).apply(); buildDesktop(); d.dismiss()
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Dock transparency", "Current: ${prefs.getInt("dock_surface_opacity", 88)}% · independent from the top panel") {
                val values = intArrayOf(20, 30, 40, 50, 60, 70, 80, 88, 100)
                AlertDialog.Builder(this).setTitle("Dock opacity")
                    .setSingleChoiceItems(values.map { "$it%" }.toTypedArray(), values.indexOf(prefs.getInt("dock_surface_opacity", 88)).coerceAtLeast(0)) { d, i ->
                        prefs.edit().putInt("dock_surface_opacity", values[i]).apply(); buildDesktop(); d.dismiss()
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Desktop theme", "Current: ${prefs.getString("desktop_theme", "Midnight") ?: "Midnight"} · 12 built-in colour styles") {
                showThemePicker { dialog.dismiss() }
            }
            item("Interface font", "Current: ${prefs.getString("ui_font_label", "Modern Sans") ?: "Modern Sans"} · applies to MT-Desk labels and settings") {
                val fontNames = arrayOf("System Default", "Modern Sans", "Roboto Medium", "Serif", "Monospace", "Rounded")
                val fontFamilies = arrayOf("default", "sans-serif", "sans-serif-medium", "serif", "monospace", "sans-serif-rounded")
                val current = prefs.getString("ui_font_family", "sans-serif") ?: "sans-serif"
                val selected = fontFamilies.indexOf(current).coerceAtLeast(0)
                AlertDialog.Builder(this).setTitle("Choose interface font")
                    .setSingleChoiceItems(fontNames, selected) { choice, index ->
                        prefs.edit().putString("ui_font_family", fontFamilies[index])
                            .putString("ui_font_label", fontNames[index]).apply()
                        choice.dismiss()
                        dialog.dismiss()
                        buildDesktop()
                        showAppearance()
                        toast("Interface font changed to " + fontNames[index])
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Choose built-in wallpaper", "Browse large image previews before applying a wallpaper") {
                showWallpaperPicker { dialog.dismiss() }
            }
            item("Choose from phone storage","Select an image from internal storage or SD card") {
                val pick=Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="image/*"; addCategory(Intent.CATEGORY_OPENABLE); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) }
                startActivityForResult(pick,wallpaperRequest)
            }
        }
        navItem("Linux Distributions") {
            page("Linux Distributions", "Install and manage Linux root filesystems and GNOME Terminal packages")
            item("Open distribution catalogue", "Download, install and manage supported ARM64 Linux distributions") {
                startActivity(Intent(this, DistroCatalogActivity::class.java))
            }
            item("Linux display method", "Current: " + if (prefs.getString(LinuxDisplayHostActivity.KEY_BACKEND, LinuxDisplayHostActivity.BACKEND_WAYLAND) == LinuxDisplayHostActivity.BACKEND_WAYLAND) "Wayland + Xwayland" else "X11 fallback") {
                val modes = arrayOf("Wayland + Xwayland (recommended)", "X11 fallback")
                val selected = if (prefs.getString(LinuxDisplayHostActivity.KEY_BACKEND, LinuxDisplayHostActivity.BACKEND_WAYLAND) == LinuxDisplayHostActivity.BACKEND_WAYLAND) 0 else 1
                AlertDialog.Builder(this).setTitle("Linux display method")
                    .setSingleChoiceItems(modes, selected) { choice, index ->
                        prefs.edit()
                            .putString(LinuxDisplayHostActivity.KEY_BACKEND, if (index == 0) LinuxDisplayHostActivity.BACKEND_WAYLAND else LinuxDisplayHostActivity.BACKEND_X11)
                            .putBoolean("linux_display_backend_explicit", true)
                            .apply()
                        choice.dismiss()
                        toast("Display method saved. It applies to the next Linux window.")
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Linux window size", "Choose the initial size of Linux application windows") {
                val sizes = arrayOf("Compact (75%)", "Large (88%)", "Nearly full screen (96%)")
                AlertDialog.Builder(this).setTitle("Linux window size")
                    .setSingleChoiceItems(sizes, prefs.getInt("linux_window_size", 1)) { choice, index ->
                        prefs.edit().putInt("linux_window_size", index).apply()
                        choice.dismiss()
                        toast("Linux window size saved")
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Refresh Linux application list", "Discover installed GUI and command-line applications") {
                refreshLinuxApps(force = true)
                toast("Linux application scan started")
            }
        }
        navItem("Input & Pointer") {
            page("Input & Pointer","Professional mouse pointer controls across the entire screen")
            item("Direct touch","Use the phone screen directly; hide the virtual pointer and trackpad") {
                prefs.edit().putString("input_mode","direct").apply()
                stopService(Intent(this, PointerOverlayService::class.java))
                toast("Direct touch enabled")
            }
            item("Full-screen mouse mode","Touch anywhere to move the desktop arrow pointer. Tap to click, double-tap to double-click, hold for right-click and use two fingers to scroll.") {
                prefs.edit().putString("input_mode","trackpad").apply()
                if (!Settings.canDrawOverlays(this)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
                } else {
                    startService(Intent(this, PointerOverlayService::class.java))
                    if (!MTGNOMEAccessibilityService.isConnected()) {
                        AlertDialog.Builder(this).setTitle("Enable MT-Desk Pointer")
                            .setMessage("Android must enable MT-Desk Pointer in Accessibility settings before pointer clicks and gestures can be sent to other apps.")
                            .setPositiveButton("Open Accessibility settings") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            .setNegativeButton("Later", null).show()
                    } else toast("Full-screen mouse enabled — touch anywhere to control the pointer")
                }
            }
            item("Overlay permission","Allow the dock or pointer to appear above other apps") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName"))) }
            item("Enable MT-Desk Pointer","Turn on MT-Desk Pointer under Installed services in Android Accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        navItem("App Bar") {
            page("App Bar","Control the desktop dock and its floating toggle")
            item("Show app bar","Display the dock above the desktop and other apps") {
                prefs.edit().putBoolean("dock_visible", true).apply()
                if (Settings.canDrawOverlays(this)) startService(Intent(this, DesktopDockService::class.java).setAction("com.mt.gnome.DOCK_SHOW"))
                else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            item("Hide app bar","Hide the dock but keep the floating toggle button") {
                startService(Intent(this, DesktopDockService::class.java).setAction("com.mt.gnome.DOCK_HIDE"))
            }
            item("Toggle app bar","Switch between visible and hidden dock states") {
                if (Settings.canDrawOverlays(this)) startService(Intent(this, DesktopDockService::class.java).setAction("com.mt.gnome.DOCK_TOGGLE"))
                else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            item("Show floating app-bar button","Keep the small show/hide control above other apps") {
                if (Settings.canDrawOverlays(this)) startService(Intent(this, DesktopDockService::class.java).setAction("com.mt.gnome.DOCK_TOGGLE_BUTTON_SHOW"))
                else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            item("Hide floating app-bar button","Remove the small control; the app bar can still be restored from Settings") {
                startService(Intent(this, DesktopDockService::class.java).setAction("com.mt.gnome.DOCK_TOGGLE_BUTTON_HIDE"))
            }
            item("Overlay permission","Allow the small dock toggle to remain above other apps") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            item("App bar width","Current: ${prefs.getInt("dock_width",66)} dp") {
                val widths=intArrayOf(52,60,66,76,88,100)
                AlertDialog.Builder(this).setTitle("App bar width").setSingleChoiceItems(widths.map { "$it dp" }.toTypedArray(), widths.indexOf(prefs.getInt("dock_width",66)).coerceAtLeast(0)) { d,i ->
                    prefs.edit().putInt("dock_width",widths[i]).apply()
                    d.dismiss()
                    if (Settings.canDrawOverlays(this)) {
                        stopService(Intent(this, DesktopDockService::class.java))
                        startService(Intent(this, DesktopDockService::class.java))
                    }
                    toast("App bar width saved")
                }.setNegativeButton("Cancel",null).show()
            }
            item("App bar opacity","Current: ${prefs.getInt("dock_opacity",96)}%") {
                val values=intArrayOf(35,50,65,75,85,96,100)
                AlertDialog.Builder(this).setTitle("App bar opacity").setSingleChoiceItems(values.map { "$it%" }.toTypedArray(), values.indexOf(prefs.getInt("dock_opacity",96)).coerceAtLeast(0)) { d,i ->
                    prefs.edit().putInt("dock_opacity",values[i]).apply()
                    d.dismiss()
                    if (Settings.canDrawOverlays(this)) {
                        stopService(Intent(this, DesktopDockService::class.java))
                        startService(Intent(this, DesktopDockService::class.java))
                    }
                    toast("App bar opacity saved")
                }.setNegativeButton("Cancel",null).show()
            }
            item("Desktop utilities","Open system monitor, file access, workspaces and quick settings") {
                openInternalWindow(DesktopToolsActivity::class.java)
            }
        }
        navItem("Permissions") {
            page("Permissions","Grant Android permissions MT-Desk needs. Android shows each approval screen; the app cannot grant restricted permissions silently.")
            item("Notification permission","Allow MT-Desk to post desktop notifications") {
                if (Build.VERSION.SDK_INT >= 33) {
                    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7301)
                    else toast("Notification permission is already granted")
                } else toast("No runtime notification permission is required on this Android version")
            }
            item("Display over other apps","Allow the floating app bar and pointer overlay") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            item("Accessibility service","Enable MT-Desk Pointer for pointer clicks and gestures") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            item("Usage access","Allow optional app-usage insights through Android's special access screen") {
                try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
            item("Modify system settings","Allow supported desktop controls to change permitted system settings") {
                try { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }
            item("Allow background downloads","Open Android's battery-optimisation exemption screen so long Linux downloads are less likely to be paused") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                    catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                } else toast("Battery optimisation exemption is not needed on this Android version")
            }
            item("App permissions","Review MT-Desk permissions and special access") { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }
        navItem("Windows") {
            page("Windows","Floating app window behaviour")
            item("Enable freeform windows","Uses Magisk root; firmware may restrict some apps") { dialog.dismiss(); enableLinuxWindows() }
            item("Display over other apps","Manage Android overlay access") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName"))) }
        }
        navItem("Terminal") {
            page("Terminal","Terminal appearance and behaviour")
            item("Default distribution",prefs.getString("active_distro","Select when opening") ?: "Select when opening") { toast("Choose the active distribution in DISTROS") }
        }
        navItem("Linux Display") {
            val backend = prefs.getString("linux_display_backend", "wayland") ?: "wayland"
            page("Linux Display method", "Choose the graphics protocol used by Linux applications. Wayland runs through Weston with Xwayland compatibility; X11 fallback launches applications directly on the Android-hosted X11 display.")
            item(if (backend == "wayland") "●  Wayland — SELECTED" else "○  Wayland",
                "Preferred modern display method. Supports native Wayland applications and legacy X11 applications through Xwayland.") {
                prefs.edit()
                    .putString("linux_display_backend", "wayland")
                    .putBoolean("linux_display_backend_explicit", true)
                    .apply()
                toast("Wayland selected. Close existing Linux windows and open an app again to apply.")
                dialog.dismiss()
                showAppearance()
            }
            item(if (backend == "x11") "●  X11 fallback — SELECTED" else "○  X11 fallback",
                "Compatibility mode. Bypasses Weston and opens Linux applications directly through the Android X11 display.") {
                prefs.edit()
                    .putString("linux_display_backend", "x11")
                    .putBoolean("linux_display_backend_explicit", true)
                    .apply()
                toast("X11 fallback selected. Close existing Linux windows and open an app again to apply.")
                dialog.dismiss()
                showAppearance()
            }
        }
        navItem("Display") {
            page("Display","Screen configuration, desktop density and layout")
            item("Desktop grid columns", "Current: ${prefs.getInt("desktop_columns", if (resources.configuration.screenWidthDp >= 700) 6 else 4)} columns · choose how tightly app shortcuts are arranged") {
                val values = intArrayOf(3, 4, 5, 6, 7, 8)
                val current = prefs.getInt("desktop_columns", if (resources.configuration.screenWidthDp >= 700) 6 else 4)
                AlertDialog.Builder(this).setTitle("Desktop grid density")
                    .setSingleChoiceItems(values.map { "$it columns" }.toTypedArray(), values.indexOf(current).coerceAtLeast(0)) { d, i ->
                        prefs.edit().putInt("desktop_columns", values[i]).apply(); buildDesktop(); d.dismiss()
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Orientation",prefs.getString("orientation","landscape") ?: "landscape") { showOrientationSettings() }
            item("Desktop icon size","Current: ${prefs.getInt("desktop_icon_size",34)} dp · changes app icons on the desktop") {
                val sizes = intArrayOf(28, 34, 40, 48, 56)
                val current = sizes.indexOf(prefs.getInt("desktop_icon_size",34)).coerceAtLeast(0)
                AlertDialog.Builder(this).setTitle("Desktop icon size")
                    .setSingleChoiceItems(sizes.map { "$it dp" }.toTypedArray(), current) { d, i ->
                        prefs.edit().putInt("desktop_icon_size", sizes[i]).apply()
                        d.dismiss(); buildDesktop(); toast("Desktop icon size updated")
                    }.setNegativeButton("Cancel", null).show()
            }
            item("Desktop icon labels",if (prefs.getBoolean("desktop_icon_labels",true)) "Labels are visible" else "Labels are hidden") {
                val visible = !prefs.getBoolean("desktop_icon_labels",true)
                prefs.edit().putBoolean("desktop_icon_labels",visible).apply()
                buildDesktop(); toast(if (visible) "Desktop labels shown" else "Desktop labels hidden")
            }
            item("Logical resolution","Android display size; physical panel is unchanged") { showResolutionSettings() }
        }
        navItem("Applications") {
            fun renderVisibility() {
                page("Application visibility","Choose which app ecosystems appear on the desktop and in the Applications menu. Both are enabled by default.")
                item(if (prefs.getBoolean("show_android_apps", true)) "●  Android apps — SHOW" else "○  Android apps — HIDE",
                    "Show or hide installed Android app shortcuts. This does not uninstall or disable apps.") {
                    toggleAppVisibility("show_android_apps")
                    renderVisibility()
                }
                item(if (prefs.getBoolean("show_linux_apps", true)) "●  Linux apps — SHOW" else "○  Linux apps — HIDE",
                    "Show or hide installed Linux desktop applications. This does not uninstall Linux packages.") {
                    toggleAppVisibility("show_linux_apps")
                    renderVisibility()
                }
                item("Show both app types", "Restore the complete desktop app view") {
                    prefs.edit().putBoolean("show_android_apps", true).putBoolean("show_linux_apps", true).apply()
                    buildDesktop()
                    renderVisibility()
                    toast("Android and Linux apps shown")
                }
            }
            renderVisibility()
        }
        navItem("Lock screen") {
            page("Lock screen", "Protect the MT-Desk desktop with a password, PIN or pattern. This is an app lock; Android device security remains separate.")
            item("Configure desktop lock", "Choose Password, PIN, Pattern or None. Credentials are stored as salted hashes.") {
                startActivity(Intent(this, LockSecurityActivity::class.java))
            }
            item("Lock now", "Immediately require your configured credential") {
                if (prefs.getBoolean(LockSecurityActivity.KEY_ENABLED, false)) {
                    prefs.edit().putBoolean(LockSecurityActivity.KEY_SESSION_UNLOCKED, false).apply()
                    startActivity(Intent(this, LockSecurityActivity::class.java).putExtra(LockSecurityActivity.EXTRA_LOCKED, true))
                } else toast("Configure a password, PIN or pattern first")
            }
        }
        navItem("System & Security") {
            page("System & Security","Root access, Android permissions and optional command-line utilities")
            item("Root access","Authorize or verify Magisk integration") { enableLinuxWindows() }
            item("Lock after screen turns off", "Wait before requiring the desktop PIN, password or pattern again") {
                val values = intArrayOf(0, 5, 10, 15, 30, 60, 120, 300)
                val names = arrayOf("Immediately", "5 seconds", "10 seconds", "15 seconds", "30 seconds", "1 minute", "2 minutes", "5 minutes")
                val current = prefs.getInt(KEY_SCREEN_OFF_LOCK_DELAY, 5)
                val selected = values.indexOf(current).coerceAtLeast(1)
                AlertDialog.Builder(this).setTitle("Lock delay after screen off")
                    .setSingleChoiceItems(names, selected) { d, which ->
                        prefs.edit().putInt(KEY_SCREEN_OFF_LOCK_DELAY, values[which]).apply()
                        d.dismiss(); toast("Screen-off lock delay updated")
                    }.setNegativeButton("Cancel", null).show()
            }
            item("BusyBox prerequisite","Check whether the BusyBox binary provided by your Magisk module is available to MT-Desk. BusyBox is needed for the supported root-assisted distribution utility workflow; it does not replace the private mount namespace or make unsafe commands safe.") { checkBusyBox() }
            item("Notification permission","Allow MT-Desk to show installation and desktop notifications") {
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 8112)
                else toast("Notification permission is already granted")
            }
            item("Display over other apps","Grant special access for the floating app bar and pointer") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            item("Accessibility service","Enable MT-Desk Pointer under Installed services") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            item("Android app permissions","Review and grant available runtime permissions") { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            item("Battery optimisation","Allow MT-Desk to keep long-running Linux downloads and package installation active while the screen is off") {
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
                    if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                        catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    } else toast("MT-Desk is already exempt from battery optimisation")
                }
            }
            item("System settings","Open Android settings") { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
        navItem("About") { page("About MT-Desk","MT-OS desktop shell"); item("Version","0.5.0-alpha") {}; item("Developer","Tinotenda Enock Mapfumo") {}; item("Device","${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}") {} }
        page("Appearance","Wallpaper, themes, accent colours, windows, dock and desktop behaviour.  //  CUSTOMIZATION")
        footer = Button(this).apply { text="Close settings"; isAllCaps=false; setOnClickListener { dialog.dismiss() } }
        root.addView(footer,LinearLayout.LayoutParams(-1,dp(42)).apply { topMargin=dp(10) })
        val grip = label("◢",16,Color.LTGRAY,true).apply { gravity=Gravity.END; setPadding(dp(10),dp(4),dp(4),dp(2)) }
        root.addView(grip,LinearLayout.LayoutParams(-1,dp(24)))
        var resizeX=0f; var resizeY=0f; var resizeW=0; var resizeH=0
        grip.setOnTouchListener { _, event ->
            when(event.action) {
                android.view.MotionEvent.ACTION_DOWN -> { resizeX=event.rawX; resizeY=event.rawY; resizeW=dialog.window?.attributes?.width ?: savedWidth; resizeH=dialog.window?.attributes?.height ?: savedHeight; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val w=dialog.window ?: return@setOnTouchListener true
                    val maxW=resources.displayMetrics.widthPixels; val maxH=resources.displayMetrics.heightPixels
                    w.setLayout((resizeW+event.rawX-resizeX).toInt().coerceIn(dp(280),maxW),(resizeH+event.rawY-resizeY).toInt().coerceIn(dp(220),maxH))
                    true
                }
                else -> true
            }
        }
        dialog.setContentView(root); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(savedWidth,savedHeight)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.attributes=dialog.window?.attributes?.apply { gravity=Gravity.CENTER; dimAmount=.42f }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    // Lightweight offline theme palette: dock, controls and accent colours only.
    private fun themeColors(theme: String = prefs.getString("desktop_theme", "Midnight") ?: "Midnight"): IntArray {
        val colors = when (theme) {
        "Nord" -> intArrayOf(Color.rgb(46,52,64), Color.rgb(136,192,208), Color.rgb(59,66,82), Color.rgb(236,239,244))
        "Dracula" -> intArrayOf(Color.rgb(40,42,54), Color.rgb(189,147,249), Color.rgb(68,71,90), Color.rgb(248,248,242))
        "Solarized" -> intArrayOf(Color.rgb(0,43,54), Color.rgb(38,139,210), Color.rgb(7,54,66), Color.rgb(238,232,213))
        "Ocean" -> intArrayOf(Color.rgb(5,32,55), Color.rgb(54,190,220), Color.rgb(9,57,83), Color.rgb(225,245,255))
        "Forest" -> intArrayOf(Color.rgb(23,43,35), Color.rgb(132,194,139), Color.rgb(38,69,51), Color.rgb(235,247,235))
        "Sunset" -> intArrayOf(Color.rgb(54,30,42), Color.rgb(255,145,110), Color.rgb(83,42,55), Color.rgb(255,237,226))
        "Rose Pine" -> intArrayOf(Color.rgb(35,33,54), Color.rgb(235,188,186), Color.rgb(57,53,78), Color.rgb(246,237,237))
        "Cyberpunk" -> intArrayOf(Color.rgb(25,18,43), Color.rgb(0,245,212), Color.rgb(53,26,73), Color.rgb(255,226,250))
        "Amber" -> intArrayOf(Color.rgb(43,34,22), Color.rgb(255,190,75), Color.rgb(74,54,30), Color.rgb(255,244,220))
        "Paper" -> intArrayOf(Color.rgb(226,222,211), Color.rgb(44,83,100), Color.rgb(242,239,230), Color.rgb(35,42,48))
        "Light" -> intArrayOf(Color.rgb(235,239,246), Color.rgb(44,91,160), Color.rgb(250,251,255), Color.rgb(34,43,58))
        else -> intArrayOf(Color.rgb(20,22,29), Color.rgb(125,170,255), Color.rgb(45,49,64), Color.rgb(235,239,250))
        }
        val customAccent = prefs.getString("custom_accent", "")
        if (!customAccent.isNullOrBlank()) {
            try { colors[1] = Color.parseColor(customAccent) } catch (_: IllegalArgumentException) { }
        }
        return colors
    }

    private fun showThemePicker(onApplied: () -> Unit = {}) {
        val themes = arrayOf("Midnight", "Nord", "Dracula", "Solarized", "Ocean", "Forest", "Sunset", "Rose Pine", "Cyberpunk", "Amber", "Paper", "Light")
        val current = prefs.getString("desktop_theme", "Midnight") ?: "Midnight"
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        fun applyTheme(name: String, dialog: AlertDialog) {
            prefs.edit().putString("desktop_theme", name).apply()
            window.statusBarColor = themeColors()[0]
            window.navigationBarColor = themeColors()[0]
            buildDesktop()
            renderApps()
            dialog.dismiss()
            onApplied()
            toast("$name theme applied")
        }
        lateinit var dialog: AlertDialog
        themes.forEach { name ->
            val colors = themeColors(name)
            val selected = name == current
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = rounded(if (selected) colors[2] else Color.rgb(37, 40, 50), 12)
                isClickable = true
                isFocusable = true
            }
            val preview = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(colors[0], 8)
                setPadding(dp(5), dp(5), dp(5), dp(5))
            }
            preview.addView(View(this).apply {
                setBackgroundColor(colors[3])
            }, LinearLayout.LayoutParams(-1, dp(5)))
            val previewBody = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            previewBody.addView(View(this).apply { setBackgroundColor(colors[1]) }, LinearLayout.LayoutParams(dp(13), dp(13)))
            previewBody.addView(View(this).apply { setBackgroundColor(colors[2]) }, LinearLayout.LayoutParams(0, dp(13), 1f).apply { leftMargin = dp(5) })
            preview.addView(previewBody, LinearLayout.LayoutParams(-1, dp(24)))
            preview.addView(View(this).apply { setBackgroundColor(colors[1]) }, LinearLayout.LayoutParams(-1, dp(4)))
            row.addView(preview, LinearLayout.LayoutParams(dp(88), dp(48)))
            val textColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            textColumn.addView(label(name, 13, Color.WHITE, true))
            textColumn.addView(label(if (selected) "Currently selected" else "Preview this colour palette", 10, muted))
            row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label(if (selected) "✓" else "›", 19, colors[1], true))
            row.setOnClickListener { applyTheme(name, dialog) }
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Choose desktop theme")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()
        dialog.show()
    }

    private fun showWallpaperPicker() {
        val wallpapers = arrayOf("Mountain Lake", "Forest", "Mountain Peaks", "Tropical Beach", "Open Landscape")
        val selected = wallpapers.indexOf(wallpaperName).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Choose desktop wallpaper")
            .setSingleChoiceItems(wallpapers, selected) { dialog, which ->
                wallpaperName = wallpapers[which]
                prefs.edit()
                    .putString("wallpaper", wallpaperName)
                    .putString("theme", wallpaperName)
                    .apply()
                buildDesktop()
                renderApps()
                dialog.dismiss()
                toast("$wallpaperName wallpaper applied")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showOrientationSettings() {
        val choices = arrayOf("Landscape (default)", "Follow device setting", "Portrait")
        val current = prefs.getString("orientation", "landscape") ?: "landscape"
        val selected = when (current) { "system" -> 1; "portrait" -> 2; else -> 0 }
        AlertDialog.Builder(this).setTitle("Display orientation")
            .setSingleChoiceItems(choices, selected) { dialog, which ->
                val value = when (which) { 1 -> "system"; 2 -> "portrait"; else -> "landscape" }
                prefs.edit().putString("orientation", value).apply()
                applyOrientationPreference()
                dialog.dismiss()
                toast(choices[which] + " selected")
            }.setNegativeButton("Cancel", null).show()
    }

    @Suppress("DEPRECATION")
    private fun currentDisplaySize(): Point {
        val size = Point()
        windowManager.defaultDisplay.getRealSize(size)
        return size
    }

    private fun showResolutionSettings() {
        val size = currentDisplaySize()
        val landscape = size.x >= size.y
        val width = maxOf(size.x, size.y)
        val height = minOf(size.x, size.y)
        val presets = listOf(
            "Native / reset (${width} × ${height})" to null,
            "90% (${width * 9 / 10} × ${height * 9 / 10})" to Pair(width * 9 / 10, height * 9 / 10),
            "80% (${width * 4 / 5} × ${height * 4 / 5})" to Pair(width * 4 / 5, height * 4 / 5),
            "75% (${width * 3 / 4} × ${height * 3 / 4})" to Pair(width * 3 / 4, height * 3 / 4),
            "67% (${width * 2 / 3} × ${height * 2 / 3})" to Pair(width * 2 / 3, height * 2 / 3)
        )
        AlertDialog.Builder(this).setTitle("Display resolution")
            .setMessage("Changes Android's logical display size for the whole device. Root approval is required. The physical LCD resolution cannot be changed.")
            .setItems(presets.map { it.first }.toTypedArray()) { _, which ->
                val chosen = presets[which].second
                val command = if (chosen == null) "wm size reset" else {
                    val w = if (landscape) chosen.first else chosen.second
                    val h = if (landscape) chosen.second else chosen.first
                    "wm size ${w}x${h}"
                }
                Thread {
                    val result = RootWindowBridge(this).runRoot(command)
                    runOnUiThread {
                        if (result.contains("exit=0")) {
                            toast(if (chosen == null) "Native display size restored" else "Logical resolution applied")
                            desktop.postDelayed({ updateResolution(); buildDesktop(); renderApps() }, 500)
                        } else {
                            AlertDialog.Builder(this).setTitle("Could not change resolution")
                                .setMessage("Allow root access to MT-Desk in Magisk and retry.\n\n$result")
                                .setPositiveButton("OK", null).show()
                        }
                    }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun applyOrientationPreference() {
        // MT-Desk is designed as a landscape-first desktop. Keep the launcher
        // and Android window manager rotation aligned for its child tools too.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        Thread {
            val command = "settings put system accelerometer_rotation 0 && settings put system user_rotation 1"
            RootWindowBridge(this).runRoot(command)
        }.apply { isDaemon = true; name = "MT-Desk-Orientation"; start() }
    }

    private fun toggleAppVisibility(key: String) {
        val enabled = !prefs.getBoolean(key, true)
        prefs.edit().putBoolean(key, enabled).apply()
        buildDesktop()
        toast(if (key == "show_android_apps") {
            if (enabled) "Android apps shown" else "Android apps hidden"
        } else {
            if (enabled) "Linux apps shown" else "Linux apps hidden"
        })
    }

    private fun checkBusyBox() {
        Thread {
            val dollar = 36.toChar()
            val command = "B=" + dollar + "(command -v busybox 2>/dev/null); " +
                "if [ -z \"" + dollar + "B\" ]; then for C in /system/xbin/busybox /system/bin/busybox /data/adb/modules/*/system/xbin/busybox /data/adb/modules/*/system/bin/busybox; do [ -x \"" + dollar + "C\" ] && B=\"" + dollar + "C\" && break; done; fi; " +
                "if [ -n \"" + dollar + "B\" ]; then echo \"Found: " + dollar + "B\"; " +
                "\"" + dollar + "B\" | head -n 1; \"" + dollar + "B\" true && echo 'BusyBox execution: OK'; " +
                "else echo 'BusyBox was not found in the root shell PATH.'; fi"
            val result = RootWindowBridge(this).runRoot(command)
            runOnUiThread {
                AlertDialog.Builder(this).setTitle("Magisk BusyBox check")
                    .setMessage(result.take(2400) + "\n\nBusyBox supplies common shell utilities. MT-Desk keeps Linux app launches in a private mount namespace with a separate devpts instance; BusyBox is not a security boundary and does not remove the need for isolation.")
                    .setPositiveButton("OK", null).show()
            }
        }.apply { isDaemon = true; name = "MT-Desk-BusyBoxCheck"; start() }
    }

    private fun updateRootStatus() {
        Thread {
            val output = RootWindowBridge(this).runRoot("id")
            runOnUiThread {
                if (::rootStatus.isInitialized) {
                    val ok = output.contains("uid=0")
                    rootStatus.text = if (ok) "●  ROOT ACCESS AVAILABLE" else "○  ROOT ACCESS NOT AUTHORISED"
                    rootStatus.setTextColor(if (ok) Color.rgb(117, 224, 184) else muted)
                }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun updateResolution() {
        if (!::resolution.isInitialized) return
        val size = Point()
        windowManager.defaultDisplay.getRealSize(size)
        resolution.text = "${size.x} × ${size.y}  ⚙"
        resolution.contentDescription = "Current logical resolution. Tap to change."
        resolution.setOnClickListener { showResolutionSettings() }
    }

    private fun updateClock() { if (::clock.isInitialized) clock.text = now() }
    private fun now() = SimpleDateFormat("EEE  d MMM  •  HH:mm", Locale.getDefault()).format(Date())

    private fun addDockIconButton(dock: LinearLayout, caption: String, icon: android.graphics.drawable.Drawable?, fallbackGlyph: String = "🐧", action: () -> Unit) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(5))
            setOnClickListener { action() }
            isClickable = true
            background = rounded(themeColors()[2], 12)
            contentDescription = caption
        }
        if (icon != null) {
            item.addView(ImageView(this).apply {
                setImageDrawable(icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
        } else {
            item.addView(label(fallbackGlyph, 22, themeColors()[1], true).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
        }
        item.addView(label(caption, 8, themeColors()[3], true).apply { gravity = Gravity.CENTER })
        val lp = LinearLayout.LayoutParams(dp(66), -1).apply { setMargins(dp(2), 0, dp(2), 0) }
        dock.addView(item, lp)
    }

    private fun addDockButton(dock: LinearLayout, glyph: String, caption: String, action: () -> Unit) {
        val horizontal = dock.orientation == LinearLayout.HORIZONTAL
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(5))
            setOnClickListener { action() }
            isClickable = true
            background = rounded(themeColors()[2], 12)
            contentDescription = caption
        }
        item.addView(label(glyph, 22, themeColors()[1], true).apply { gravity = Gravity.CENTER })
        item.addView(label(caption, 8, themeColors()[3], true).apply { gravity = Gravity.CENTER })
        val lp = if (horizontal) LinearLayout.LayoutParams(dp(66), -1)
            else LinearLayout.LayoutParams(-1, dp(58))
        if (horizontal) lp.setMargins(dp(2), 0, dp(2), 0) else lp.bottomMargin = dp(8)
        dock.addView(item, lp)
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            val family = prefs.getString("ui_font_family", "sans-serif") ?: "sans-serif"
            typeface = Typeface.create(family, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.argb(35, 220, 220, 255))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
}

private class RootWindowBridge(private val activity: Activity) {
    fun launchFreeformLinuxDisplay(
        distro: String,
        desktopId: String,
        label: String,
        exec: String,
        terminal: Boolean,
        fallback: () -> Unit
    ) {
        Thread {
            val orientation = "settings put global enable_freeform_support 1 && settings put global force_resizable_activities 1"
            val component = "${activity.packageName}/com.mt.gnome.LinuxDisplayHostActivity"
            val command = orientation +
                " && am start --windowingMode 5 -n " + shellQuote(component) +
                " --es " + shellQuote(LinuxDisplayHostActivity.EXTRA_DISTRO) + " " + shellQuote(distro) +
                " --es " + shellQuote(LinuxDisplayHostActivity.EXTRA_DESKTOP_ID) + " " + shellQuote(desktopId) +
                " --es " + shellQuote(LinuxDisplayHostActivity.EXTRA_APP_LABEL) + " " + shellQuote(label) +
                " --es " + shellQuote(LinuxDisplayHostActivity.EXTRA_DESKTOP_EXEC) + " " + shellQuote(exec) +
                " --ez " + shellQuote(LinuxDisplayHostActivity.EXTRA_DESKTOP_TERMINAL) + " " + if (terminal) "true" else "false"
            val result = runRoot(command)
            val launched = result.contains("Starting:") && !result.contains("Error:") &&
                !result.contains("Exception") && result.contains("exit=0")
            activity.runOnUiThread {
                if (!launched) {
                    Toast.makeText(activity, "Freeform Linux window unavailable; opening normally", Toast.LENGTH_LONG).show()
                    fallback()
                }
            }
        }.apply { isDaemon = true; name = "MT-Desk-LinuxFreeform"; start() }
    }


    fun launchFreeformComponent(component: String, orientation: String, fallback: () -> Unit) {
        Thread {
            val rotationCommand = when (orientation) {
                "portrait" -> "settings put system accelerometer_rotation 0 && settings put system user_rotation 0"
                "system" -> "settings put system accelerometer_rotation 1"
                else -> "settings put system accelerometer_rotation 0 && settings put system user_rotation 1"
            }
            val command = "settings put global enable_freeform_support 1 && " +
                "settings put global force_resizable_activities 1 && " +
                rotationCommand + " && am start --windowingMode 5 -n " + shellQuote(component)
            val result = runRoot(command)
            val launched = result.contains("Starting:") && !result.contains("Error:") &&
                !result.contains("Exception") && result.contains("exit=0")
            activity.runOnUiThread {
                if (launched) {
                    Toast.makeText(activity, "Opened in a desktop window", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(activity, "Freeform was blocked; opening normally", Toast.LENGTH_LONG).show()
                    fallback()
                }
            }
        }.apply { isDaemon = true; name = "MT-Desk-FreeformLaunch"; start() }
    }

    fun runRoot(command: String): String = try {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
        val output = process.inputStream.bufferedReader().readText()
        val errors = process.errorStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        output + "\n" + errors + "\nexit=" + exitCode
    } catch (error: Exception) { error.toString() }

    private fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
}
