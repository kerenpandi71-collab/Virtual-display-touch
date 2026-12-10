package com.vdt.virtualdisplay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.view.Display
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

class VirtualDisplayServiceImpl : IVirtualDisplayService.Stub() {

    private lateinit var context: Context

    private var manager: Any? = null
    private var createMethod: Method? = null
    private var releaseMethod: Method? = null
    private var resizeMethod: Method? = null
    private var configType: Class<*>? = null
    private var callbackType: Class<*>? = null

    private var inputManager: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    private class DisplayEntry(
        val callbackProxy: Any,
        val callbackBinder: IBinder,
        val publicDisplay: android.hardware.display.VirtualDisplay?,
        var width: Int,
        var height: Int,
        var density: Int
    )

    private val displays = ConcurrentHashMap<Int, DisplayEntry>()

    @Suppress("unused")
    fun onCreate(context: Context) {
        this.context = context
        setupHiddenDisplayApi()
        setupHiddenInputApi()
    }

    @Suppress("unused")
    fun onDestroy() {
        destroy()
    }

    private fun setupHiddenDisplayApi() {
        try {
            val managerClass = Class.forName(HIDDEN_MANAGER)
            val stubClass = Class.forName("$HIDDEN_MANAGER\$Stub")
            val binder = serviceBinder("display")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            manager = asInterface.invoke(null, binder)
            configType = Class.forName(HIDDEN_CONFIG)
            callbackType = Class.forName(HIDDEN_CALLBACK)
            createMethod = managerClass.methods
                .filter { it.returnType == Int::class.javaPrimitiveType }
                .firstOrNull { method ->
                    method.name == "createVirtualDisplay" &&
                        method.parameterTypes.any { configType!!.isAssignableFrom(it) } &&
                        method.parameterTypes.any { callbackType!!.isAssignableFrom(it) }
                }
            releaseMethod = managerClass.methods
                .firstOrNull { method ->
                    method.name == "releaseVirtualDisplay" &&
                        method.parameterTypes.size == 1 &&
                        method.parameterTypes[0].isAssignableFrom(callbackType!!)
                }
            resizeMethod = managerClass.methods
                .firstOrNull { method ->
                    method.name == "resizeVirtualDisplay" &&
                        method.parameterTypes.firstOrNull()?.isAssignableFrom(callbackType!!) == true
                }
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "hidden display API unavailable: ${describe(e)}")
            manager = null
            createMethod = null
            releaseMethod = null
            resizeMethod = null
        }
    }

    private fun setupHiddenInputApi() {
        try {
            val inputClass = Class.forName(HIDDEN_INPUT_MANAGER)
            val stubClass = Class.forName("$HIDDEN_INPUT_MANAGER\$Stub")
            val binder = serviceBinder("input")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            inputManager = asInterface.invoke(null, binder)
            injectMethod = inputClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            setDisplayIdMethod = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "hidden input API unavailable: ${describe(e)}")
            inputManager = null
            injectMethod = null
            setDisplayIdMethod = null
        }
    }

    private fun serviceBinder(name: String): IBinder {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val getService = serviceManager.getMethod("getService", String::class.java)
        return getService.invoke(null, name) as IBinder
    }

    override fun getDisplaySize(): IntArray {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val d: Display? = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val point = Point()
        d?.getRealSize(point)
        return intArrayOf(point.x, point.y)
    }

    override fun createDisplay(surface: Surface, width: Int, height: Int, density: Int): String {
        if (!surface.isValid) return ERR_PREFIX + "Surface tidak valid"
        if (width <= 0 || height <= 0 || density <= 0) {
            return ERR_PREFIX + "Ukuran tidak valid: ${width}x${height} @$density"
        }
        val ladder = displayFlagsLadder()
        var lastError = "unknown"
        if (manager != null && createMethod != null) {
            for (flags in ladder) {
                try {
                    val id = createViaHiddenApi(surface, width, height, density, flags)
                    if (id != null && id >= 0) {
                        displays[id] = DisplayEntry(
                            callbackProxy!!,
                            callbackBinder!!,
                            null,
                            width,
                            height,
                            density
                        )
                        android.util.Log.i(TAG, "created hidden display id=$id flags=0x${flags.toString(16)}")
                        return OK_PREFIX + id
                    }
                    lastError = "hidden id=$id flags=0x${flags.toString(16)}"
                } catch (e: Throwable) {
                    lastError = "hidden flags=0x${flags.toString(16)}: ${describe(e)}"
                    android.util.Log.e(TAG, "hidden create failed", e)
                }
            }
        }
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        for (flags in ladder) {
            try {
                val vd = dm.createVirtualDisplay("vdt-app", width, height, density, surface, flags)
                if (vd != null) {
                    val id = vd.display.displayId
                    displays[id] = DisplayEntry(Any(), Binder(), vd, width, height, density)
                    android.util.Log.i(TAG, "created public display id=$id flags=0x${flags.toString(16)}")
                    return OK_PREFIX + id
                }
                lastError = "public flags=0x${flags.toString(16)}: returned null"
            } catch (e: Throwable) {
                lastError = "public flags=0x${flags.toString(16)}: ${describe(e)}"
                android.util.Log.e(TAG, "public create failed", e)
            }
        }
        return ERR_PREFIX + lastError
    }

    private fun displayFlagsLadder(): List<Int> {
        val base = DisplayFlags.PUBLIC or DisplayFlags.TRUSTED or DisplayFlags.SUPPORTS_TOUCH
        val ladder = mutableListOf(base)
        if (Build.VERSION.SDK_INT >= 33) {
            ladder.add(base or FLAG_ALWAYS_UNLOCKED)
            ladder.add(base or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_DISPLAY_GROUP)
        }
        ladder.add(DisplayFlags.PUBLIC or DisplayFlags.SUPPORTS_TOUCH)
        return ladder
    }

    private var callbackProxy: Any? = null
    private var callbackBinder: IBinder? = null

    private fun createViaHiddenApi(surface: Surface, width: Int, height: Int, density: Int, flags: Int): Int? {
        val builderType = Class.forName("$HIDDEN_CONFIG\$Builder")
        val builder = builderType
            .getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("vdt-app", width, height, density)
        builderType.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
        val config = builderType.getMethod("build").invoke(builder)

        val proxyBinder: IBinder = Binder()
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            callbackType!!.classLoader,
            arrayOf(callbackType),
            CallbackHandler(proxyBinder)
        )
        val args = createMethod!!.parameterTypes.map { type ->
            when {
                configType!!.isAssignableFrom(type) -> config
                callbackType!!.isAssignableFrom(type) -> proxy
                else -> defaultArgument(type)
            }
        }
        val result = createMethod!!.invoke(manager, *args.toTypedArray())
        return if (result is Number && result.toInt() >= 0) {
            callbackProxy = proxy
            callbackBinder = proxyBinder
            result.toInt()
        } else {
            (result as? Number)?.toInt()
        }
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

    override fun resizeDisplay(displayId: Int, width: Int, height: Int, density: Int): String {
        val entry = displays[displayId] ?: return ERR_PREFIX + "display $displayId tidak ditemukan"
        if (width <= 0 || height <= 0 || density <= 0) return ERR_PREFIX + "Ukuran tidak valid"
        if (manager != null && resizeMethod != null && entry.publicDisplay == null) {
            try {
                val args = resizeMethod!!.parameterTypes.mapIndexed { index, type ->
                    when {
                        callbackType!!.isAssignableFrom(type) -> entry.callbackProxy
                        type == Int::class.javaPrimitiveType && index == 1 -> width
                        type == Int::class.javaPrimitiveType && index == 2 -> height
                        type == Int::class.javaPrimitiveType && index == 3 -> density
                        else -> defaultArgument(type)
                    }
                }
                resizeMethod!!.invoke(manager, *args.toTypedArray())
                entry.width = width
                entry.height = height
                entry.density = density
                return OK_PREFIX + displayId
            } catch (e: Throwable) {
                android.util.Log.e(TAG, "hidden resize failed", e)
                return ERR_PREFIX + describe(e)
            }
        }
        val publicDisplay = entry.publicDisplay
        if (publicDisplay != null) {
            try {
                publicDisplay.resize(width, height, density)
                entry.width = width
                entry.height = height
                entry.density = density
                return OK_PREFIX + displayId
            } catch (e: Throwable) {
                return ERR_PREFIX + describe(e)
            }
        }
        return ERR_PREFIX + "tidak ada jalur resize"
    }

    override fun launchApp(displayId: Int, intent: Intent): String {
        if (Build.VERSION.SDK_INT < 28) return ERR_PREFIX + "butuh Android 9+"
        val entry = displays[displayId] ?: return ERR_PREFIX + "display $displayId tidak ditemukan"
        val launch = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val options = ActivityOptions.makeBasic()
            options.setLaunchDisplayId(displayId)
            context.startActivity(launch, options.toBundle())
            OK_PREFIX + displayId
        } catch (e: Throwable) {
            android.util.Log.e(TAG, "launch on display $displayId failed", e)
            ERR_PREFIX + describe(e)
        }
    }

    override fun injectTouch(event: MotionEvent, displayId: Int): String {
        if (inputManager == null || injectMethod == null || setDisplayIdMethod == null) {
            return ERR_PREFIX + "hidden input API tidak tersedia"
        }
        return try {
            setDisplayIdMethod!!.invoke(event, displayId)
            val accepted = injectMethod!!.invoke(inputManager, event, INJECT_WAIT_FOR_RESULT) as Boolean
            if (accepted) OK_PREFIX + displayId else ERR_PREFIX + "event ditolak InputDispatcher"
        } catch (e: Throwable) {
            android.util.Log.e(TAG, "inject failed", e)
            ERR_PREFIX + describe(e)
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

    override fun releaseDisplay(displayId: Int) {
        val entry = displays.remove(displayId) ?: return
        if (manager != null && releaseMethod != null && entry.publicDisplay == null) {
            try {
                releaseMethod!!.invoke(manager, entry.callbackProxy)
            } catch (e: Throwable) {
                android.util.Log.w(TAG, "hidden release failed: ${describe(e)}")
            }
        }
        entry.publicDisplay?.release()
    }

    override fun destroy() {
        for (id in displays.keys.toList()) {
            releaseDisplay(id)
        }
    }

    private fun describe(e: Throwable): String {
        var cause: Throwable = e
        while (cause is java.lang.reflect.InvocationTargetException && cause.cause != null) {
            cause = cause.cause!!
        }
        return cause.message ?: cause.javaClass.simpleName
    }

    companion object {
        private const val TAG = "VdtService"
        private const val HIDDEN_MANAGER = "android.hardware.display.IDisplayManager"
        private const val HIDDEN_CONFIG = "android.hardware.display.VirtualDisplayConfig"
        private const val HIDDEN_CALLBACK = "android.hardware.display.IVirtualDisplayCallback"
        private const val HIDDEN_INPUT_MANAGER = "android.hardware.input.IInputManager"
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val INJECT_WAIT_FOR_RESULT = 1
        const val OK_PREFIX = "OK:"
        const val ERR_PREFIX = "ERR:"
    }
}
