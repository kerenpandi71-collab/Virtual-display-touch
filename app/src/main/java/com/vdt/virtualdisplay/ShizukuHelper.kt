package com.vdt.virtualdisplay

import android.content.Context
import android.provider.Settings
import android.util.Log
import rikka.shizuku.Shizuku

object ShizukuHelper {

    const val PERMISSION_REQUEST_CODE = 41

    private const val TAG = "ShizukuHelper"

    fun binderAlive(): Boolean = Shizuku.pingBinder()

    fun hasPermission(): Boolean =
        binderAlive() &&
            Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun requestPermission() {
        Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
    }

    fun overlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun grantOverlayViaShizuku(context: Context): Boolean {
        if (!hasPermission()) return false
        return try {
            val process = Shizuku.newProcess(
                arrayOf("appops", "set", context.packageName, "SYSTEM_ALERT_WINDOW", "allow"),
                null,
                null
            )
            process.waitFor() == 0 && overlayGranted(context)
        } catch (e: Throwable) {
            Log.e(TAG, "grantOverlayViaShizuku failed", e)
            false
        }
    }
}
