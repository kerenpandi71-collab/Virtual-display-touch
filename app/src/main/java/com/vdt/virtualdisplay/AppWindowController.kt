package com.vdt.virtualdisplay

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class AppWindowController(private val service: PillService) {

    private val windows = mutableListOf<AppWindow>()
    private val displayOps = Executors.newSingleThreadExecutor()

    fun launch(label: String, intent: Intent) {
        val mirror = service.mirrorService()
        if (mirror == null) {
            service.toast("Shizuku service belum siap, mencoba lagi...")
            service.bindMirror { launch(label, intent) }
            return
        }
        val screen = service.screenSize()
        val density = service.resources.displayMetrics.density
        // Fit the native aspect ratio inside the usable screen area.
        // Crop mode enlarged the source to screen height and created an oversized overlay.
        val maxW = (screen.x - 32 * density).toInt().coerceAtLeast(1)
        val maxH = (screen.y - 160 * density).toInt().coerceAtLeast(1)
        val aspect = PillService.APP_DISPLAY_W.toFloat() / PillService.APP_DISPLAY_H
        val initW = minOf(maxW, (maxH * aspect).toInt()).coerceAtLeast(1)
        val initH = (initW / aspect).toInt().coerceAtLeast(1)
        val window = AppWindow(this, service, label, intent, initW, initH)
        windows.add(window)
        window.show()
        DiagLog.ok("Window", "jendela dibuka: $label (${initW}x${initH})")
    }

    fun remove(window: AppWindow) {
        windows.remove(window)
    }

    fun closeAll() {
        for (window in windows.toList()) {
            window.close()
        }
    }

    fun resizeDisplay(displayId: Int, width: Int, height: Int, density: Int) {
        displayOps.execute {
            val mirror = service.mirrorService() ?: return@execute
            runCatching { mirror.resizeDisplay(displayId, width, height, density) }
                .onFailure { DiagLog.error("Window", "resize display $displayId gagal: " + (it.message ?: it.javaClass.simpleName)) }
        }
    }

    fun releaseDisplay(displayId: Int) {
        displayOps.execute {
            val mirror = service.mirrorService() ?: return@execute
            runCatching { mirror.releaseDisplay(displayId) }
                .onFailure { DiagLog.error("Window", "release display $displayId gagal: " + (it.message ?: it.javaClass.simpleName)) }
        }
    }

    fun closeDisplay(displayId: Int, packageName: String) {
        displayOps.execute {
            val mirror = service.mirrorService() ?: return@execute
            runCatching { mirror.closeDisplay(displayId, packageName) }
                .onFailure { DiagLog.error("Window", "close display $displayId gagal: " + (it.message ?: it.javaClass.simpleName)) }
        }
    }
}

