package com.vdt.virtualdisplay

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.IBinder
import android.view.Display
import android.view.Surface
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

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
            val getService = serviceManager.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "display") as IBinder
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            hiddenManager = asInterface.invoke(null, binder)
            hiddenConfigType = Class.forName(HIDDEN_CONFIG)
            hiddenCallbackType = Class.forName(HIDDEN_CALLBACK)
            hiddenCreate = managerClass.methods
                .filter { it.returnType == Int::class.javaPrimitiveType }
                .firstOrNull { method ->
                    method.name == "createVirtualDisplay" &&
                        method.parameterTypes.any { hiddenConfigType!!.isAssignableFrom(it) } &&
                        method.parameterTypes.any { hiddenCallbackType!!.isAssignableFrom(it) }
                }
            hiddenRelease = managerClass.methods
                .firstOrNull { method ->
                    method.name == "releaseVirtualDisplay" &&
                        method.parameterTypes.size == 1 &&
                        method.parameterTypes[0].isAssignableFrom(hiddenCallbackType!!)
                }
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "hidden display API unavailable: ${e.message}")
            hiddenManager = null
            hiddenCreate = null
            hiddenRelease = null
        }
    }

    override fun getDisplaySize(): IntArray {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val d: Display? = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val point = Point()
        d?.getRealSize(point)
        return intArrayOf(point.x, point.y)
    }

    override fun createMirror(surface: Surface, width: Int, height: Int, density: Int): String {
        destroy()
        if (!surface.isValid) return "Surface tidak valid"
        if (width <= 0 || height <= 0 || density <= 0) return "Ukuran tidak valid: ${width}x${height} @$density"

        if (hiddenManager != null && hiddenCreate != null) {
            val ladder = hiddenFlagsLadder()
            var lastError = "unknown"
            for (flags in ladder) {
                try {
                    val id = invokeHiddenCreate(surface, width, height, density, flags)
                    if (id != null && id >= 0) {
                        hiddenDisplayId = id
                        android.util.Log.i(TAG, "hidden createVirtualDisplay OK, id=$id flags=0x${flags.toString(16)}")
                        return "OK"
                    }
                    lastError = "hidden id=$id flags=0x${flags.toString(16)}"
                } catch (e: Throwable) {
                    lastError = "hidden flags=0x${flags.toString(16)}: ${describe(e)}"
                    android.util.Log.e(TAG, "hidden create failed", e)
                }
            }
            android.util.Log.w(TAG, "hidden path exhausted, falling back to public API")
        }

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val attempts = listOf(
            "public mirror+trusted+secure" to DisplayFlags.MIRROR_FLAGS,
            "public mirror+trusted" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR or DisplayFlags.TRUSTED),
            "public mirror" to (DisplayFlags.PUBLIC or DisplayFlags.PRESENTATION or DisplayFlags.AUTO_MIRROR)
        )
        var lastError = "unknown"
        for ((label, flags) in attempts) {
            try {
                display = dm.createVirtualDisplay("vdt-mirror", width, height, density, surface, flags)
            } catch (e: Throwable) {
                lastError = "$label: ${e.message ?: e.javaClass.simpleName}"
                android.util.Log.e(TAG, "createVirtualDisplay $label failed", e)
                display = null
                continue
            }
            if (display != null) return "OK"
            lastError = "$label: returned null"
        }
        return lastError
    }

    private fun hiddenFlagsLadder(): List<Int> {
        val base = DisplayFlags.PUBLIC or DisplayFlags.AUTO_MIRROR or DisplayFlags.TRUSTED
        val ladder = mutableListOf(base)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            ladder.add(base or FLAG_ALWAYS_UNLOCKED)
            ladder.add(base or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_DISPLAY_GROUP)
        }
        ladder.add(DisplayFlags.PUBLIC or DisplayFlags.AUTO_MIRROR)
        return ladder
    }

    private fun invokeHiddenCreate(surface: Surface, width: Int, height: Int, density: Int, flags: Int): Int? {
        val configType = hiddenConfigType!!
        val callbackType = hiddenCallbackType!!
        val builderType = Class.forName("$HIDDEN_CONFIG\$Builder")
        val builder = builderType
            .getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("vdt-mirror", width, height, density)
        builderType.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        builderType.getMethod("setDisplayIdToMirror", Int::class.javaPrimitiveType)
            .invoke(builder, Display.DEFAULT_DISPLAY)
        builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
        val config = builderType.getMethod("build").invoke(builder)

        val callbackBinder: IBinder = Binder()
        val proxy = Proxy.newProxyInstance(
            callbackType.classLoader,
            arrayOf(callbackType),
            CallbackHandler(callbackBinder)
        )
        val method = hiddenCreate!!
        val args = method.parameterTypes.map { type ->
            when {
                configType.isAssignableFrom(type) -> config
                callbackType.isAssignableFrom(type) -> proxy
                else -> defaultArgument(type)
            }
        }
        val result = method.invoke(hiddenManager, *args.toTypedArray())
        if (result is Number && (result.toInt()) >= 0) {
            hiddenCallbackProxy = proxy
            hiddenCallbackBinder = callbackBinder
        }
        return (result as? Number)?.toInt()
    }

    private fun describe(e: Throwable): String {
        var cause: Throwable = e
        while (cause is java.lang.reflect.InvocationTargetException && cause.cause != null) {
            cause = cause.cause!!
        }
        return cause.message ?: cause.javaClass.simpleName
    }

    private fun defaultArgument(type: Class<*>): Any? = when {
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
                android.util.Log.w(TAG, "hidden release failed: ${e.message}")
            }
        }
        hiddenCallbackProxy = null
        hiddenCallbackBinder = null
        hiddenDisplayId = -1
        display?.release()
        display = null
    }

    companion object {
        private const val TAG = "VdtService"
        private const val HIDDEN_MANAGER = "android.hardware.display.IDisplayManager"
        private const val HIDDEN_CONFIG = "android.hardware.display.VirtualDisplayConfig"
        private const val HIDDEN_CALLBACK = "android.hardware.display.IVirtualDisplayCallback"
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    }
}
