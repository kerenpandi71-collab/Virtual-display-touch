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
import android.util.DisplayMetrics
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
    private var panel: View? = null

    private var mirrorService: IVirtualDisplayService? = null
    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var pendingSurface: Surface? = null

    private var srcW = 0
    private var srcH = 0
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
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mainHandler.post {
            mirrorService = null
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
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(this)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        destroyMirror()
        root?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        root = null
        surfaceView = null
        panel = null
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
        val sv = SurfaceView(this)
        sv.holder.setFormat(PixelFormat.TRANSLUCENT)
        sv.holder.addCallback(this)
        sv.setZOrderOnTop(true)
        container.addView(
            sv,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val panelView = LayoutInflater
            .from(android.view.ContextThemeWrapper(this, R.style.Theme_VDT))
            .inflate(R.layout.overlay_panel, container, false)
        container.addView(
            panelView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        )
        setupPanel(panelView)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        root = container
        surfaceView = sv
        panel = panelView
        windowManager.addView(container, params)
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
            Prefs.setScaleAndOffsets(
                this,
                progressToScale(progress),
                Prefs.scaleH(this),
                Prefs.offsetX(this),
                Prefs.offsetY(this)
            )
        })
        seekScaleH.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                progressToScale(progress),
                Prefs.offsetX(this),
                Prefs.offsetY(this)
            )
        })
        seekOffsetX.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                Prefs.scaleH(this),
                progressToOffset(progress),
                Prefs.offsetY(this)
            )
        })
        seekOffsetY.setOnSeekBarChangeListener(prefSeekListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                Prefs.scaleH(this),
                Prefs.offsetX(this),
                progressToOffset(progress)
            )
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

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        dstW = width
        dstH = height
        startMirror(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        destroyMirror()
        pendingSurface = null
    }

    private fun resolveSourceSize(): Triple<Int, Int, Int> {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val point = android.graphics.Point()
        display?.getRealSize(point)
        val metrics: DisplayMetrics = resources.displayMetrics
        val defaultDensity = metrics.densityDpi
        return if (Prefs.mode(this) == Prefs.MODE_CUSTOM) {
            val w = Prefs.customWidth(this, point.x)
            val h = Prefs.customHeight(this, point.y)
            Triple(w, h, Prefs.density(this, defaultDensity))
        } else {
            Triple(point.x, point.y, defaultDensity)
        }
    }

    private fun startMirror(surface: Surface) {
        if (!surface.isValid) return
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        val (w, h, dpi) = resolveSourceSize()
        srcW = w
        srcH = h
        density = dpi
        pendingSurface = surface
        if (mirrorService == null) {
            bindMirrorService()
        } else {
            createMirror(surface)
        }
    }

    private fun bindMirrorService() {
        if (!ShizukuHelper.binderAlive()) return
        if (mirrorBindTimeout != null) return
        if (userServiceArgs == null) {
            userServiceArgs = ShizukuHelper.userServiceArgs(this)
        }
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
        val result = try {
            service.createMirror(surface, srcW, srcH, density)
        } catch (e: Throwable) {
            e.message ?: (e.javaClass.simpleName + " (IPC)")
        }
        if (result != "OK") {
            Toast.makeText(this, "Virtual display gagal: $result", Toast.LENGTH_LONG).show()
        }
        mainHandler.post { applyLayout() }
    }

    private fun destroyMirror() {
        mirrorBindTimeout?.let { mainHandler.removeCallbacks(it) }
        mirrorBindTimeout = null
        try {
            mirrorService?.destroy()
        } catch (_: Throwable) {
        }
        userServiceArgs?.let {
            try {
                Shizuku.unbindUserService(it, connection, true)
            } catch (_: Throwable) {
            }
        }
        mirrorService = null
        userServiceArgs = null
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
        sv.layoutParams = FrameLayout.LayoutParams(out[0].toInt(), out[1].toInt())
        sv.translationX = out[2]
        sv.translationY = out[3]
        root?.requestLayout()
    }

    private fun scaleToProgress(scale: Float): Int = ((scale - 0.5f) * 100f).toInt().coerceIn(0, 100)

    private fun progressToScale(progress: Int): Float = 0.5f + progress / 100f

    private fun offsetToProgress(offset: Float): Int = ((offset + 1f) * 100f).toInt().coerceIn(0, 200)

    private fun progressToOffset(progress: Int): Float = (progress - 100) / 100f
}
