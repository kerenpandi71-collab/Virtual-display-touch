package com.vdt.virtualdisplay

object LayoutMath {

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
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f
            return
        }
        val baseW: Float
        val baseH: Float
        when (mode) {
            0 -> {
                val s = minOf(dstW.toFloat() / srcW, dstH.toFloat() / srcH)
                baseW = srcW * s
                baseH = srcH * s
            }
            1 -> {
                val s = maxOf(dstW.toFloat() / srcW, dstH.toFloat() / srcH)
                baseW = srcW * s
                baseH = srcH * s
            }
            2 -> {
                baseW = dstW.toFloat()
                baseH = dstH.toFloat()
            }
            else -> {
                baseW = srcW.toFloat()
                baseH = srcH.toFloat()
            }
        }
        val outW = (baseW * scaleW).coerceAtLeast(1f)
        val outH = (baseH * scaleH).coerceAtLeast(1f)
        val x = (dstW - outW) / 2f + offsetX * dstW / 2f
        val y = (dstH - outH) / 2f + offsetY * dstH / 2f
        out[0] = outW
        out[1] = outH
        out[2] = x
        out[3] = y
    }
}
