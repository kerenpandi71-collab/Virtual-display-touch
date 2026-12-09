package com.vdt.virtualdisplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import rikka.shizuku.Shizuku

class OverlayService : Service(), SurfaceHolder.Callback, SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        private const val SESSION_PREFS = "vdt_session"
        private const val KEY_OVERLAY_SPEC = "overlay_display_spec"
        private const val DISPLAY_TYPE_OVERLAY = 4

        const val ACTION_STOP = "com.vdt.virtualdisplay.STOP"
        private const val CHANNEL_ID = "vdt_mirror"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var isRunning = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var assistantBubble: AssistantBubble? = null
    private var surfaceView: SurfaceView? = null
    private var inputWindow: View? = null
    private var inputWindowParams: WindowManager.LayoutParams? = null
    private var touchDownTime = 0L
    private var touchInjectionWarningShown = false

    private var mirrorService: IVirtualDisplayService? = null
    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var pendingSurface: Surface? = null
    private var activeSurface: Surface? = null

    private var srcW = 0
    private var srcH = 0
    private var inputW = 0
    private var inputH = 0
    private var density = 0
    private var dstW = 0
    private var dstH = 0

    private val connection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            mirrorBindTimeout?.let { mainHandler.removeCallbacks(it) }
            mirrorBindTimeout = null
            mirrorService = IVirtualDisplayService.Stub.asInterface(binder)
            pendingSurface?.let { requestOverlayDisplay(it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mirrorService = null
            activeSurface = null
            mainHandler.post { stopSelf() }
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mainHandler.post {
            mirrorService = null
            activeSurface = null
            Toast.makeText(this, R.string.shizuku_status_idle, Toast.LENGTH_SHORT).show()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startAsForeground()
        Prefs.get(this).registerOnSharedPreferenceChangeListener(this)
        Shizuku.addBinderDeadListener(binderDeadListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureOverlayView()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(this)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        assistantBubble?.dismiss()
        assistantBubble = null
        inputWindow?.let { view -> VdtAccessibilityService.removeOverlay(view) }
        root?.let { view -> VdtAccessibilityService.removeOverlay(view) }
        destroyMirror()
        root = null
        surfaceView = null
        inputWindow = null
        inputWindowParams = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun startAsForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notification_title), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.btn_stop), stopIntent)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureOverlayView(attempt: Int = 0) {
        if (root != null) {
            showAssistantBubble()
            return
        }
        if (!VdtAccessibilityService.isConnected()) {
            if (attempt < 24) {
                mainHandler.postDelayed({ ensureOverlayView(attempt + 1) }, 250L)
            } else {
                Toast.makeText(this, R.string.accessibility_service_not_connected, Toast.LENGTH_LONG).show()
                stopSelf()
            }
            return
        }
        val container = FrameLayout(this)
        val sv = SurfaceView(this).apply {
            holder.setFormat(PixelFormat.OPAQUE)
            holder.addCallback(this@OverlayService)
            setZOrderOnTop(false)
        }
        container.addView(
            sv,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val renderParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        val inputView = View(this).apply {
            setOnTouchListener { _, event -> forwardPreviewTouch(event) }
            visibility = View.GONE
        }
        val inputParams = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
        }

        root = container
        surfaceView = sv
        inputWindow = inputView
        inputWindowParams = inputParams
        if (!VdtAccessibilityService.addOverlay(container, renderParams)) {
            root = null
            surfaceView = null
            inputWindow = null
            inputWindowParams = null
            Toast.makeText(this, R.string.accessibility_service_not_connected, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        if (!VdtAccessibilityService.addOverlay(inputView, inputParams)) {
            VdtAccessibilityService.removeOverlay(container)
            root = null
            surfaceView = null
            inputWindow = null
            inputWindowParams = null
            stopSelf()
            return
        }
        container.post { updateViewport() }
        showAssistantBubble()
    }

    private fun showAssistantBubble() {
        if (assistantBubble != null) return
        val serviceContext = VdtAccessibilityService.serviceContext() ?: return
        val wm = VdtAccessibilityService.windowManager() ?: return
        assistantBubble = AssistantBubble(
            serviceContext,
            wm,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        ) { stopSelf() }.also { it.show() }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        mainHandler.post { applyLayout() }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        configureSurface(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val (wantedW, wantedH, wantedDensity) = resolveSourceSize()
        if (wantedW <= 0 || wantedH <= 0 || wantedDensity <= 0) {
            Toast.makeText(this, "Resolusi sumber tidak valid", Toast.LENGTH_LONG).show()
            return
        }
        srcW = wantedW
        srcH = wantedH
        density = wantedDensity
        if (width != srcW || height != srcH) {
            holder.setFixedSize(srcW, srcH)
            return
        }
        updateViewport()
        startMirror(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        inputWindow?.visibility = View.GONE
        activeSurface = null
        pendingSurface = null
        destroyMirror()
    }

    private fun configureSurface(holder: SurfaceHolder) {
        val (w, h, dpi) = resolveSourceSize()
        if (w > 0 && h > 0 && dpi > 0) {
            srcW = w
            srcH = h
            density = dpi
            holder.setFixedSize(w, h)
        }
    }

    private fun updateViewport() {
        val container = root ?: return
        val real = android.graphics.Point()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(real)
        dstW = container.width.takeIf { it > 0 } ?: real.x
        dstH = container.height.takeIf { it > 0 } ?: real.y
        applyLayout()
    }

    private fun resolveSourceSize(): Triple<Int, Int, Int> {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val point = android.graphics.Point()
        dm.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(point)
        val metrics = resources.displayMetrics
        val realW = point.x.takeIf { it > 0 } ?: metrics.widthPixels
        val realH = point.y.takeIf { it > 0 } ?: metrics.heightPixels
        val defaultDensity = metrics.densityDpi.coerceAtLeast(1)
        val resolved = if (Prefs.mode(this) == Prefs.MODE_CUSTOM) {
            Triple(
                Prefs.customWidth(this, realW),
                Prefs.customHeight(this, realH),
                Prefs.density(this, defaultDensity)
            )
        } else {
            Triple(realW, realH, defaultDensity)
        }
        inputW = resolved.first
        inputH = resolved.second
        return resolved
    }

    private fun startMirror(surface: Surface) {
        if (!surface.isValid) return
        if (activeSurface === surface && mirrorService != null) return
        if (pendingSurface === surface && (mirrorService != null || mirrorBindTimeout != null)) return
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        displayIdsBeforeRequest = (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .displays.mapTo(mutableSetOf()) { it.displayId }
        pendingSurface = surface
        if (mirrorService == null) bindMirrorService() else requestOverlayDisplay(surface)
    }

    private fun bindMirrorService() {
        if (!ShizukuHelper.binderAlive() || mirrorBindTimeout != null) return
        if (userServiceArgs == null) userServiceArgs = ShizukuHelper.userServiceArgs(this)
        try {
            Shizuku.bindUserService(userServiceArgs!!, connection)
        } catch (e: Throwable) {
            Toast.makeText(this, e.message ?: "bind failed", Toast.LENGTH_LONG).show()
            return
        }
        mirrorBindTimeout = Runnable {
            mirrorBindTimeout = null
            if (mirrorService == null && pendingSurface != null) {
                Toast.makeText(this, "Shizuku service tidak merespons", Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }
        mainHandler.postDelayed(mirrorBindTimeout!!, 8000)
    }

    private var mirrorBindTimeout: Runnable? = null
    private var overlayDisplaySpec: String? = null
    private var sourceDisplayId = -1
    private var displayIdsBeforeRequest: Set<Int> = emptySet()
    private var displayPoll: Runnable? = null

    private fun requestOverlayDisplay(surface: Surface) {
        val service = mirrorService ?: return
        if (!surface.isValid) return
        val staleSpec = getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).getString(KEY_OVERLAY_SPEC, null)
        if (!staleSpec.isNullOrBlank()) runCatching { service.releaseOverlayDisplay(staleSpec) }
        val spec = try {
            service.requestOverlayDisplay(srcW, srcH, density)
        } catch (e: Throwable) {
            "ERROR: " + (e.message ?: e.javaClass.simpleName)
        }
        if (spec.startsWith("ERROR:")) {
            Toast.makeText(this, "Gagal membuat system overlay display: " + spec.removePrefix("ERROR:").trim(), Toast.LENGTH_LONG).show()
            destroyMirror()
            stopSelf()
            return
        }
        overlayDisplaySpec = spec
        getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).edit().putString(KEY_OVERLAY_SPEC, spec).apply()
        waitForOverlayDisplay(surface, 0)
    }

    private fun waitForOverlayDisplay(surface: Surface, attempt: Int) {
        if (!surface.isValid || pendingSurface !== surface) return
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val source = dm.displays.firstOrNull { display ->
            display.displayId != Display.DEFAULT_DISPLAY &&
                display.displayId !in displayIdsBeforeRequest &&
                runCatching {
                    Display::class.java.getMethod("getType").invoke(display) as Int == DISPLAY_TYPE_OVERLAY
                }.getOrDefault(false)
        }
        if (source != null) {
            sourceDisplayId = source.displayId
            createMirror(surface, source.displayId)
            return
        }
        if (attempt >= 50) {
            Toast.makeText(this, R.string.overlay_display_timeout, Toast.LENGTH_LONG).show()
            destroyMirror()
            stopSelf()
            return
        }
        val next = Runnable { waitForOverlayDisplay(surface, attempt + 1) }
        displayPoll = next
        mainHandler.postDelayed(next, 100L)
    }

    private fun createMirror(surface: Surface, displayId: Int) {
        val service = mirrorService ?: return
        if (!surface.isValid) return
        val result = try {
            service.createMirror(surface, srcW, srcH, density, displayId)
        } catch (e: Throwable) {
            e.message ?: (e.javaClass.simpleName + " (IPC)")
        }
        if (result == "OK") {
            activeSurface = surface
            inputWindow?.visibility = View.VISIBLE
            mainHandler.post { applyLayout() }
        } else {
            activeSurface = null
            Toast.makeText(this, "Mirror display gagal: " + result, Toast.LENGTH_LONG).show()
            destroyMirror()
            stopSelf()
        }
    }

    private fun destroyMirror() {
        displayPoll?.let { mainHandler.removeCallbacks(it) }
        displayPoll = null
        mirrorBindTimeout?.let { mainHandler.removeCallbacks(it) }
        mirrorBindTimeout = null
        try { mirrorService?.destroy() } catch (_: Throwable) {}
        val specToRelease = overlayDisplaySpec
            ?: getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).getString(KEY_OVERLAY_SPEC, null)
        var sourceDisplayReleased = specToRelease.isNullOrBlank()
        if (!specToRelease.isNullOrBlank() && mirrorService != null) {
            sourceDisplayReleased = runCatching {
                mirrorService?.releaseOverlayDisplay(specToRelease)
                true
            }.getOrDefault(false)
        }
        if (sourceDisplayReleased) {
            getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).edit().remove(KEY_OVERLAY_SPEC).apply()
            overlayDisplaySpec = null
        } else {
            overlayDisplaySpec = specToRelease
        }
        sourceDisplayId = -1
        userServiceArgs?.let {
            try { Shizuku.unbindUserService(it, connection, true) } catch (_: Throwable) {}
        }
        mirrorService = null
        userServiceArgs = null
        activeSurface = null
        pendingSurface = null
        inputWindow?.visibility = View.GONE
    }

    private fun applyLayout() {
        val sv = surfaceView ?: return
        if (dstW <= 0 || dstH <= 0 || srcW <= 0 || srcH <= 0) return
        val out = FloatArray(4)
        NativeBridge.computeLayout(
            srcW, srcH, dstW, dstH, 0,
            Prefs.scaleW(this), Prefs.scaleH(this),
            Prefs.offsetX(this), Prefs.offsetY(this),
            out
        )
        val params = sv.layoutParams as? FrameLayout.LayoutParams ?: return
        val width = out[0].toInt().coerceAtLeast(1)
        val height = out[1].toInt().coerceAtLeast(1)
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            sv.layoutParams = params
        }
        sv.translationX = out[2]
        sv.translationY = out[3]
        sv.post { updateInputWindowBounds() }
    }

    private fun updateInputWindowBounds() {
        val sv = surfaceView ?: return
        val input = inputWindow ?: return
        val params = inputWindowParams ?: return
        if (sv.width <= 0 || sv.height <= 0) return
        val location = IntArray(2)
        sv.getLocationOnScreen(location)
        params.x = location[0]
        params.y = location[1]
        params.width = sv.width
        params.height = sv.height
        try {
            VdtAccessibilityService.updateOverlay(input, params)
        } catch (_: Throwable) {
        }
    }

    private fun forwardPreviewTouch(event: MotionEvent): Boolean {
        val service = mirrorService ?: return true
        val sv = surfaceView ?: return true
        if (inputW <= 0 || inputH <= 0 || sv.width <= 0 || sv.height <= 0) return true
        if (event.pointerCount > 1) return true

        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> event.actionMasked
            else -> return true
        }
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = event.downTime
        val location = IntArray(2)
        sv.getLocationOnScreen(location)
        val mappedX = ((event.rawX - location[0]) * inputW / sv.width)
            .coerceIn(0f, (inputW - 1).toFloat())
        val mappedY = ((event.rawY - location[1]) * inputH / sv.height)
            .coerceIn(0f, (inputH - 1).toFloat())
        val downTime = if (touchDownTime > 0L) touchDownTime else event.downTime
        val injected = try {
            service.injectTouch(action, mappedX, mappedY, downTime, event.eventTime, sourceDisplayId)
        } catch (_: Throwable) {
            false
        }
        if (!injected && !touchInjectionWarningShown) {
            touchInjectionWarningShown = true
            Toast.makeText(this, "Input injection ditolak oleh sistem", Toast.LENGTH_LONG).show()
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touchDownTime = 0L
        }
        return true
    }

    private fun scaleToProgress(scale: Float): Int = ((scale - 0.5f) * 100f).toInt().coerceIn(0, 100)
    private fun progressToScale(progress: Int): Float = 0.5f + progress / 100f
    private fun offsetToProgress(offset: Float): Int = ((offset + 1f) * 100f).toInt().coerceIn(0, 200)
    private fun progressToOffset(progress: Int): Float = (progress - 100) / 100f
}
