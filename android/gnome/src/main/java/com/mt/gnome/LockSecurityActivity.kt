package com.mt.gnome

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Local MT-GNOME launcher lock. Credentials are salted and hashed; plaintext is never persisted.
 * This is an app/launcher lock, not an Android device lock or a replacement for system encryption.
 */
class LockSecurityActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("mt_gnome", MODE_PRIVATE) }
    private val blue = Color.rgb(89, 151, 255)
    private var selectedMode = "pin"
    private var pattern = StringBuilder()
    private lateinit var status: TextView
    private lateinit var credential: EditText
    private lateinit var patternLabel: TextView
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val locked = intent.getBooleanExtra(EXTRA_LOCKED, false)
        if (locked) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE or android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            }
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
            try { stopService(android.content.Intent(this, DesktopDockService::class.java)) } catch (_: Exception) {}
            try { stopService(android.content.Intent(this, PointerOverlayService::class.java)) } catch (_: Exception) {}
            enterDeviceOwnerLockTaskIfAvailable()
        }
        selectedMode = prefs.getString(KEY_MODE, "pin") ?: "pin"
        buildUi(locked)
    }

    private fun buildUi(locked: Boolean) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(Color.rgb(17, 21, 31))
        }
        root.addView(TextView(this).apply {
            text = if (locked) "MT-GNOME is locked" else "Desktop security"
            textSize = 25f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = if (locked) "Enter your $selectedMode to continue" else
                "Choose how MT-GNOME protects access to your desktop."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
        })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        root.addView(content, LinearLayout.LayoutParams(-1, -2))
        status = TextView(this).apply {
            setTextColor(Color.rgb(255, 150, 130))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(status)
        if (locked) showUnlockForm() else showSettings()
        val pageScroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isSmoothScrollingEnabled = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(root, android.view.ViewGroup.LayoutParams(-1, -2))
        }
        setContentView(pageScroll)
    }

    private fun showSettings() {
        content.removeAllViews()
        val modes = listOf("none" to "None — no lock", "password" to "Password",
            "pin" to "PIN", "pattern" to "Pattern")
        modes.forEach { (mode, title) ->
            content.addView(actionButton(if (selectedMode == mode) "✓  $title" else title) {
                if (mode == "none") {
                    prefs.edit().putBoolean(KEY_ENABLED, false).putString(KEY_MODE, "none")
                        .remove(KEY_HASH).remove(KEY_SALT).apply()
                    Toast.makeText(this, "Desktop lock disabled", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    selectedMode = mode
                    showCredentialSetup()
                }
            }, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(8) })
        }
        content.addView(actionButton("Close") { finish() },
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(10) })
    }

    private fun showCredentialSetup() {
        content.removeAllViews()
        content.addView(TextView(this).apply {
            text = "Set a new " + selectedMode
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        })
        if (selectedMode == "pattern") {
            pattern.clear()
            patternLabel = TextView(this).apply {
                text = "Draw a pattern connecting at least four dots"
                setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
            }
            content.addView(patternLabel)
            content.addView(PatternInputView(this) { value ->
                pattern.clear(); pattern.append(value)
                patternLabel.text = "Pattern: " + "● ".repeat(pattern.length)
            }, LinearLayout.LayoutParams(dp(236), dp(236)))
            content.addView(actionButton("Clear pattern") {
                pattern.clear()
                patternLabel.text = "Draw a pattern connecting at least four dots"
            })

        } else {
            credential = EditText(this).apply {
                setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
                hint = if (selectedMode == "pin") "At least 4 digits" else "Enter password"
                inputType = if (selectedMode == "pin")
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            content.addView(credential, LinearLayout.LayoutParams(-1, dp(52)))
        }
        content.addView(actionButton("Save lock") {
            val value = if (selectedMode == "pattern") pattern.toString() else credential.text.toString()
            if (selectedMode == "pin" && (value.length < 4 || !value.all { it.isDigit() })) {
                status.text = "PIN must contain at least 4 digits."
            } else if (value.length < 4) {
                status.text = if (selectedMode == "pattern") "Connect at least four dots." else "Use at least 4 characters."
            } else {
                saveCredential(value)
                prefs.edit().putString(KEY_MODE, selectedMode).putBoolean(KEY_ENABLED, true)
                    .putBoolean(KEY_SESSION_UNLOCKED, true).apply()
                Toast.makeText(this, selectedMode + " lock enabled", Toast.LENGTH_SHORT).show()
                finish()
            }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })
        content.addView(actionButton("Back") { showSettings() },
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
    }

    private fun showUnlockForm() {
        content.removeAllViews()
        if (selectedMode == "pattern") {
            pattern.clear()
            patternLabel = TextView(this).apply {
                text = "Draw your pattern to unlock"
                setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
            }
            content.addView(patternLabel)
            content.addView(PatternInputView(this) { value ->
                pattern.clear(); pattern.append(value)
                patternLabel.text = "Pattern: " + "● ".repeat(pattern.length)
            }, LinearLayout.LayoutParams(dp(236), dp(236)))
            content.addView(actionButton("Clear pattern") {
                pattern.clear(); patternLabel.text = "Draw your pattern to unlock"
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })

        } else {
            credential = EditText(this).apply {
                setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
                hint = if (selectedMode == "pin") "PIN" else "Password"
                inputType = if (selectedMode == "pin")
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            content.addView(credential, LinearLayout.LayoutParams(-1, dp(52)))
        }
        content.addView(actionButton("Unlock") {
            val value = if (selectedMode == "pattern") pattern.toString() else credential.text.toString()
            if (selectedMode == "pattern" && value.length < 4) {
                status.text = "Connect at least four dots."
            } else if (verifyCredential(value)) {
                prefs.edit().putBoolean(KEY_SESSION_UNLOCKED, true).apply()
                try { stopLockTask() } catch (_: Exception) {}
                setResult(RESULT_OK)
                finish()
            } else {
                status.text = "Incorrect $selectedMode. Try again."
                pattern.clear()
                if (selectedMode == "pattern") patternLabel.text = "Tap at least four dots in your pattern"
                else credential.text?.clear()
            }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })
    }

    /** A gesture-based 3x3 pattern pad. It captures touch so the parent ScrollView cannot steal strokes. */
    private inner class PatternInputView(
        context: android.content.Context,
        private val onPatternChanged: (String) -> Unit
    ) : View(context) {
        private val points = mutableListOf<Int>()
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blue; strokeWidth = dp(4).toFloat(); style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; style = Paint.Style.FILL }
        private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue; style = Paint.Style.FILL }
        private val path = Path()
        private fun center(index: Int): Pair<Float, Float> {
            val inset = width * 0.18f
            val step = (width - 2f * inset) / 2f
            return Pair(inset + (index % 3) * step, inset + (index / 3) * step)
        }
        private fun hit(x: Float, y: Float): Int? {
            val radius = width * 0.14f
            return (0..8).firstOrNull { i ->
                val (cx, cy) = center(i)
                kotlin.math.hypot((x-cx).toDouble(), (y-cy).toDouble()) <= radius
            }
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            path.reset()
            points.forEachIndexed { position, index ->
                val (x,y) = center(index)
                if (position == 0) path.moveTo(x,y) else path.lineTo(x,y)
            }
            canvas.drawPath(path, linePaint)
            for (i in 0..8) {
                val (x,y) = center(i)
                canvas.drawCircle(x,y,dp(if (points.contains(i)) 13 else 10).toFloat(),
                    if (points.contains(i)) activePaint else dotPaint)
            }
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    points.clear()
                    hit(event.x,event.y)?.let { points.add(it) }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    hit(event.x,event.y)?.let { if (!points.contains(it)) points.add(it) }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    hit(event.x,event.y)?.let { if (!points.contains(it)) points.add(it) }
                    onPatternChanged(points.joinToString("") { (it + 1).toString() })
                    invalidate()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    performClick()
                    return true
                }
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }


    /** Device-wide kiosk enforcement requires explicit Android Device Owner provisioning. */
    private fun enterDeviceOwnerLockTaskIfAvailable() {
        try {
            val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (!dpm.isDeviceOwnerApp(packageName)) return
            val admin = ComponentName(this, MTGNOMEDeviceAdminReceiver::class.java)
            dpm.setLockTaskPackages(admin, arrayOf(packageName))
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            }
            if (android.os.Build.VERSION.SDK_INT >= 23) dpm.setStatusBarDisabled(admin, true)
            startLockTask()
        } catch (error: Exception) {
            android.util.Log.e("MTDesk.Lock", "Could not enter Device Owner lock task mode", error)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (intent.getBooleanExtra(EXTRA_LOCKED, false) && hasFocus) {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        }
    }

    override fun onBackPressed() {
        if (intent.getBooleanExtra(EXTRA_LOCKED, false)) return
        super.onBackPressed()
    }

    private fun saveCredential(value: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString(KEY_SALT, salt.toHex()).putString(KEY_HASH, hash(value, salt)).apply()
    }

    private fun verifyCredential(value: String): Boolean {
        val salt = prefs.getString(KEY_SALT, null)?.hexToBytes() ?: return false
        val expected = prefs.getString(KEY_HASH, null) ?: return false
        return MessageDigest.isEqual(expected.toByteArray(), hash(value, salt).toByteArray())
    }

    private fun hash(value: String, salt: ByteArray): String {
        val spec = PBEKeySpec(value.toCharArray(), salt, 150_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded.toHex()
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes(): ByteArray? = try {
        if (length % 2 != 0) null else chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    } catch (_: Exception) { null }

    private fun actionButton(textValue: String, action: () -> Unit) = Button(this).apply {
        text = textValue; isAllCaps = false; textSize = 13f
        setTextColor(Color.WHITE)
        setBackgroundColor(blue)
        setOnClickListener { action() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_LOCKED = "locked"
        const val KEY_ENABLED = "desktop_lock_enabled"
        const val KEY_MODE = "desktop_lock_mode"
        const val KEY_HASH = "desktop_lock_hash"
        const val KEY_SALT = "desktop_lock_salt"
        const val KEY_SESSION_UNLOCKED = "desktop_lock_session_unlocked"
    }
}
