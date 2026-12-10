package com.mt.os.x11

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.termux.x11.CmdEntryPoint
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Hosts the bundled X server in a process separate from LorieView. */
class X11ServerService : Service() {
    private lateinit var serverThread: HandlerThread
    private lateinit var serverHandler: Handler
    private val stateLock = Any()
    private var startLatch: CountDownLatch? = null
    @Volatile private var started = false
    @Volatile private var startSucceeded = false
    private val cmdEntryPoint = CmdEntryPoint()

    private val binder = object : IX11Service.Stub() {
        override fun startServer(): Boolean = ensureServerStarted()
        override fun getXConnection(): ParcelFileDescriptor? =
            if (ensureServerStarted()) cmdEntryPoint.xConnection else null
        override fun getLogcatOutput(): ParcelFileDescriptor? =
            if (ensureServerStarted()) cmdEntryPoint.logcatOutput else null
    }

    override fun onCreate() {
        super.onCreate()
        serverThread = HandlerThread("X11Server").apply { start() }
        serverHandler = Handler(serverThread.looper)
        Log.i(TAG, "X11 service created in pid=${android.os.Process.myPid()}")
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        serverThread.quitSafely()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun ensureServerStarted(): Boolean {
        if (started) return startSucceeded
        val latch: CountDownLatch
        synchronized(stateLock) {
            if (started) return startSucceeded
            latch = startLatch ?: CountDownLatch(1).also { created ->
                startLatch = created
                serverHandler.post {
                    val success = try {
                        if (!CmdEntryPoint.isNativeLoaded()) {
                            throw IllegalStateException(
                                "libXlorie could not be loaded: ${CmdEntryPoint.getNativeLoadError()}"
                            )
                        }
                        configureEnvironment()
                        Log.i(TAG, "Starting native X server in pid=${android.os.Process.myPid()}")
                        // Keep the bundled Termux:X11 server's proven startup flags.
                        val accepted = cmdEntryPoint.start(arrayOf(":0", "-nolock", "-legacy-drawing", "-nocursor", "-ac"))
                        if (!accepted) {
                            throw IllegalStateException("libXlorie rejected the X server startup request")
                        }
                        val socket = File(filesDir, "tmp/.X11-unix/X0")
                        val deadline = android.os.SystemClock.elapsedRealtime() + 12_000L
                        while (!isUnixSocket(socket) && android.os.SystemClock.elapsedRealtime() < deadline) {
                            Thread.sleep(100)
                        }
                        if (!isUnixSocket(socket)) {
                            throw IllegalStateException(
                                "X server returned success but did not create a valid Unix socket: ${socket.absolutePath}"
                            )
                        }
                        // Linux GUI clients run as Magisk root in a private mount namespace.
                        // Make the host socket path traversable before bind-mounting it into
                        // the distro rootfs.
                        Os.chmod(File(filesDir, "tmp").absolutePath, 0x1c0)
                        Os.chmod(File(filesDir, "tmp/.X11-unix").absolutePath, 0x1ff)
                        check(isUnixSocket(socket)) { "X11 socket disappeared or changed type during permission setup" }
                        Log.i(TAG, "X11 socket is ready for the Linux mount bridge: " + socket.absolutePath)
                        true
                    } catch (error: Throwable) {
                        Log.e(TAG, "Native X server failed to start", error)
                        false
                    }
                    startSucceeded = success
                    started = true
                    created.countDown()
                    Log.i(TAG, "Native X server start result=$startSucceeded")
                }
            }
        }
        return try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                Log.e(TAG, "Timed out waiting for native X server startup")
                false
            } else {
                startSucceeded && isUnixSocket(File(filesDir, "tmp/.X11-unix/X0"))
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun copyAssetTree(assetPath: String, destination: File) {
        val children = assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            assets.open(assetPath).use { input ->
                destination.parentFile?.mkdirs()
                destination.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        destination.mkdirs()
        children.forEach { child -> copyAssetTree("$assetPath/$child", File(destination, child)) }
    }

    private fun ensureBundledXkb() {
        val destination = File(filesDir, "xkb-bundle/usr/share/X11/xkb")
        if (File(destination, "rules/evdev").isFile &&
            File(destination, "keycodes/evdev").isFile &&
            File(destination, "symbols/us").isFile) return
        copyAssetTree("xkb-bundle/usr/share/X11/xkb", destination)
    }

    private fun configureEnvironment() {
        ensureBundledXkb()
        val appTmpDir = File(filesDir, "tmp").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Could not create X11 TMPDIR: $absolutePath")
            if (!isDirectory) throw IllegalStateException("X11 TMPDIR is not a directory: $absolutePath")
        }
        val socketDir = File(appTmpDir, ".X11-unix").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Could not create X11 socket directory: $absolutePath")
            if (!isDirectory) throw IllegalStateException("X11 socket path is not a directory: $absolutePath")
        }
        Os.chmod(appTmpDir.absolutePath, 0x1c0)
        Os.chmod(socketDir.absolutePath, 0x1ff)
        Os.setenv("TMPDIR", appTmpDir.absolutePath, true)
        Os.setenv("XDG_RUNTIME_DIR", appTmpDir.absolutePath, true)
        Os.setenv("PREFIX", File(filesDir, "usr").absolutePath, true)
        Os.setenv("HOME", filesDir.absolutePath, true)

        // Xlorie reports JNI thread creation before Xorg initialization completes.
        // Xorg exits immediately when XKB_CONFIG_ROOT is absent or incomplete.
        // Prefer installed distro data, then legacy rootfs, then the APK-bundled copy.
        val xkbCandidates = listOf(
            File(filesDir, "rootfs/usr/share/X11/xkb"),
            File("/data/local/mt-os/distros/debian/usr/share/X11/xkb"),
            File("/data/local/mt-os/distros/ubuntu/usr/share/X11/xkb"),
            File("/data/local/mt-os/distros/alpine/usr/share/X11/xkb"),
            File(filesDir, "xkb-bundle/usr/share/X11/xkb")
        )
        val xkbRoot = xkbCandidates.firstOrNull { candidate ->
            File(candidate, "rules/evdev").isFile &&
                File(candidate, "keycodes/evdev").isFile &&
                File(candidate, "symbols/us").isFile
        } ?: throw IllegalStateException(
            "XKB keyboard data is missing. Checked: " + xkbCandidates.joinToString()
        )
        Os.setenv("XKB_CONFIG_ROOT", xkbRoot.absolutePath, true)
        Os.setenv("TERMUX_X11_DEBUG", "1", true)
        Log.i(TAG, "Using XKB_CONFIG_ROOT=" + xkbRoot.absolutePath)

        val staleSocket = File(socketDir, "X0")
        val staleLock = File(appTmpDir, ".X0-lock")
        listOf(staleSocket, staleLock).forEach { stale ->
            if (stale.exists() && !stale.delete()) {
                throw IllegalStateException("Could not remove stale X11 entry: ${stale.absolutePath}")
            }
        }
    }

    /** Validate the kernel file type; a regular file named X0 is never a display socket. */
    private fun isUnixSocket(file: File): Boolean = try {
        if (!file.exists()) false
        else {
            val mode = Os.lstat(file.absolutePath).st_mode
            (mode and OsConstants.S_IFMT) == OsConstants.S_IFSOCK
        }
    } catch (error: Throwable) {
        Log.w(TAG, "Could not validate X11 socket ${file.absolutePath}", error)
        false
    }

    private companion object {
        const val TAG = "MT-OS.X11Service"
    }
}
