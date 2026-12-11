package com.vdt.virtualdisplay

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

class VirtualDisplayServiceImpl(private val context: Context) : IVirtualDisplayService.Stub() {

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
    private val resizeLogAt = ConcurrentHashMap<Int, Long>()

    init {
        DiagLog.info("Shell", "UserService start: uid=${android.os.Process.myUid()} model=${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
        setupHiddenDisplayApi()
        setupHiddenInputApi()
        disableFreeformOnSecondaryDisplays()
    }

    private var savedForceDesktopMode: String? = null
    private var savedEnableFreeform: String? = null

    private fun settingsGet(name: String): String? = try {
        val p = ProcessBuilder("settings", "get", "global", name).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText().trim() }
        p.waitFor()
        if (out.isEmpty() || out == "null") null else out
    } catch (e: Throwable) {
        DiagLog.error("Shell", "settings get $name gagal: ${describe(e)}")
        null
    }

    private fun settingsPut(name: String, value: String): Boolean = try {
        val p = ProcessBuilder("settings", "put", "global", name, value).redirectErrorStream(true).start()
        p.waitFor() == 0
    } catch (e: Throwable) {
        DiagLog.error("Shell", "settings put $name gagal: ${describe(e)}")
        false
    }

    private fun disableFreeformOnSecondaryDisplays() {
        val force = settingsGet("force_desktop_mode_on_external_displays")
        savedForceDesktopMode = force
        DiagLog.info("Shell", "flag force_desktop_mode_on_external_displays=$force")
        if (force == "1") {
            if (settingsPut("force_desktop_mode_on_external_displays", "0")) {
                DiagLog.ok("Shell", "freeform display sekunder dinonaktifkan (nilai lama=$force, dipulihkan saat destroy)")
            } else {
                DiagLog.error("Shell", "gagal menonaktifkan force_desktop_mode_on_external_displays")
            }
        }
        val freeform = settingsGet("enable_freeform_support")
        savedEnableFreeform = freeform
        DiagLog.info("Shell", "flag enable_freeform_support=$freeform")
        if (freeform == "1") {
            if (settingsPut("enable_freeform_support", "0")) {
                DiagLog.ok("Shell", "mesin freeform AOSP dinonaktifkan selama service jalan (nilai lama=$freeform, dipulihkan saat destroy)")
            } else {
                DiagLog.error("Shell", "gagal menonaktifkan enable_freeform_support")
            }
        }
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
            DiagLog.error("Shell", "hidden display API tidak tersedia: ${describe(e)}")
            manager = null
            createMethod = null
            releaseMethod = null
            resizeMethod = null
        }
        if (manager != null) {
            DiagLog.ok(
                "Shell",
                "hidden display API siap: create=${createMethod != null} resize=${resizeMethod != null} release=${releaseMethod != null}"
            )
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
            DiagLog.error("Shell", "hidden input API tidak tersedia: ${describe(e)}")
            inputManager = null
            injectMethod = null
            setDisplayIdMethod = null
        }
        if (inputManager != null) {
            DiagLog.ok("Shell", "hidden input API siap (injectInputEvent + setDisplayId)")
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
        return try {
            createDisplayInner(surface, width, height, density)
        } catch (e: Throwable) {
            DiagLog.error("Display", "createDisplay UNCAUGHT: ${describe(e)}")
            ERR_PREFIX + describe(e)
        }
    }

