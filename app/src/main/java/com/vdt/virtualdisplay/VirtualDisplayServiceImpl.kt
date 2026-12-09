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

    override fun createMirror(surface: Surface, width: Int, height: Int, density: Int): Int {
        destroy()
        if (!surface.isValid || width <= 0 || height <= 0 || density <= 0) return -1
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        display = try {
            dm.createVirtualDisplay(
                "vdt-mirror",
                width,
                height,
                density,
                surface,
                DisplayFlags.MIRROR_FLAGS
            )
        } catch (e: Throwable) {
            null
        }
        return if (display != null) 0 else -2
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
