package com.vdt.virtualdisplay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

internal class AssistantBubble(
    private val context: Context,
    private val windowManager: WindowManager,
    private val windowType: Int,
    private val onStop: () -> Unit
) {
    private var bubble: TextView? = null
    private var menu: LinearLayout? = null

    fun show() {
        if (bubble != null) return
        val button = TextView(context).apply {
            text = "⋯"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(36, 42, 54))
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
            }
            elevation = dp(8).toFloat()
            contentDescription = "Menu asisten Virtual Display"
            setOnClickListener { toggleMenu() }
        }
        val params = WindowManager.LayoutParams(
            dp(52), dp(52),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(110)
        }
        try {
            windowManager.addView(button, params)
            bubble = button
        } catch (_: Throwable) {
            bubble = null
        }
    }

    private fun toggleMenu() {
        menu?.let {
            dismissMenu()
            return
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.rgb(29, 33, 42))
                setStroke(dp(1), Color.argb(70, 255, 255, 255))
            }
            elevation = dp(12).toFloat()
        }
        addAction(panel, "Pengaturan") {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
            )
        }
        addAction(panel, "Hentikan Virtual Display", onStop)
        val params = WindowManager.LayoutParams(
            dp(236), WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(172)
        }
        try {
            windowManager.addView(panel, params)
            menu = panel
        } catch (_: Throwable) {
            menu = null
        }
    }

    private fun dismissMenu() {
        menu?.let { try { windowManager.removeView(it) } catch (_: Throwable) {} }
        menu = null
    }

    private fun addAction(parent: LinearLayout, label: String, action: () -> Unit) {
        val item = TextView(context).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(13), dp(12), dp(13))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dismissMenu()
                action()
            }
        }
        parent.addView(item, LinearLayout.LayoutParams(-1, -2))
    }

    fun dismiss() {
        dismissMenu()
        bubble?.let { try { windowManager.removeView(it) } catch (_: Throwable) {} }
        bubble = null
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
}
