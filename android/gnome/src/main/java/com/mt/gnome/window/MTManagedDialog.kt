package com.mt.gnome.window

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.WindowManager
import android.widget.FrameLayout
import android.view.View

/**
 * Small compatibility adapter used while existing MT Settings controls are
 * migrated from android.app.Dialog to MTWindowManager-managed desktop windows.
 * It deliberately has no Android Window or dim-behind layer.
 */
class MTManagedDialog(
    context: Context,
    private val manager: MTWindowManager,
    private val id: String,
    private val title: String,
    private val widthDp: Int = 620,
    private val heightDp: Int = 520
) {
    private var content: View? = null
    private var handle: MTWindowManager.WindowHandle? = null

    val window: WindowController? = WindowController()

    inner class WindowController {
        var attributes: WindowManager.LayoutParams
            get() {
                val lp = handle?.frame?.layoutParams as? FrameLayout.LayoutParams
                return WindowManager.LayoutParams().apply {
                    width = lp?.width ?: -2
                    height = lp?.height ?: -2
                    x = lp?.leftMargin ?: 0
                    y = lp?.topMargin ?: 0
                }
            }
            set(value) {
                handle?.updateLayout(value.width, value.height, value.x, value.y)
            }

        fun setLayout(width: Int, height: Int) {
            val current = attributes
            current.width = width
            current.height = height
            if (width == -1 && height == -1) {
                current.x = 0
                current.y = 0
            }
            attributes = current
        }

        // Kept as no-ops for source compatibility with the old Dialog-based UI.
        fun setBackgroundDrawableResource(resourceId: Int) = Unit
        fun addFlags(flags: Int) = Unit
    }

    fun setContentView(view: View) {
        content = view
    }

    fun show() {
        val view = requireNotNull(content) { "MT managed window content was not set" }
        handle = manager.open(
            MTWindowManager.WindowSpec(
                id = id,
                title = title,
                widthDp = widthDp,
                heightDp = heightDp
            ),
            view
        )
    }

    fun dismiss() {
        handle?.close()
        handle = null
    }
}
