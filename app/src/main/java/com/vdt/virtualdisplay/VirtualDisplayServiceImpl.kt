package com.vdt.virtualdisplay

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.IBinder
import android.provider.Settings
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method

class VirtualDisplayServiceImpl : IVirtualDisplayService.Stub() {

    private lateinit var context: Context
    private var display: android.hardware.display.VirtualDisplay? = null
    private var hiddenManager: Any? = null
    private var hiddenCreate: Method? = null
    private var hiddenRelease: Method? = null
    private var hiddenConfigType: Class<*>? = null
    private var hiddenCallbackType: Class<*>? = null
    private var hiddenCallbackProxy: Any? = null
    private var hiddenCallbackBinder: IBinder? = null
    private var hiddenDisplayId: Int = -1

    @Suppress("unused")
    fun onCreate(context: Context) {
        this.context = context
        setupHiddenApi()
    }

    @Suppress("unused")
    fun onDestroy() {
        destroy()
    }

    private fun setupHiddenApi() {
        try {
            val managerClass = Class.forName(HIDDEN_MANAGER)
            val stubClass = Class.forName("$HIDDEN_MANAGER\$Stub")
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager.getMethod("getService", String::class.java).invoke(null, "display") as IBinder
            hiddenManager = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            hiddenConfigType = Class.forName(HIDDEN_CONFIG)
            hiddenCallbackType = Class.forName(HIDDEN_CALLBACK)

            hiddenCreate = managerClass.methods.firstOrNull { method ->
                method.name == "createVirtualDisplay" &&
                    method.returnType == Int::class.javaPrimitiveType &&
                    method.parameterTypes.size == 4 &&
                    method.parameterTypes.any { hiddenConfigType!!.isAssignableFrom(it) } &&
                    method.parameterTypes.any { hiddenCallbackType!!.isAssignableFrom(it) }
            }
            hiddenRelease = managerClass.methods.firstOrNull { method ->
                method.name == "releaseVirtualDisplay" &&
                    method.parameterTypes.size == 1 &&
                    method.parameterTypes[0].isAssignableFrom(hiddenCallbackType!!)
            }
            if (hiddenCreate == null || hiddenRelease == null) {
                throw NoSuchMethodException("IDisplayManager virtual display methods unavailable")
            }
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "hidden display API unavailable: " + describe(e))
            hiddenManager = null
            hiddenCreate = null
            hiddenRelease = null
        }
    }

    override fun getDisplaySize(): IntArray {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val point = Point()
        dm.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(point)
        return intArrayOf(point.x, point.y)
    }

    override fun injectTouch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long, displayId: Int): Boolean {
        if (displayId < 0) return false
        var motionEvent: MotionEvent? = null
        return try {
            motionEvent = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
            motionEvent.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
                    .invoke(motionEvent, displayId)
            } catch (_: Throwable) {
            }

            var injected = false
            val candidates = listOf(
                "android.hardware.input.InputManagerGlobal",
                "android.hardware.input.InputManager"
            )
            for (className in candidates) {
                try {
                    val managerClass = Class.forName(className)
                    val getter = managerClass.getDeclaredMethod("getInstance").apply { isAccessible = true }
                    val manager = getter.invoke(null)
                    val inject = managerClass.getMethod(
                        "injectInputEvent",
                        InputEvent::class.java,
                        Int::class.javaPrimitiveType
                    )
                    injected = inject.invoke(manager, motionEvent, 0) as? Boolean ?: false
                    if (injected) break
                } catch (_: Throwable) {
                }
            }
            injected
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "touch injection failed: " + describe(e))
            false
        } finally {
            motionEvent?.recycle()
        }
    }

    override fun requestOverlayDisplay(width: Int, height: Int, density: Int): String {
        if (width <= 0 || height <= 0 || density <= 0) return "ERROR: ukuran display tidak valid"
        return try {
            val spec = "${width}x${height}/${density},should_show_system_decorations"
            val current = Settings.Global.getString(context.contentResolver, OVERLAY_DISPLAY_DEVICES).orEmpty()
            val entries = current.split(';').filter { it.isNotBlank() }
            val updated = (entries + spec).joinToString(";")
            check(Settings.Global.putString(context.contentResolver, OVERLAY_DISPLAY_DEVICES, updated)) {
                "Settings.Global menolak overlay_display_devices"
            }
            android.util.Log.i(TAG, "overlay display requested: ${spec}")
            spec
        } catch (e: Throwable) {
            "ERROR: " + describe(e)
        }
    }

    override fun releaseOverlayDisplay(spec: String) {
        if (spec.isBlank()) return
        val current = Settings.Global.getString(context.contentResolver, OVERLAY_DISPLAY_DEVICES).orEmpty()
        var removeOne = true
        val remaining = current.split(';').filter { entry ->
            if (removeOne && entry == spec) {
                removeOne = false
                false
            } else entry.isNotBlank()
        }
        check(!removeOne) { "Overlay display spec tidak ditemukan saat cleanup" }
        check(Settings.Global.putString(context.contentResolver, OVERLAY_DISPLAY_DEVICES, remaining.joinToString(";"))) {
            "Settings.Global menolak penghapusan overlay display"
        }
        android.util.Log.i(TAG, "overlay display released: ${spec}")
    }

    override fun createMirror(surface: Surface, width: Int, height: Int, density: Int, sourceDisplayId: Int): String {
        destroy()
        if (!surface.isValid) return "Surface tidak valid"
        if (sourceDisplayId <= Display.DEFAULT_DISPLAY) return "Display sumber overlay tidak valid: " + sourceDisplayId
        if (width <= 0 || height <= 0 || density <= 0) {
            return "Ukuran tidak valid: " + width + "x" + height + " @" + density
        }

        if (hiddenManager != null && hiddenCreate != null) {
            try {
                val id = invokeHiddenCreate(surface, width, height, density, sourceDisplayId, hiddenFlags())
                if (id != null && id >= 0) {
                    hiddenDisplayId = id
                    android.util.Log.i(TAG, "mirror created id=" + id + ", " + width + "x" + height + "@" + density)
                    return "OK"
                }
                android.util.Log.w(TAG, "hidden API returned invalid display id: " + id)
            } catch (e: Throwable) {
                android.util.Log.e(TAG, "hidden createVirtualDisplay failed; trying public API", e)
            }
        }

        if (sourceDisplayId != Display.DEFAULT_DISPLAY) return "Mirror display sumber ditolak: " + sourceDisplayId + "; hidden IDisplayManager tidak tersedia"

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val attempts = listOf(
            "public mirror+trusted" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR or DisplayFlags.TRUSTED),
            "public mirror" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR)
        )
        var lastError = "DisplayManager tidak tersedia"
        for ((label, flags) in attempts) {
            try {
                display = dm.createVirtualDisplay("vdt-mirror", width, height, density, surface, flags)
                if (display != null) {
                    android.util.Log.i(TAG, label + " created " + width + "x" + height + "@" + density)
                    return "OK"
                }
                lastError = label + ": returned null"
            } catch (e: Throwable) {
                lastError = label + ": " + describe(e)
                android.util.Log.e(TAG, "createVirtualDisplay " + label + " failed", e)
            }
        }
        return lastError
    }

    private fun hiddenFlags(): Int =
        DisplayFlags.PUBLIC or DisplayFlags.AUTO_MIRROR or DisplayFlags.TRUSTED

    private fun invokeHiddenCreate(surface: Surface, width: Int, height: Int, density: Int, sourceDisplayId: Int, flags: Int): Int? {
        val configType = hiddenConfigType!!
        val callbackType = hiddenCallbackType!!
        val builderType = Class.forName("$HIDDEN_CONFIG\$Builder")
        val builder = builderType
            .getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("vdt-mirror", width, height, density)
        builderType.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        builderType.getMethod("setDisplayIdToMirror", Int::class.javaPrimitiveType)
            .invoke(builder, sourceDisplayId)
        builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
        val config = builderType.getMethod("build").invoke(builder)

        val callbackBinder = Binder()
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            callbackType.classLoader,
            arrayOf(callbackType),
            CallbackHandler(callbackBinder)
        )
        val method = hiddenCreate!!
        val args = method.parameterTypes.map { type ->
            when {
                configType.isAssignableFrom(type) -> config
                callbackType.isAssignableFrom(type) -> proxy
                type == String::class.java -> "com.android.shell"
                IBinder::class.java.isAssignableFrom(type) -> null
                !type.isPrimitive -> null
                type == Boolean::class.javaPrimitiveType -> false
                type == Byte::class.javaPrimitiveType -> 0.toByte()
                type == Char::class.javaPrimitiveType -> '\u0000'
                type == Short::class.javaPrimitiveType -> 0.toShort()
                type == Int::class.javaPrimitiveType -> 0
                type == Long::class.javaPrimitiveType -> 0L
                type == Float::class.javaPrimitiveType -> 0f
                type == Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
        val result = method.invoke(hiddenManager, *args.toTypedArray())
        if (result is Number && result.toInt() >= 0) {
            hiddenCallbackProxy = proxy
            hiddenCallbackBinder = callbackBinder
        }
        return (result as? Number)?.toInt()
    }

    private fun describe(error: Throwable): String {
        var cause = error
        while (cause is java.lang.reflect.InvocationTargetException && cause.cause != null) {
            cause = cause.cause!!
        }
        return cause.message ?: cause.javaClass.simpleName
    }

    private class CallbackHandler(private val binder: IBinder) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.name == "asBinder") return binder
            return when (method.returnType) {
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Boolean::class.javaPrimitiveType -> false
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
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
        if (hiddenRelease != null && hiddenCallbackProxy != null && hiddenManager != null) {
            try {
                hiddenRelease!!.invoke(hiddenManager, hiddenCallbackProxy)
            } catch (e: Throwable) {
                android.util.Log.w(TAG, "hidden release failed: " + describe(e))
            }
        }
        hiddenCallbackProxy = null
        hiddenCallbackBinder = null
        hiddenDisplayId = -1
        try { display?.release() } catch (_: Throwable) {}
        display = null
    }

    companion object {
        private const val TAG = "VdtService"
        private const val OVERLAY_DISPLAY_DEVICES = "overlay_display_devices"
        private const val HIDDEN_MANAGER = "android.hardware.display.IDisplayManager"
        private const val HIDDEN_CONFIG = "android.hardware.display.VirtualDisplayConfig"
        private const val HIDDEN_CALLBACK = "android.hardware.display.IVirtualDisplayCallback"
    }
}
