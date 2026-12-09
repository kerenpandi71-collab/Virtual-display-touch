package com.vdt.virtualdisplay

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

internal object SecondaryLauncherScanner {
    fun find(context: Context): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME)
        val pm = context.packageManager
        return try {
            val results = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            results.filter { info ->
                val activity = info.activityInfo
                activity != null && activity.enabled && activity.exported &&
                    activity.packageName.isNotBlank() && activity.name.isNotBlank()
            }.distinctBy { it.activityInfo.packageName + "/" + it.activityInfo.name }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun describe(context: Context): String {
        val launchers = find(context)
        if (launchers.isEmpty()) return context.getString(R.string.secondary_launcher_none)
        return launchers.joinToString(separator = "\n") { info ->
            val activity = info.activityInfo
            val label = runCatching { info.loadLabel(context.packageManager).toString() }
                .getOrDefault(activity.packageName)
            "$label — ${activity.packageName}"
        }
    }
}
