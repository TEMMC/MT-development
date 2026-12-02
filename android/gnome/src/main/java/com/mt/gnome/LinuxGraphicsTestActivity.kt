package com.mt.gnome

import android.app.Activity
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import com.termux.x11.CmdEntryPoint
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Stage 1 diagnostic: verifies the Android EGL/GLES presentation path on the
 * actual device. This is deliberately not reported as proof that a Linux
 * Wayland client has been presented.
 */
class LinuxGraphicsTestActivity : Activity(), GLSurfaceView.Renderer {
    private lateinit var report: TextView
    private val details = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(18, 24, 36))
            setPadding(20, 18, 20, 18)
        }
        report = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            text = "Checking Android graphics…"
        }
        val surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = false
            setRenderer(this@LinuxGraphicsTestActivity)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(report, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(surface, LinearLayout.LayoutParams(-1, 0, 1.2f))
        setContentView(root)
        appendDeviceReport()
    }

    private fun appendDeviceReport() {
        details.appendLine("MT-Desk · Stage 1 graphics diagnostics")
        details.appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        details.appendLine("ABI: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
        details.appendLine("Hardware: ${android.os.Build.HARDWARE}")
        details.appendLine("OpenGL ES advertised: ${getSystemProperty("ro.opengles.version")}")
        details.appendLine("GPU: ${getSystemProperty("ro.hardware.egl")} / ${getSystemProperty("ro.vendor.gpu")} ")
        details.appendLine("DRM nodes: " + listOf("/dev/dri/card0", "/dev/dri/renderD128").filter { File(it).exists() }.ifEmpty { listOf("not visible to app") }.joinToString())
        details.appendLine("Runtime libraries:")
        val libDir = File(applicationInfo.nativeLibraryDir)
        val packagedLibraries = libDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".so") }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        details.appendLine("Native library directory: ${libDir.absolutePath}")
        details.appendLine("libXlorie load: " + if (CmdEntryPoint.isNativeLoaded()) "LOADED" else "FAILED — ${CmdEntryPoint.getNativeLoadError()}")
        details.appendLine("Packaged native libraries (${packagedLibraries.size}):")
        if (packagedLibraries.isEmpty()) details.appendLine("  none visible")
        else packagedLibraries.forEach { details.appendLine("  $it") }
        details.appendLine("Wayland session: NOT TESTED by this screen")
        details.appendLine("Linux client surface: NOT TESTED by this screen")
        report.text = details.toString()
    }

    private fun getSystemProperty(name: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: "unknown"
    } catch (_: Exception) { "unavailable" }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown"
        val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown"
        val version = GLES20.glGetString(GLES20.GL_VERSION) ?: "unknown"
        runOnUiThread {
            report.text = details.toString() +
                "\nEGL/GLES test: INITIALIZED\nGL vendor: $vendor\nGL renderer: $renderer\nGL version: $version" +
                "\n\nA moving colour test below confirms Android Surface rendering. Linux compositor output is a separate test."
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val t = (System.nanoTime() / 1_000_000_000.0)
        val r = (0.18 + 0.18 * kotlin.math.sin(t)).toFloat()
        val g = (0.25 + 0.18 * kotlin.math.sin(t + 2.1)).toFloat()
        val b = (0.35 + 0.18 * kotlin.math.sin(t + 4.2)).toFloat()
        GLES20.glClearColor(r, g, b, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }
}
