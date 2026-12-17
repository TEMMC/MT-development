package com.mt.gnome.window

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * In-process MT-Desk window manager. Windows are ordinary Android Views hosted
 * by one desktop surface; they are not Android Activities or system overlays.
 * Linux renderers can be attached as content Views once their renderer lifecycle
 * is moved out of LinuxDisplayHostActivity.
 */
class MTWindowManager(
    context: Context,
    private val desktop: FrameLayout
) {
    data class WindowSpec(
        val id: String,
        val title: String,
        val widthDp: Int = 560,
        val heightDp: Int = 420,
        val minWidthDp: Int = 220,
        val minHeightDp: Int = 140
    )

    inner class WindowHandle internal constructor(
        val spec: WindowSpec,
        val frame: LinearLayout,
        private val title: TextView,
        private val body: FrameLayout,
        private val task: TextView
    ) {
        var minimized: Boolean = false
            private set
        var maximized: Boolean = false
            private set
        private var restoreX = 0
        private var restoreY = 0
        private var restoreWidth = 0
        private var restoreHeight = 0

        fun setContent(view: View) {
            body.removeAllViews()
            if (view.parent is ViewGroup) (view.parent as ViewGroup).removeView(view)
            body.addView(view, FrameLayout.LayoutParams(-1, -1))
        }

        fun focus() {
            frame.bringToFront()
            taskbar.bringToFront()
            frame.isSelected = true
            task.isSelected = true
            handles.values.filter { it !== this }.forEach {
                it.frame.isSelected = false
                it.task.isSelected = false
            }
        }

        fun minimize() {
            if (minimized) return
            minimized = true
            frame.visibility = View.GONE
            task.visibility = View.VISIBLE
            task.text = spec.title
        }

        fun restore() {
            if (!minimized) {
                focus()
                return
            }
            minimized = false
            frame.visibility = View.VISIBLE
            task.visibility = View.GONE
            focus()
        }

        fun toggleMaximize() {
            if (minimized) restore()
            val lp = frame.layoutParams as FrameLayout.LayoutParams
            if (!maximized) {
                restoreX = lp.leftMargin
                restoreY = lp.topMargin
                restoreWidth = lp.width
                restoreHeight = lp.height
                lp.width = -1
                lp.height = -1
                lp.leftMargin = 0
                lp.topMargin = 0
            } else {
                lp.width = restoreWidth
                lp.height = restoreHeight
                lp.leftMargin = restoreX
                lp.topMargin = restoreY
            }
            maximized = !maximized
            frame.layoutParams = lp
            focus()
        }

        fun updateLayout(width: Int, height: Int, x: Int, y: Int) {
            val lp = frame.layoutParams as FrameLayout.LayoutParams
            lp.width = width
            lp.height = height
            lp.leftMargin = x.coerceAtLeast(0)
            lp.topMargin = y.coerceAtLeast(0)
            frame.layoutParams = lp
        }

        fun close() {
            desktop.removeView(frame)
            taskbar.removeView(task)
            handles.remove(spec.id)
        }

        internal fun attachDragAndResize() {
            val touchSlop = ViewConfiguration.get(desktop.context).scaledTouchSlop
            var downRawX = 0f
            var downRawY = 0f
            var startX = 0
            var startY = 0
            title.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        focus()
                        downRawX = event.rawX
                        downRawY = event.rawY
                        val p = frame.layoutParams as FrameLayout.LayoutParams
                        startX = p.leftMargin
                        startY = p.topMargin
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (maximized) return@setOnTouchListener true
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (kotlin.math.abs(dx) + kotlin.math.abs(dy) >= touchSlop) {
                            val p = frame.layoutParams as FrameLayout.LayoutParams
                            p.leftMargin = (startX + dx.toInt()).coerceIn(0, max(0, desktop.width - frame.width))
                            p.topMargin = (startY + dy.toInt()).coerceIn(0, max(0, desktop.height - frame.height))
                            frame.layoutParams = p
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }
    }

    private val handles = linkedMapOf<String, WindowHandle>()
    private val taskbar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(3), dp(6), dp(3))
        background = rounded(0xEE151C29.toInt(), 12)
    }

    init {
        desktop.addView(taskbar, FrameLayout.LayoutParams(-1, dp(42), Gravity.BOTTOM))
    }

    fun open(spec: WindowSpec, content: View): WindowHandle {
        require(spec.id.isNotBlank()) { "MT window id cannot be blank" }
        handles[spec.id]?.let {
            it.restore()
            it.setContent(content)
            return it
        }
        val titleBar = LinearLayout(desktop.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
            background = rounded(0xFF27364D.toInt(), 8)
        }
        val title = TextView(desktop.context).apply {
            text = spec.title
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
        }
        titleBar.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        fun control(label: String, action: () -> Unit) =
            TextView(desktop.context).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(dp(9), 0, dp(9), 0)
                isClickable = true
                setOnClickListener { action() }
            }
        val body = FrameLayout(desktop.context).apply {
            setBackgroundColor(0xFF101722.toInt())
            isFocusableInTouchMode = true
        }
        lateinit var handle: WindowHandle
        val frame = LinearLayout(desktop.context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF101722.toInt(), 10)
            elevation = dp(12).toFloat()
            isClickable = true
            setOnClickListener { handle.focus() }
        }
        var resizeStartX = 0f
        var resizeStartY = 0f
        var resizeStartWidth = 0
        var resizeStartHeight = 0
        val task = control(spec.title) { handle.restore() }.apply { visibility = View.GONE }
        lateinit var close: TextView
        lateinit var maximize: TextView
        lateinit var minimize: TextView
        // Buttons are wired after handle construction to avoid initialization-order traps.
        minimize = control("—") { handle.minimize() }
        maximize = control("□") { handle.toggleMaximize() }
        close = control("×") { handle.close() }
        titleBar.addView(minimize)
        titleBar.addView(maximize)
        titleBar.addView(close)
        frame.addView(titleBar, LinearLayout.LayoutParams(-1, dp(38)))
        frame.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val resizeGrip = TextView(desktop.context).apply {
            text = "◢"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFFB9C7DA.toInt())
            setBackgroundColor(0x55344863)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        handle.focus()
                        resizeStartX = event.rawX
                        resizeStartY = event.rawY
                        val p = frame.layoutParams as FrameLayout.LayoutParams
                        resizeStartWidth = p.width
                        resizeStartHeight = p.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!handle.maximized) {
                            val p = frame.layoutParams as FrameLayout.LayoutParams
                            p.width = max(dp(spec.minWidthDp), resizeStartWidth + (event.rawX - resizeStartX).toInt())
                                .coerceAtMost((desktop.width - p.leftMargin).coerceAtLeast(dp(spec.minWidthDp)))
                            p.height = max(dp(spec.minHeightDp), resizeStartHeight + (event.rawY - resizeStartY).toInt())
                                .coerceAtMost((desktop.height - p.topMargin - dp(42)).coerceAtLeast(dp(spec.minHeightDp)))
                            frame.layoutParams = p
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }
        body.addView(resizeGrip, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END))
        val availableW = (desktop.width - dp(24)).coerceAtLeast(dp(spec.minWidthDp))
        val availableH = (desktop.height - dp(64)).coerceAtLeast(dp(spec.minHeightDp))
        val width = min(dp(spec.widthDp), availableW)
        val height = min(dp(spec.heightDp), availableH)
        val p = FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START).apply {
            leftMargin = max(dp(8), (desktop.width - width) / 2)
            topMargin = max(dp(8), (desktop.height - height - dp(42)) / 2)
        }
        desktop.addView(frame, p)
        val handleTitle = title
        handle = WindowHandle(spec, frame, handleTitle, body, task)
        handles[spec.id] = handle
        handle.attachDragAndResize()
        taskbar.addView(task, LinearLayout.LayoutParams(-2, -1).apply { marginEnd = dp(5) })
        handle.setContent(content)
        handle.focus()
        return handle
    }

    fun find(id: String): WindowHandle? = handles[id]
    fun closeAll() = handles.values.toList().forEach { it.close() }
    fun windowIds(): List<String> = handles.keys.toList()

    private fun dp(value: Int): Int =
        (value * desktop.resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }
}
