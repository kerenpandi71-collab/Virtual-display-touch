package com.vdt.virtualdisplay

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

object DiagLog {

    private const val MAX_LINES = 800

    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @JvmStatic
    @Synchronized
    fun info(tag: String, message: String) {
        write("INF", tag, message)
    }

    @JvmStatic
    @Synchronized
    fun ok(tag: String, message: String) {
        write("OK ", tag, message)
    }

    @JvmStatic
    @Synchronized
    fun error(tag: String, message: String) {
        write("ERR", tag, message)
    }

    private fun write(level: String, tag: String, message: String) {
        val line = "${format.format(Date())} $level [$tag] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) {
            lines.removeFirst()
        }
        when (level.trim()) {
            "ERR" -> Log.e("VdtDiag", "[$tag] $message")
            "OK" -> Log.i("VdtDiag", "[$tag] $message")
            else -> Log.d("VdtDiag", "[$tag] $message")
        }
    }

    @JvmStatic
    @Synchronized
    fun snapshot(): String {
        return if (lines.isEmpty()) "(log kosong)" else lines.joinToString("\n")
    }

    @JvmStatic
    @Synchronized
    fun count(): Int = lines.size

    @JvmStatic
    @Synchronized
    fun lastLine(): String = lines.lastOrNull() ?: "-"

    @JvmStatic
    @Synchronized
    fun clear() {
        lines.clear()
        info("DiagLog", "log dibersihkan")
    }
}
