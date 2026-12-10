package com.vdt.virtualdisplay

import android.content.Context
import android.content.SharedPreferences

object Prefs {

    private const val NAME = "vdt_prefs"

    private const val KEY_PILL_SIDE = "pill_side"
    private const val KEY_PILL_Y = "pill_y"
    private const val KEY_WINDOW_W = "window_w"
    private const val KEY_WINDOW_H = "window_h"

    const val SIDE_LEFT = 0
    const val SIDE_RIGHT = 1

    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun pillSide(context: Context, fallback: Int): Int = get(context).getInt(KEY_PILL_SIDE, fallback)

    fun setPillSide(context: Context, side: Int) {
        get(context).edit().putInt(KEY_PILL_SIDE, side).apply()
    }

    fun pillY(context: Context, fallback: Int): Int = get(context).getInt(KEY_PILL_Y, fallback)

    fun setPillY(context: Context, y: Int) {
        get(context).edit().putInt(KEY_PILL_Y, y).apply()
    }

    fun windowW(context: Context, fallback: Int): Int = get(context).getInt(KEY_WINDOW_W, fallback)

    fun windowH(context: Context, fallback: Int): Int = get(context).getInt(KEY_WINDOW_H, fallback)

    fun setWindowSize(context: Context, w: Int, h: Int) {
        get(context).edit().putInt(KEY_WINDOW_W, w).putInt(KEY_WINDOW_H, h).apply()
    }
}
