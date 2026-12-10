package com.vdt.virtualdisplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class PillService : Service() {

    companion object {
        const val ACTION_STOP = "com.vdt.virtualdisplay.STOP"
        const val APP_DISPLAY_W = 720
        const val APP_DISPLAY_H = 512
        private const val CHANNEL_ID = "vdt_pill"
        private const val NOTIFICATION_ID = 1

        @Volatile
        var isRunning = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val appExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private lateinit var windowManager: WindowManager
    private var pillView: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null

    private val controller = AppWindowController(this)
    private var mirrorService: IVirtualDisplayService? = null
    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var bindCallback: (() -> Unit)? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = IVirtualDisplayService.Stub.asInterface(binder)
            val hello = runCatching { service.ping() }.getOrNull() ?: "(null)"
            if (!hello.startsWith(VirtualDisplayServiceImpl.SERVICE_VERSION_TAG)) {
                DiagLog.error(
                    "Shizuku",
                    "UserService tidak sinkron (ping=$hello, harap ${VirtualDisplayServiceImpl.SERVICE_VERSION_TAG}) — stop/start Shizuku lalu Mulai Pill lagi"
                )
                toast("UserService Shizuku usang — stop/start Shizuku, lalu Mulai Pill lagi")
                mirrorService = null
                return
            }
            mirrorService = service
            DiagLog.ok("Shizuku", "UserService terhubung: $hello")
            bindCallback?.let { mainHandler.post(it) }
            bindCallback = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            DiagLog.error("Shizuku", "UserService terputus")
            mirrorService = null
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mainHandler.post {
            DiagLog.error("Shizuku", "binder Shizuku mati, pill dihentikan")
            mirrorService = null
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        DiagLog.ok("Service", "PillService start")
        startAsForeground()
        Shizuku.addBinderDeadListener(binderDeadListener)
        bindMirror()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensurePill()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        Shizuku.removeBinderDeadListener(binderDeadListener)
        controller.closeAll()
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        pillView?.let { runCatching { windowManager.removeView(it) } }
        pillView = null
        userServiceArgs?.let {
            runCatching { Shizuku.unbindUserService(it, connection, true) }
        }
        mirrorService = null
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
            this, 1, Intent(this, PillService::class.java).setAction(ACTION_STOP),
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
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    fun mirrorService(): IVirtualDisplayService? = mirrorService

    fun windowManager(): WindowManager = windowManager

    fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    fun screenSize(): Point {
        val point = Point()
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            point.x = metrics.bounds.width()
            point.y = metrics.bounds.height()
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(point)
        }
        return point
    }

    fun resetMirror(rebind: Boolean) {
        userServiceArgs?.let {
            runCatching { Shizuku.unbindUserService(it, connection, false) }
        }
        mirrorService = null
        if (rebind) bindMirror()
    }

    fun bindMirror(onReady: (() -> Unit)? = null) {
        if (!ShizukuHelper.hasPermission()) {
            DiagLog.error("Shizuku", "bindMirror ditolak: izin Shizuku belum ada")
            toast(getString(R.string.shizuku_status_denied))
            return
        }
        if (mirrorService != null) {
            onReady?.let { mainHandler.post(it) }
            return
        }
        if (onReady != null) bindCallback = onReady
        if (userServiceArgs == null) {
            userServiceArgs = ShizukuHelper.userServiceArgs(this)
        }
        runCatching { Shizuku.bindUserService(userServiceArgs!!, connection) }
            .onFailure {
                DiagLog.error("Shizuku", "bindUserService gagal: ${it.message ?: it.javaClass.simpleName}")
                toast(it.message ?: "bind gagal")
            }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun ensurePill() {
        if (pillView != null) return
        val pill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(0xE63D8BFF.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }
        val pillW = dp(14)
        val pillH = dp(56)
        val screen = screenSize()
        val side = Prefs.pillSide(this, Prefs.SIDE_RIGHT)
        val params = WindowManager.LayoutParams(
            pillW,
            pillH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (side == Prefs.SIDE_RIGHT) screen.x - pillW else 0
            y = Prefs.pillY(this@PillService, screen.y / 4).coerceIn(0, screen.y - pillH)
        }
        setupPillTouch(pill, params)
        pillParams = params
        pillView = pill
        windowManager.addView(pill, params)
    }

    private fun setupPillTouch(pill: View, params: WindowManager.LayoutParams) {
        val pillW = params.width
        val pillH = params.height
        var downRawY = 0f
        var downRawX = 0f
        var startY = 0
        var startX = 0
        var moved = false
        pill.setOnTouchListener { _, event ->
            val screen = screenSize()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    downRawX = event.rawX
                    startY = params.y
                    startX = params.x
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (moved || dx * dx + dy * dy > 64f) {
                        moved = true
                        params.y = (startY + dy.toInt()).coerceIn(0, screen.y - pillH)
                        params.x = (startX + dx.toInt()).coerceIn(0, screen.x - pillW)
                        windowManager.updateViewLayout(pill, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        val side = if (params.x + pillW / 2 < screen.x / 2) Prefs.SIDE_LEFT else Prefs.SIDE_RIGHT
                        params.x = if (side == Prefs.SIDE_RIGHT) screen.x - pillW else 0
                        Prefs.setPillSide(this, side)
                        Prefs.setPillY(this, params.y)
                        windowManager.updateViewLayout(pill, params)
                    } else {
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun togglePanel() {
        if (panelView != null) {
            hidePanel()
        } else {
            showPanel()
        }
    }

    private fun hidePanel() {
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
    }

    private fun showPanel() {
        if (!ShizukuHelper.hasPermission()) {
            toast(getString(R.string.shizuku_status_denied))
            return
        }
        bindMirror()
        val screen = screenSize()
        val panelW = dp(280)
        val panelH = (screen.y * 0.6f).toInt()
        val side = Prefs.pillSide(this, Prefs.SIDE_RIGHT)
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF21A1F2E.toInt())
                cornerRadius = dp(12).toFloat()
            }
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_list_title)
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(14), dp(10), dp(14), dp(6))
        }
        listContainer.addView(title)
        val listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scrollView = ScrollView(this).apply { addView(listHolder) }
        listContainer.addView(
            scrollView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        val params = WindowManager.LayoutParams(
            panelW,
            panelH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (side == Prefs.SIDE_RIGHT) screen.x - panelW - dp(6) else dp(6)
            y = (pillParams?.y ?: screen.y / 4).coerceIn(0, screen.y - panelH)
        }
        panelView = listContainer
        windowManager.addView(listContainer, params)
        loadApps(listHolder)
    }

    private fun loadApps(listHolder: LinearLayout) {
        appExecutor.execute {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps: List<ResolveInfo> = pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
            DiagLog.info("Launcher", "${apps.size} aplikasi launcher ditemukan")
            mainHandler.post {
                val panel = panelView ?: return@post
                listHolder.removeAllViews()
                for (app in apps) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(8), dp(14), dp(8))
                        val ripple = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
                        background = ripple
                    }
                    val icon = ImageView(this).apply {
                        val size = dp(36)
                        layoutParams = LinearLayout.LayoutParams(size, size)
                        setImageDrawable(app.loadIcon(pm))
                    }
                    val label = TextView(this).apply {
                        text = app.loadLabel(pm)
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        maxLines = 1
                    }
                    row.addView(icon)
                    row.addView(
                        label,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { marginStart = dp(12) }
                    )
                    row.isClickable = true
                    row.setOnClickListener {
                        val launch = Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                            .setClassName(app.activityInfo.packageName, app.activityInfo.name)
                        hidePanel()
                        controller.launch(app.loadLabel(pm).toString(), launch)
                    }
                    listHolder.addView(
                        row,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    )
                }
                if (apps.isEmpty()) {
                    val empty = TextView(this).apply {
                        text = getString(R.string.app_list_empty)
                        setTextColor(Color.GRAY)
                        setPadding(dp(14), dp(10), dp(14), dp(10))
                    }
                    listHolder.addView(empty)
                }
                panel.requestLayout()
            }
        }
    }
}
