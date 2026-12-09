package com.vdt.virtualdisplay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.View

/**
 * Owns the desktop host windows. The system binds this service only after the
 * user explicitly enables it in Android Accessibility settings.
 */
class VdtAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "VdtAccessibility"

        @Volatile
        private var instance: VdtAccessibilityService? = null

        @Volatile
        var activeWindowPackage: String? = null
            private set

        fun isConnected(): Boolean = instance != null

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, VdtAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabled.split(':').any { value ->
                ComponentName.unflattenFromString(value) == expected
            }
        }

        fun serviceContext(): Context? = instance

        fun windowManager(): WindowManager? = instance?.getSystemService(WindowManager::class.java)

        fun addOverlay(view: View, params: WindowManager.LayoutParams): Boolean {
            val service = instance ?: return false
            return runCatching {
                service.getSystemService(WindowManager::class.java).addView(view, params)
                true
            }.onFailure { Log.e(TAG, "Unable to attach accessibility overlay", it) }
                .getOrDefault(false)
        }

        fun updateOverlay(view: View, params: WindowManager.LayoutParams): Boolean {
            val service = instance ?: return false
            return runCatching {
                service.getSystemService(WindowManager::class.java).updateViewLayout(view, params)
                true
            }.getOrDefault(false)
        }

        fun removeOverlay(view: View) {
            val service = instance ?: return
            runCatching { service.getSystemService(WindowManager::class.java).removeView(view) }
                .onFailure { Log.w(TAG, "Unable to remove accessibility overlay", it) }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Accessibility host connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                event.packageName?.toString()?.takeIf { it.isNotBlank() }?.let {
                    activeWindowPackage = it
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        if (OverlayService.isRunning) {
            runCatching { stopService(Intent(this, OverlayService::class.java)) }
        }
        if (instance === this) instance = null
        activeWindowPackage = null
        Log.i(TAG, "Accessibility host disconnected")
        super.onDestroy()
    }
}