class AppWindow(
    private val controller: AppWindowController,
    private val service: PillService,
    private val label: String,
    private val launchIntent: Intent,
    initW: Int,
    initH: Int
) {

    private val context: Context = service
    private val density = context.resources.displayMetrics.density
    private val dpi = context.resources.displayMetrics.densityDpi
    private val titleBarPx = (30 * density).toInt()
    private val minContentW = (240 * density).toInt()
    private val minContentH = (180 * density).toInt()

    private val windowManager = service.windowManager()
    private val injectExecutor = Executors.newSingleThreadExecutor()

    private val root: LinearLayout
    private val content: FrameLayout
    private val surfaceView: SurfaceView
    private var params: WindowManager.LayoutParams

    private var displayId = -1
    private var contentW = initW
    private var contentH = initH
    private var closed = false

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val commitResize = Runnable {
        if (displayId != -1 && !closed && !collapsed) {
            controller.resizeDisplay(displayId, contentW, contentH, dpi)
        }
    }

    @Volatile
    private var creating = false
    private var createAttempts = 0
    private var lastAttemptAt = 0L

    init {
        root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xE6141820.toInt(), 10 * density)
        }
    init {
        root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xF01B1D24.toInt(), 14 * density)
            clipToOutline = true
        }
        val titleBar = FrameLayout(context).apply {
            setBackgroundColor(0xFF2A2D34.toInt())
        }
        val lights = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).toInt(), 0, 0, 0)
        }
        fun lightButton(color: Int): FrameLayout {
            val button = FrameLayout(context)
            val dot = View(context)
            dot.background = rounded(color, (11 * density) / 2f)
            button.addView(
                dot,
                FrameLayout.LayoutParams((11 * density).toInt(), (11 * density).toInt(), Gravity.CENTER)
            )
            return button
        }
        val closeButton = lightButton(0xFFFF5F57.toInt())
        val minimizeButton = lightButton(0xFFFEBC2E.toInt())
        val maximizeButton = lightButton(0xFF28C840.toInt())
        val lightSize = (26 * density).toInt()
        val lightGap = (2 * density).toInt()
        lights.addView(closeButton, LinearLayout.LayoutParams(lightSize, lightSize).apply { marginEnd = lightGap })
        lights.addView(minimizeButton, LinearLayout.LayoutParams(lightSize, lightSize).apply { marginEnd = lightGap })
        lights.addView(maximizeButton, LinearLayout.LayoutParams(lightSize, lightSize))
        val titleText = TextView(context).apply {
            text = label
            setTextColor(0xFFAEB3BE.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
        }
        titleBar.addView(
            lights,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL)
        )
        titleBar.addView(
            titleText,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        content = FrameLayout(context)
        surfaceView = SurfaceView(context)
        surfaceView.holder.setFormat(PixelFormat.OPAQUE)
        surfaceView.holder.addCallback(SurfaceCallback())
        content.addView(
            surfaceView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val grip = View(context).apply { background = rounded(0x66FFFFFF.toInt(), 3 * density) }
        content.addView(
            grip,
            FrameLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt(), Gravity.BOTTOM or Gravity.END)
        )
        root.addView(titleBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, titleBarPx))
        root.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        params = WindowManager.LayoutParams(
            initW,
            initH + titleBarPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val screen = service.screenSize()
            x = ((screen.x - initW) / 2).coerceAtLeast(0)
            y = ((screen.y - initH) / 2).coerceAtLeast(0)
        }

        closeButton.setOnClickListener { close() }
        minimizeButton.setOnClickListener { toggleCollapse() }
        maximizeButton.setOnClickListener { toggleMaximize() }
        setupTitleDrag(titleBar)
        setupResize(grip)
        setupSurfaceTouch()
    }

    private var collapsed = false
    private var savedContentH = 0
    private var maximized = false
    private var savedBounds: IntArray? = null

    private fun toggleCollapse() {
        if (closed || displayId == -1) return
        if (collapsed) {
            collapsed = false
            params.height = titleBarPx + savedContentH
        } else {
            collapsed = true
            savedContentH = contentH
            params.height = titleBarPx + 1
        }
        update()
    }

    private fun toggleMaximize() {
        if (closed) return
        if (collapsed) toggleCollapse()
        if (maximized) {
            savedBounds?.let {
                params.x = it[0]
                params.y = it[1]
                params.width = it[2]
                params.height = it[3]
            }
            maximized = false
        } else {
            savedBounds = intArrayOf(params.x, params.y, params.width, params.height)
            val screen = service.screenSize()
            params.x = 0
            params.y = 0
            params.width = screen.x
            params.height = screen.y
            maximized = true
        }
        update()
    }

    private fun rounded(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radiusPx }

    fun show() {
        windowManager.addView(root, params)
    }

    fun close() {
        if (closed) return
        closed = true
        DiagLog.info("Window", "jendela ditutup: $label (displayId=$displayId)")
        if (displayId != -1) {
            controller.closeDisplay(displayId, launchIntent.component?.packageName ?: "")
            displayId = -1
        }
        injectExecutor.shutdown()
        runCatching { windowManager.removeView(root) }
        controller.remove(this)
    }

    private fun update() {
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun setupTitleDrag(titleBar: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        titleBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (dragging || dx * dx + dy * dy > 32f) {
                        dragging = true
                        val screen = service.screenSize()
                        params.x = (startX + dx.toInt()).coerceIn(0, (screen.x - params.width).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screen.y - params.height).coerceAtLeast(0))
                        update()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && dragging) {
                        val screen = service.screenSize()
                        val snap = (16 * density).toInt()
                        val maxX = (screen.x - params.width).coerceAtLeast(0)
                        val maxY = (screen.y - params.height).coerceAtLeast(0)
                        var nx = params.x
                        var ny = params.y
                        if (nx < snap) nx = 0
                        if (nx > maxX - snap) nx = maxX
                        if (ny < snap) ny = 0
                        if (ny > maxY - snap) ny = maxY
                        if (nx != params.x || ny != params.y) {
                            params.x = nx
                            params.y = ny
                            update()
                        }
                    }
                    dragging
                }
                else -> dragging
            }
        }
    }

    private fun setupResize(grip: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startW = 0
        var startH = 0
        grip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startW = params.width
                    startH = params.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val screen = service.screenSize()
                    params.width = (startW + (event.rawX - downRawX).toInt()).coerceIn(minContentW, screen.x.coerceAtLeast(minContentW))
                    params.height = (startH + (event.rawY - downRawY).toInt()).coerceIn(minContentH + titleBarPx, screen.y.coerceAtLeast(minContentH + titleBarPx))
                    update()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    contentW = content.width.coerceAtLeast(1)
                    contentH = content.height.coerceAtLeast(1)
                    mainHandler.removeCallbacks(commitResize)
                    if (displayId != -1) controller.resizeDisplay(displayId, contentW, contentH, dpi)
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSurfaceTouch() {
        surfaceView.setOnTouchListener { view, event ->
            if (displayId == -1) return@setOnTouchListener false
            val copy = MotionEvent.obtain(event)
            if (view.width <= 0 || view.height <= 0) { copy.recycle(); return@setOnTouchListener false }
            val sx = contentW / view.width.toFloat()
            val sy = contentH / view.height.toFloat()
            if (sx != 1f || sy != 1f) {
                val matrix = Matrix()
                matrix.postScale(sx, sy)
                copy.transform(matrix)
            }
            val targetId = displayId
            injectExecutor.execute {
                val result = runCatching { service.mirrorService()?.injectTouch(copy, targetId) }
                    .getOrElse { "ERR:${it.message ?: it.javaClass.simpleName}" }
                if (result != null && !result.startsWith(VirtualDisplayServiceImpl.OK_PREFIX)) {
                    DiagLog.error("Input", "inject gagal (display=$targetId): $result")
                }
                copy.recycle()
            }
            true
        }
    }

    private inner class SurfaceCallback : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {}

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            contentW = width
            contentH = height
            if (displayId != -1) {
                mainHandler.removeCallbacks(commitResize)
                mainHandler.postDelayed(commitResize, 150L)
                return
            }
            ensureDisplay(holder.surface)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (displayId != -1 && !closed) {
                controller.releaseDisplay(displayId)
                displayId = -1
            }
        }
    }

    private fun ensureDisplay(surface: Surface) {
        if (closed || creating) return
        if (displayId != -1) {
            controller.resizeDisplay(displayId, contentW, contentH, dpi)
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAttemptAt < 1500) return
        if (createAttempts >= 3) {
            service.toast("Gagal membuat display setelah $createAttempts percobaan — lihat Log Diagnosis")
            return
        }
        lastAttemptAt = now
        creating = true
        val mirror = service.mirrorService()
        if (mirror == null) {
            DiagLog.error("Shizuku", "ensureDisplay: UserService belum siap, bind ulang")
            service.bindMirror {
                creating = false
                ensureDisplay(surface)
            }
            return
        }
        Thread {
            val created = runCatching { mirror.createDisplay(surface, contentW, contentH, dpi) }
                .getOrElse { "ERR:${describe(it)}" }

            if (closed) {
                creating = false
                if (created?.startsWith(VirtualDisplayServiceImpl.OK_PREFIX) == true) {
                    runCatching { mirror.releaseDisplay(created.substringAfter(':').toInt()) }
                }
                return@Thread
            }
            if (created == null) {
                createAttempts++
                DiagLog.error("Shizuku", "createDisplay mengembalikan null — UserService mati/usang, bind ulang (percobaan $createAttempts/3)")
                creating = false
                service.resetMirror(true)
                mainHandlerPost { ensureDisplay(surface) }
                return@Thread
            }
            if (!created.startsWith(VirtualDisplayServiceImpl.OK_PREFIX)) {
                createAttempts++
                creating = false
                DiagLog.error("Display", "createDisplay gagal (percobaan $createAttempts/3): $created")
                service.toast("Gagal buat display: $created")
                return@Thread
            }
            val parsedId = created.substringAfter(':').toIntOrNull() ?: -1
            if (parsedId == -1) {
                creating = false
                DiagLog.error("Display", "id display tidak valid: $created")
                service.toast("Gagal buat display: id tidak valid ($created)")
                return@Thread
            }
            displayId = parsedId
            createAttempts = 0
            DiagLog.ok("Display", "display virtual dibuat: id=$displayId ($contentW x $contentH @$dpi)")
            val launched = runCatching { mirror.launchApp(displayId, launchIntent) }
                .getOrElse { "ERR:${describe(it)}" }
            creating = false
            if (launched == null) {
                DiagLog.error("Launch", "launchApp mengembalikan null — UserService mati/usang")
                service.resetMirror(true)
            } else if (!launched.startsWith(VirtualDisplayServiceImpl.OK_PREFIX)) {
                DiagLog.error("Launch", "launchApp $label gagal: $launched")
                service.toast("Gagal luncurkan $label: $launched")
            } else {
                DiagLog.ok("Launch", "$label diluncurkan di display $displayId")
            }
        }.start()
    }

    private fun mainHandlerPost(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    private fun describe(e: Throwable): String {
        var cause: Throwable = e
        while (cause is java.lang.reflect.InvocationTargetException && cause.cause != null) {
            cause = cause.cause!!
        }
        return cause.message ?: cause.javaClass.simpleName
    }
}