    private fun createDisplayInner(surface: Surface, width: Int, height: Int, density: Int): String {
        if (!surface.isValid) return ERR_PREFIX + "Surface tidak valid"
        if (width <= 0 || height <= 0 || density <= 0) {
            return ERR_PREFIX + "Ukuran tidak valid: ${width}x${height} @$density"
        }
        val callId = callCounter.incrementAndGet()
        DiagLog.info("Display", "[$callId] createDisplay: ${width}x${height}@$density surface=${surface.isValid}")
        val ladder = displayFlagsLadder()
        var lastError = "unknown"
        if (manager != null && createMethod != null) {
            DiagLog.info("Display", "[$callId] jalur hidden tersedia, ${ladder.size} kombinasi flag")
            for (flags in ladder) {
                DiagLog.info("Display", "[$callId] coba hidden flags=0x${flags.toString(16)}")
                try {
                    val id = createViaHiddenApi(surface, width, height, density, flags, callId)
                    DiagLog.info("Display", "[$callId] hidden invoke selesai, id=$id")
                    if (id != null && id >= 0) {
                        DiagLog.ok("Display", "hidden create sukses id=$id flags=0x${flags.toString(16)}")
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
                    DiagLog.error("Display", lastError)
                } catch (e: Throwable) {
                    lastError = "hidden flags=0x${flags.toString(16)}: ${describe(e)}"
                    DiagLog.error("Display", "hidden create gagal: $lastError")
                }
            }
        }
        DiagLog.info("Display", "[$callId] jalur hidden selesai tanpa sukses, coba API publik")
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        for (flags in ladder) {
            try {
                val vd = dm.createVirtualDisplay("vdt-app", width, height, density, surface, flags)
                if (vd != null) {
                    val id = vd.display.displayId
                    displays[id] = DisplayEntry(Any(), Binder(), vd, width, height, density)
                    DiagLog.ok("Display", "public create sukses id=$id flags=0x${flags.toString(16)}")
                    return OK_PREFIX + id
                }
                lastError = "public flags=0x${flags.toString(16)}: returned null"
                DiagLog.error("Display", lastError)
            } catch (e: Throwable) {
                lastError = "public flags=0x${flags.toString(16)}: ${describe(e)}"
                DiagLog.error("Display", "public create gagal: $lastError")
            }
        }
        DiagLog.error("Display", "createDisplay GAGAL SEMUA jalur: $lastError")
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
    private val callCounter = java.util.concurrent.atomic.AtomicLong(0)

    private fun createViaHiddenApi(surface: Surface, width: Int, height: Int, density: Int, flags: Int, callId: Long): Int? {
        DiagLog.info("Display", "[$callId] hidden step 1: load Builder class")
        val builderType = Class.forName("$HIDDEN_CONFIG\$Builder")
        val builder = builderType
            .getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("vdt-app", width, height, density)
        DiagLog.info("Display", "[$callId] hidden step 2: builder ok")
        builderType.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        DiagLog.info("Display", "[$callId] hidden step 3: surface ok")
        builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
        DiagLog.info("Display", "[$callId] hidden step 4: flags ok")
        val config = builderType.getMethod("build").invoke(builder)
        DiagLog.info("Display", "[$callId] hidden step 5: config built")

        val proxyBinder: IBinder = Binder()
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            callbackType!!.classLoader,
            arrayOf(callbackType),
            CallbackHandler(proxyBinder)
        )
        DiagLog.info("Display", "[$callId] hidden step 6: callback proxy ok")
        val args = createMethod!!.parameterTypes.map { type ->
            when {
                configType!!.isAssignableFrom(type) -> config
                callbackType!!.isAssignableFrom(type) -> proxy
                else -> defaultArgument(type)
            }
        }
        DiagLog.info("Display", "[$callId] hidden step 7: invoke IDisplayManager.createVirtualDisplay")
        val result = createMethod!!.invoke(manager, *args.toTypedArray())
        DiagLog.info("Display", "[$callId] hidden step 8: invoke kembali, result=$result")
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
        val now = android.os.SystemClock.elapsedRealtime()
        val last = resizeLogAt[displayId] ?: 0L
        if (now - last > 500L) {
            resizeLogAt[displayId] = now
            DiagLog.info("Display", "resizeDisplay: id=$displayId -> ${width}x${height}@$density")
        }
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
        val component = intent.component?.flattenToString()
            ?: return ERR_PREFIX + "intent tanpa component"
        DiagLog.info("Launch", "launchApp: id=$displayId -> $component (via am start)")
        return try {
            val started = amStart(displayId, component)
            val output = started.first
            val code = started.second
            DiagLog.info("Launch", "am start exit=$code: ${output.take(200)}")
            val errorLine = output.lineSequence()
                .firstOrNull { it.contains("Error") || it.contains("Exception") }
            if (code != 0 || errorLine != null) {
                DiagLog.error("Launch", "am start gagal di display $displayId: ${errorLine ?: output.take(120)}")
                ERR_PREFIX + (errorLine ?: "am start exit=$code")
            } else {
                verifyLaunch(displayId, component)
                DiagLog.ok("Launch", "$component diluncurkan di display $displayId")
                OK_PREFIX + displayId
            }
        } catch (e: Throwable) {
            DiagLog.error("Launch", "launch di display $displayId gagal: ${describe(e)}")
            ERR_PREFIX + describe(e)
        }
    }

    private fun amStart(displayId: Int, component: String): Pair<String, Int> {
        val withMode = runAm(displayId, component, true)
        if (withMode.second != 0 && withMode.first.contains("Unknown option")) {
            DiagLog.info("Launch", "am start tanpa --windowingMode (opsi tidak dikenal)")
            return runAm(displayId, component, false)
        }
        return withMode
    }

    private fun runAm(displayId: Int, component: String, withWindowingMode: Boolean): Pair<String, Int> {
        val cmd = mutableListOf(
            "am", "start", "--display", displayId.toString(), "--activity-clear-task"
        )
        if (withWindowingMode) {
            cmd += listOf("--windowingMode", "1")
        }
        cmd += listOf("-n", component)
        val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        val code = process.waitFor()
        return Pair(output, code)
    }

    private fun taskInfos(atm: Any): List<Any> {
        return try {
            @Suppress("UNCHECKED_CAST")
            atm.javaClass.getMethod("getTasks", Int::class.javaPrimitiveType)
                .invoke(atm, 30) as List<Any>
        } catch (e: Throwable) {
            @Suppress("UNCHECKED_CAST")
            atm.javaClass.getMethod("getAllRootTaskInfos").invoke(atm) as List<Any>
        }
    }

    private fun infoInt(info: Any, getter: String, field: String): Int {
        try {
            return info.javaClass.getMethod(getter).invoke(info) as Int
        } catch (e: Throwable) {
            try {
                return info.javaClass.getField(field).getInt(info)
            } catch (e2: Throwable) {
                return Int.MIN_VALUE
            }
        }
    }

    private fun taskToken(task: Any): Any? {
        for (name in listOf("getWindowContainerToken", "getToken")) {
            try {
                return task.javaClass.getMethod(name).invoke(task)
            } catch (e: Throwable) {
            }
        }
        for (name in listOf("token", "mToken")) {
            try {
                return task.javaClass.getField(name).get(task)
            } catch (e: Throwable) {
            }
        }
        return null
    }

    private fun applyFullscreen(task: Any): Boolean {
        return try {
            val token = taskToken(task)
            if (token == null) {
                DiagLog.error("Launch", "forceFullscreen: token task tidak ditemukan di ${task.javaClass.simpleName}")
                return false
            }
            DiagLog.info("Launch", "forceFullscreen: token=${token.javaClass.simpleName}")
            val wctClass = Class.forName("android.window.WindowContainerTransaction")
            val wct = wctClass.getDeclaredConstructor().newInstance()
            wctClass.getMethod("setWindowingMode", token.javaClass, Int::class.javaPrimitiveType)
                .invoke(wct, token, WINDOWING_MODE_FULLSCREEN)
            Class.forName("android.window.WindowOrganizer")
                .getMethod("applyTransaction", wctClass)
                .invoke(null, wct)
            true
        } catch (e: Throwable) {
            DiagLog.error("Launch", "forceFullscreen apply gagal: ${describe(e)}")
            false
        }
    }

    private fun verifyLaunch(displayId: Int, component: String) {
        val atm = try {
            Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        } catch (e: Throwable) {
            DiagLog.error("Launch", "verifyLaunch: ActivityTaskManager.getService gagal: ${describe(e)}")
            return
        }
        val packageName = component.substringBefore('/')
        if (!waitForTask(atm, displayId, component)) {
            DiagLog.info("Launch", "task $packageName tidak mendarat di display $displayId — hapus task lama lalu luncur ulang")
            removePackageTasks(atm, packageName)
            val second = amStart(displayId, component)
            DiagLog.info("Launch", "am start ulang exit=${second.second}: ${second.first.take(200)}")
            waitForTask(atm, displayId, component)
        }
    }

    private fun waitForTask(atm: Any, displayId: Int, component: String): Boolean {
        for (attempt in 1..6) {
            val task = taskInfos(atm).lastOrNull {
                infoInt(it, "getDisplayId", "displayId") == displayId
            }
            if (task == null) {
                Thread.sleep(250)
                continue
            }
            val taskId = infoInt(task, "getTaskId", "taskId")
            val mode = infoInt(task, "getWindowingMode", "windowingMode")
            if (mode == WINDOWING_MODE_FULLSCREEN) {
                DiagLog.ok("Launch", "BERHASIL: $component berjalan di dalam jendela (display=$displayId task=$taskId windowingMode=fullscreen)")
                return true
            }
            DiagLog.info("Launch", "forceFullscreen: $component paksa fullscreen (mode=$mode, percobaan $attempt)")
            if (applyFullscreen(task)) {
                Thread.sleep(250)
                val after = taskInfos(atm).lastOrNull {
                    infoInt(it, "getDisplayId", "displayId") == displayId
                }?.let { infoInt(it, "getWindowingMode", "windowingMode") }
                if (after == WINDOWING_MODE_FULLSCREEN) {
                    DiagLog.ok("Launch", "BERHASIL: $component berjalan di dalam jendela (display=$displayId task=$taskId windowingMode=fullscreen, freeform AOSP dimatikan)")
                } else {
                    DiagLog.error("Launch", "GAGAL: mode task masih $after — aplikasi mungkin tidak tampil benar di jendela")
                }
                return true
            }
            Thread.sleep(250)
        }
        DiagLog.error("Launch", "GAGAL: $component tidak mendarat di display $displayId setelah 6 percobaan")
        return false
    }

    private fun removePackageTasks(atm: Any, packageName: String) {
        runCatching {
            val removeTask = atm.javaClass.methods.firstOrNull {
                it.name == "removeTask" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (removeTask == null) {
                DiagLog.error("Launch", "ActivityTaskManager.removeTask tidak tersedia")
                return
            }
            val matching = taskInfos(atm).filter { taskPackage(it) == packageName }
            for (task in matching) {
                val taskId = infoInt(task, "getTaskId", "taskId")
                if (taskId != Int.MIN_VALUE) {
                    val removed = removeTask.invoke(atm, taskId)
                    val onDisplay = infoInt(task, "getDisplayId", "displayId")
                    DiagLog.info("Launch", "task lama $taskId display=$onDisplay removeTask=$removed")
                }
            }
            if (matching.isNotEmpty()) {
                Thread.sleep(500)
            }
        }.onFailure {
            DiagLog.error("Launch", "hapus task lama gagal: ${describe(it)}")
        }
    }

    override fun injectTouch(event: MotionEvent, displayId: Int): String {
        if (inputManager == null || injectMethod == null || setDisplayIdMethod == null) {
            return ERR_PREFIX + "hidden input API tidak tersedia"
        }
        return try {
            setDisplayIdMethod!!.invoke(event, displayId)
            val accepted = injectMethod!!.invoke(inputManager, event, INJECT_WAIT_FOR_RESULT) as Boolean
            if (accepted) {
                OK_PREFIX + displayId
            } else {
                DiagLog.error("Input", "inject ditolak InputDispatcher (display=$displayId action=${event.actionMasked})")
                ERR_PREFIX + "event ditolak InputDispatcher"
            }
        } catch (e: Throwable) {
            DiagLog.error("Input", "inject gagal: ${describe(e)}")
            ERR_PREFIX + describe(e)
        }
    }

    override fun runShell(cmd: Array<String>): Int {
        DiagLog.info("Shell", "runShell: ${cmd.joinToString(" ")}")
        return try {
            val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val code = process.waitFor()
            DiagLog.info("Shell", "runShell selesai: exit=$code")
            code
        } catch (e: Throwable) {
            DiagLog.error("Shell", "runShell gagal: ${describe(e)}")
            -1
        }
    }

    override fun getDiagLogs(): String = DiagLog.snapshot()

    override fun clearDiagLogs() {
        DiagLog.clear()
    }

    override fun ping(): String =
        "$SERVICE_VERSION_TAG|uid=${android.os.Process.myUid()}|pid=${android.os.Process.myPid()}|entries=${DiagLog.count()}|displays=${displays.size}"

    override fun closeDisplay(displayId: Int, packageName: String) {
        DiagLog.info("Window", "closeDisplay: id=$displayId package=$packageName")
        if (packageName.isNotBlank()) {
            runCatching {
                val atm = Class.forName("android.app.ActivityTaskManager")
                    .getMethod("getService").invoke(null)
                val removeTask = atm.javaClass.methods.firstOrNull {
                    it.name == "removeTask" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
                }
                if (removeTask == null) {
                    DiagLog.error("Window", "ActivityTaskManager.removeTask tidak tersedia")
                } else {
                    val matching = taskInfos(atm).filter { task ->
                        infoInt(task, "getDisplayId", "displayId") == displayId &&
                            taskPackage(task) == packageName
                    }
                    for (task in matching) {
                        val taskId = infoInt(task, "getTaskId", "taskId")
                        if (taskId != Int.MIN_VALUE) {
                            val removed = removeTask.invoke(atm, taskId)
                            DiagLog.info("Window", "task $taskId package=$packageName removeTask=$removed")
                        }
                    }
                    if (matching.isNotEmpty()) {
                        Thread.sleep(700)
                    }
                }
            }.onFailure {
                DiagLog.error("Window", "cleanup task gagal: " + describe(it))
            }
        }
        releaseDisplay(displayId)
    }

    private fun taskPackage(task: Any): String? {
        for (name in listOf("getTopActivity", "getBaseActivity")) {
            try {
                val component = task.javaClass.getMethod(name).invoke(task) as? android.content.ComponentName
                if (component != null) return component.packageName
            } catch (_: Throwable) {}
        }
        for (name in listOf("topActivity", "baseActivity")) {
            try {
                val component = task.javaClass.getField(name).get(task) as? android.content.ComponentName
                if (component != null) return component.packageName
            } catch (_: Throwable) {}
        }
        return null
    }

    override fun releaseDisplay(displayId: Int) {
        val entry = displays.remove(displayId) ?: return
        DiagLog.info("Display", "releaseDisplay: id=$displayId")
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
        savedForceDesktopMode?.let {
            if (settingsPut("force_desktop_mode_on_external_displays", it)) {
                DiagLog.ok("Shell", "force_desktop_mode_on_external_displays dipulihkan ke $it")
            }
        }
        savedEnableFreeform?.let {
            if (it != "null") settingsPut("enable_freeform_support", it)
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
        const val SERVICE_VERSION_TAG = "v15"
        private const val WINDOWING_MODE_FULLSCREEN = 1
    }
}
