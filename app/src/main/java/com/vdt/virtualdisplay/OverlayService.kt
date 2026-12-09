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
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class OverlayService : Service(), SurfaceHolder.Callback, SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        const val ACTION_STOP = "com.vdt.virtualdisplay.STOP"
        private const val CHANNEL_ID = "vdt_mirror"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var isRunning = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private var root: FrameLayout? = null
    private var surfaceView: SurfaceView? = null
    private var panelWindow: View? = null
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
            pendingSurface?.let { createMirror(it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mirrorService = null
            activeSurface = null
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
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
        destroyMirror()
        root?.let { view ->
            try { windowManager.removeView(view) } catch (_: Throwable) {}
        }
        panelWindow?.let { view ->
            try { windowManager.removeView(view) } catch (_: Throwable) {}
        }
        inputWindow?.let { view ->
            try { windowManager.removeView(view) } catch (_: Throwable) {}
        }
        root = null
        surfaceView = null
        panelWindow = null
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

    private fun ensureOverlayView() {
        if (root != null) return
        val container = FrameLayout(this)
        val sv = SurfaceView(this).apply {
            holder.setFormat(PixelFormat.OPAQUE)
            holder.addCallback(this@OverlayService)
            setZOrderOnTop(false)
            setSecure(true)
        }
        container.addView(
            sv,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val renderParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )

        val panelView = LayoutInflater
            .from(android.view.ContextThemeWrapper(this, R.style.Theme_VDT))
            .inflate(R.layout.overlay_panel, null, false)
        setupPanel(panelView)
        val panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
        }

        val inputView = View(this).apply {
            setOnTouchListener { _, event -> forwardPreviewTouch(event) }
            visibility = View.GONE
        }
        val inputParams = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
        }

        root = container
        surfaceView = sv
        inputWindow = inputView
        inputWindowParams = inputParams
        panelWindow = panelView
        windowManager.addView(container, renderParams)
        windowManager.addView(inputView, inputParams)
        windowManager.addView(panelView, panelParams)
        container.post { updateViewport() }
    }

    private fun setupPanel(panelView: View) {
        val dragHandle = panelView.findViewById<TextView>(R.id.panelDrag)
        var downRawX = 0f
        var downRawY = 0f
        var startTransX = 0f
        var startTransY = 0f
        dragHandle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransX = v.translationX
                    startTransY = v.translationY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    v.translationX = startTransX + event.rawX - downRawX
                    v.translationY = startTransY + event.rawY - downRawY
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        val seekScaleW = panelView.findViewById<SeekBar>(R.id.panelSeekScaleW)
        val seekScaleH = panelView.findViewById<SeekBar>(R.id.panelSeekScaleH)
        val seekOffsetX = panelView.findViewById<SeekBar>(R.id.panelSeekOffsetX)
        val seekOffsetY = panelView.findViewById<SeekBar>(R.id.panelSeekOffsetY)
        seekScaleW.progress = scaleToProgress(Prefs.scaleW(this))
        seekScaleH.progress = scaleToProgress(Prefs.scaleH(this))
        seekOffsetX.progress = offsetToProgress(Prefs.offsetX(this))
        seekOffsetY.progress = offsetToProgress(Prefs.offsetY(this))
        seekScaleW.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(this, progressToScale(progress), Prefs.scaleH(this), Prefs.offsetX(this), Prefs.offsetY(this))
        })
        seekScaleH.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(this, Prefs.scaleW(this), progressToScale(progress), Prefs.offsetX(this), Prefs.offsetY(this))
        })
        seekOffsetX.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(this, Prefs.scaleW(this), Prefs.scaleH(this), progressToOffset(progress), Prefs.offsetY(this))
        })
        seekOffsetY.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(this, Prefs.scaleW(this), Prefs.scaleH(this), Prefs.offsetX(this), progressToOffset(progress))
        })
        panelView.findViewById<Button>(R.id.panelClose).setOnClickListener { stopSelf() }
    }

    private inline fun prefSeekListener(crossinline onProgress: (Int) -> Unit): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onProgress(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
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
        inputW = realW
        inputH = realH
        val defaultDensity = metrics.densityDpi.coerceAtLeast(1)
        return if (Prefs.mode(this) == Prefs.MODE_CUSTOM) {
            Triple(
                Prefs.customWidth(this, realW),
                Prefs.customHeight(this, realH),
                Prefs.density(this, defaultDensity)
            )
        } else {
            Triple(realW, realH, defaultDensity)
        }
    }

    private fun startMirror(surface: Surface) {
        if (!surface.isValid) return
        if (activeSurface === surface && mirrorService != null) return
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        pendingSurface = surface
        if (mirrorService == null) bindMirrorService() else createMirror(surface)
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
            }
        }
        mainHandler.postDelayed(mirrorBindTimeout!!, 8000)
    }

    private var mirrorBindTimeout: Runnable? = null

    private fun createMirror(surface: Surface) {
        val service = mirrorService ?: return
        if (!surface.isValid) return
        val result = try {
            service.createMirror(surface, srcW, srcH, density)
        } catch (e: Throwable) {
            e.message ?: (e.javaClass.simpleName + " (IPC)")
        }
        if (result == "OK") {
            activeSurface = surface
            inputWindow?.visibility = View.VISIBLE
            mainHandler.post { applyLayout() }
        } else {
            activeSurface = null
            Toast.makeText(this, "Virtual display gagal: " + result, Toast.LENGTH_LONG).show()
        }
    }

    private fun destroyMirror() {
        mirrorBindTimeout?.let { mainHandler.removeCallbacks(it) }
        mirrorBindTimeout = null
        try { mirrorService?.destroy() } catch (_: Throwable) {}
        userServiceArgs?.let {
            try { Shizuku.unbindUserService(it, connection, true) } catch (_: Throwable) {}
        }
        mirrorService = null
        userServiceArgs = null
        activeSurface = null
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
            windowManager.updateViewLayout(input, params)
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
            service.injectTouch(action, mappedX, mappedY, downTime, event.eventTime)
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
