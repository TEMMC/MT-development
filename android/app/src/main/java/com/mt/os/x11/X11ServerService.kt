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

    private lateinit var socketFile: File
    private lateinit var lockFile: File

    override fun onCreate() {
        super.onCreate()
        serverThread = HandlerThread("X11Server").apply { start() }
        serverHandler = Handler(serverThread.looper)
        Log.i(TAG, "X11 service created in pid=${android.os.Process.myPid()}")
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onDestroy() {
        serverThread.quitSafely()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun ensureServerStarted(): Boolean {
        if (started) return startSucceeded && isValidSocket(socketFile)
        val latch: CountDownLatch
        synchronized(stateLock) {
            if (started) return startSucceeded && isValidSocket(socketFile)
            latch = startLatch ?: CountDownLatch(1).also { created ->
                startLatch = created
                serverHandler.post {
                    val success = try {
                        configureEnvironment()
                        Log.i(TAG, "Starting native X server in pid=${android.os.Process.myPid()}")
                        val nativeStarted = cmdEntryPoint.start(
                            arrayOf(":0", "-nolock", "-legacy-drawing", "-nocursor")
                        )
                        if (!nativeStarted) {
                            Log.e(TAG, "Native X server entry point returned false")
                            false
                        } else {
                            awaitSocketReady(12_000L)
                        }
                    } catch (error: Throwable) {
                        Log.e(TAG, "Native X server failed to start", error)
                        false
                    }
                    startSucceeded = success
                    started = true
                    created.countDown()
                    Log.i(TAG, "Native X server start result=$startSucceeded; socket=${socketFile.absolutePath}")
                }
            }
        }
        return try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                Log.e(TAG, "Timed out waiting for native X server startup")
                false
            } else {
                startSucceeded && isValidSocket(socketFile)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun configureEnvironment() {
        val appTmpDir = File(filesDir, "tmp").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Could not create X11 TMPDIR: $absolutePath")
            if (!isDirectory) throw IllegalStateException("X11 TMPDIR is not a directory: $absolutePath")
        }
        val socketDir = File(appTmpDir, ".X11-unix").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Could not create X11 socket directory: $absolutePath")
            if (!isDirectory) throw IllegalStateException("X11 socket path is not a directory: $absolutePath")
        }
        Os.chmod(appTmpDir.absolutePath, 0x1C0) // 0700: private to this app UID
        Os.chmod(socketDir.absolutePath, 0x1FF) // 0777: bind-mounted guest clients can connect
        Os.setenv("TMPDIR", appTmpDir.absolutePath, true)
        Os.setenv("XDG_RUNTIME_DIR", appTmpDir.absolutePath, true)
        Os.setenv("PREFIX", File(filesDir, "usr").absolutePath, true)
        Os.setenv("HOME", filesDir.absolutePath, true)

        val xkbRoot = File(filesDir, "rootfs/usr/share/X11/xkb")
        if (xkbRoot.exists()) Os.setenv("XKB_CONFIG_ROOT", xkbRoot.absolutePath, true)

        socketFile = File(socketDir, "X0")
        lockFile = File(appTmpDir, ".X0-lock")
        // The server is newly starting in this isolated service process. Remove
        // stale filesystem entries left by a killed process; never create a fake socket.
        removeStaleEntry(socketFile)
        removeStaleEntry(lockFile)
        Log.i(TAG, "Prepared X11 paths: TMPDIR=${appTmpDir.absolutePath}, socket=${socketFile.absolutePath}")
    }

    private fun removeStaleEntry(file: File) {
        if (!file.exists()) return
        if (!file.delete()) throw IllegalStateException("Could not remove stale X11 entry: ${file.absolutePath}")
    }

    private fun isValidSocket(file: File): Boolean {
        return try {
            if (!file.exists()) return false
            val mode = Os.lstat(file.absolutePath).st_mode
            (mode and OsConstants.S_IFMT) == OsConstants.S_IFSOCK
        } catch (error: Throwable) {
            Log.w(TAG, "X11 socket validation failed for ${file.absolutePath}", error)
            false
        }
    }

    private fun awaitSocketReady(timeoutMs: Long): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (isValidSocket(socketFile)) {
                Log.i(TAG, "Validated X11 Unix socket: ${socketFile.absolutePath}")
                return true
            }
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        Log.e(TAG, "X server returned but did not create a Unix socket at ${socketFile.absolutePath}")
        return false
    }

    private companion object {
        const val TAG = "MT-OS.X11Service"
    }
}
