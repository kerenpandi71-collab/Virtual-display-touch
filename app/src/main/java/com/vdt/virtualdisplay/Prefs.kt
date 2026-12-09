package com.vdt.virtualdisplay

import android.content.Context
import android.content.SharedPreferences

object Prefs {

    const val MODE_ADAPTIVE = "adaptive"
    const val MODE_CUSTOM = "custom"

    private const val NAME = "vdt_prefs"

    private const val KEY_MODE = "mode"
    private const val KEY_CUSTOM_W = "custom_w"
    private const val KEY_CUSTOM_H = "custom_h"
    private const val KEY_DENSITY = "density"
    private const val KEY_SCALE_W = "scale_w"
    private const val KEY_SCALE_H = "scale_h"
    private const val KEY_OFFSET_X = "offset_x"
    private const val KEY_OFFSET_Y = "offset_y"

    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun mode(context: Context): String = get(context).getString(KEY_MODE, MODE_ADAPTIVE) ?: MODE_ADAPTIVE

    fun setMode(context: Context, value: String) {
        get(context).edit().putString(KEY_MODE, value).apply()
    }

    fun customWidth(context: Context, fallback: Int): Int = get(context).getInt(KEY_CUSTOM_W, fallback)

    fun customHeight(context: Context, fallback: Int): Int = get(context).getInt(KEY_CUSTOM_H, fallback)

    fun density(context: Context, fallback: Int): Int = get(context).getInt(KEY_DENSITY, fallback)

    fun setCustom(context: Context, width: Int, height: Int, density: Int) {
        get(context).edit()
            .putInt(KEY_CUSTOM_W, width)
            .putInt(KEY_CUSTOM_H, height)
            .putInt(KEY_DENSITY, density)
            .apply()
    }

    fun scaleW(context: Context): Float = get(context).getFloat(KEY_SCALE_W, 1f)

    fun scaleH(context: Context): Float = get(context).getFloat(KEY_SCALE_H, 1f)

    fun offsetX(context: Context): Float = get(context).getFloat(KEY_OFFSET_X, 0f)

    fun offsetY(context: Context): Float = get(context).getFloat(KEY_OFFSET_Y, 0f)

    fun setScaleAndOffsets(context: Context, scaleW: Float, scaleH: Float, offsetX: Float, offsetY: Float) {
        get(context).edit()
            .putFloat(KEY_SCALE_W, scaleW)
            .putFloat(KEY_SCALE_H, scaleH)
            .putFloat(KEY_OFFSET_X, offsetX)
            .putFloat(KEY_OFFSET_Y, offsetY)
            .apply()
    }
}
