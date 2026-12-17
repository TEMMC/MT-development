package com.mt.gnome.plugins

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * MT Apps entry point for the vendored GNOME Terminal guest application.
 *
 * The plugin itself is a native MT-Desk View. Its Linux terminal surface is
 * currently presented by the existing Linux display host; embedding that
 * renderer directly in MTWindowManager is a separate graphics-host task.
 */
class MTTerminalAppView(
    context: Context,
    private val onLaunch: () -> Unit,
    private val onManageDistributions: () -> Unit
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        setBackgroundColor(Color.rgb(18, 25, 38))

        addView(TextView(context).apply {
            text = "MT Terminal"
            textSize = 21f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })

        addView(TextView(context).apply {
            text = "GNOME Terminal • Linux ARM64"
            textSize = 12f
            setTextColor(Color.rgb(112, 207, 174))
            setPadding(0, dp(3), 0, dp(12))
        })

        addView(TextView(context).apply {
            text = "A GNOME Terminal source snapshot is pinned in this MT-Desk branch. The terminal runs inside your selected Linux distribution and uses its shell, profiles, keyboard shortcuts, tabs, scrollback, search and GTK settings."
            textSize = 13f
            setTextColor(Color.rgb(205, 213, 226))
            setLineSpacing(dp(3).toFloat(), 1f)
        })

        addView(Button(context).apply {
            text = "Open GNOME Terminal"
            isAllCaps = false
            setOnClickListener { onLaunch() }
        }, LayoutParams(-1, dp(48)).apply { topMargin = dp(18) })

        addView(Button(context).apply {
            text = "Manage Linux distributions"
            isAllCaps = false
            setOnClickListener { onManageDistributions() }
        }, LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })

        addView(TextView(context).apply {
            text = "The MT Terminal launcher is a managed MT window. Until the Linux renderer is attached directly to MTWindowManager, the GNOME Terminal surface opens through the existing Linux display host."
            textSize = 11f
            setTextColor(Color.rgb(155, 166, 185))
            setPadding(0, dp(16), 0, 0)
        })
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
