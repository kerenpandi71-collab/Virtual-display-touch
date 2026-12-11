package com.vdt.virtualdisplay

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuHelper {

    const val PERMISSION_REQUEST_CODE = 41

    private const val TAG = "ShizukuHelper"

    fun binderAlive(): Boolean = Shizuku.pingBinder()

    fun hasPermission(): Boolean =
        binderAlive() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    fun requestPermission() {
        Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
    }

    fun overlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun userServiceArgs(context: Context): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(ComponentName(context, VirtualDisplayServiceImpl::class.java))
            .processNameSuffix("mirror")
            .version(SERVICE_VERSION)
            .debuggable(false)

    const val SERVICE_VERSION = 15

    fun grantOverlayViaShizuku(context: Context, onResult: (Boolean) -> Unit) {
        if (!hasPermission()) {
            onResult(false)
            return
        }
        Thread {
            val latch = CountDownLatch(1)
            var ok = false
            val args = userServiceArgs(context)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    try {
                        val service = IVirtualDisplayService.Stub.asInterface(binder)
                        ok = service.runShell(
                            arrayOf("appops", "set", context.packageName, "SYSTEM_ALERT_WINDOW", "allow")
                        ) == 0
                    } catch (e: Throwable) {
                        Log.e(TAG, "runShell failed", e)
                    }
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            try {
                Shizuku.bindUserService(args, conn)
                val done = latch.await(8, TimeUnit.SECONDS)
                try {
                    Shizuku.unbindUserService(args, conn, false)
                } catch (_: Throwable) {
                }
                ok = done && ok
            } catch (e: Throwable) {
                Log.e(TAG, "grantOverlayViaShizuku failed", e)
            }
            val result = ok && overlayGranted(context)
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }.start()
    }

    private fun withUserService(context: Context, onResult: (IVirtualDisplayService?) -> Unit) {
        Thread {
            val latch = CountDownLatch(1)
            var service: IVirtualDisplayService? = null
            val args = userServiceArgs(context)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    service = IVirtualDisplayService.Stub.asInterface(binder)
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            var connected = false
            try {
                Shizuku.bindUserService(args, conn)
                connected = latch.await(8, TimeUnit.SECONDS)
                try {
                    Shizuku.unbindUserService(args, conn, false)
                } catch (_: Throwable) {
                }
            } catch (e: Throwable) {
                Log.e(TAG, "withUserService failed", e)
            }
            val result = if (connected) service else null
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }.start()
    }

    fun fetchServiceLogs(context: Context, onResult: (String?) -> Unit) {
        withUserService(context) { svc ->
            val logs = svc?.let { runCatching { it.diagLogs }.getOrNull() }
            onResult(logs)
        }
    }

    fun clearServiceLogs(context: Context, onDone: () -> Unit) {
        withUserService(context) { svc ->
            svc?.let { runCatching { it.clearDiagLogs() } }
            Handler(Looper.getMainLooper()).post { onDone() }
        }
    }
}
