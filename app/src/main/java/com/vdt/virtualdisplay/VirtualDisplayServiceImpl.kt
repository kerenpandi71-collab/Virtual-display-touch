package com.vdt.virtualdisplay

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface

class VirtualDisplayServiceImpl : IVirtualDisplayService.Stub() {

    private lateinit var context: Context
    private var display: android.hardware.display.VirtualDisplay? = null

    @Suppress("unused")
    fun onCreate(context: Context) {
        this.context = context
    }

    @Suppress("unused")
    fun onDestroy() {
        destroy()
    }

    override fun getDisplaySize(): IntArray {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val d: Display? = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val point = Point()
        if (d != null) {
            d.getRealSize(point)
        }
        return intArrayOf(point.x, point.y)
    }

    override fun createMirror(surface: Surface, width: Int, height: Int, density: Int): String {
        destroy()
        if (!surface.isValid) return "Surface tidak valid"
        if (width <= 0 || height <= 0 || density <= 0) return "Ukuran tidak valid: ${width}x${height} @$density"
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val attempts = listOf(
            "mirror+trusted+secure" to DisplayFlags.MIRROR_FLAGS,
            "mirror+trusted" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR or DisplayFlags.TRUSTED),
            "mirror" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR)
        )
        var lastError: String = "unknown"
        for ((label, flags) in attempts) {
            try {
                display = dm.createVirtualDisplay("vdt-mirror", width, height, density, surface, flags)
            } catch (e: Throwable) {
                lastError = "$label: ${e.message ?: e.javaClass.simpleName}"
                android.util.Log.e("VdtService", "createVirtualDisplay $label failed", e)
                display = null
                continue
            }
            if (display != null) return "OK"
            lastError = "$label: returned null"
        }
        return lastError
    }

    override fun runShell(cmd: Array<String>): Int {
        return try {
            val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            process.waitFor()
        } catch (e: Throwable) {
            -1
        }
    }

    override fun destroy() {
        display?.release()
        display = null
    }
}
