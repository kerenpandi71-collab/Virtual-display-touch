package com.vdt.virtualdisplay

object NativeBridge {

    @JvmStatic
    external fun nativeComputeLayout(
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        mode: Int,
        scaleW: Float,
        scaleH: Float,
        offsetX: Float,
        offsetY: Float,
        out: FloatArray
    )

    val available: Boolean = try {
        System.loadLibrary("vdt_core")
        true
    } catch (_: Throwable) {
        false
    }

    fun computeLayout(
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        mode: Int,
        scaleW: Float,
        scaleH: Float,
        offsetX: Float,
        offsetY: Float,
        out: FloatArray
    ) {
        if (out.size < 4) return
        if (available) {
            nativeComputeLayout(srcW, srcH, dstW, dstH, mode, scaleW, scaleH, offsetX, offsetY, out)
        } else {
            LayoutMath.computeLayout(srcW, srcH, dstW, dstH, mode, scaleW, scaleH, offsetX, offsetY, out)
        }
    }
}
