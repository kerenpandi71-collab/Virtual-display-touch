package com.vdt.virtualdisplay

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var txtStatus: TextView
    private lateinit var btnLogs: Button

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuHelper.PERMISSION_REQUEST_CODE &&
                grantResult == PackageManager.PERMISSION_GRANTED
            ) {
                runOnUiThread {
                    DiagLog.ok("Shizuku", "izin diberikan oleh pengguna")
                    refreshStatus()
                }
            } else if (requestCode == ShizukuHelper.PERMISSION_REQUEST_CODE) {
                DiagLog.error("Shizuku", "izin ditolak oleh pengguna")
            }
        }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshStatus() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        refreshStatus()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        DiagLog.info("App", "MainActivity dibuka")
    }

    override fun onResume() {
        super.onResume()
        if (this::btnLogs.isInitialized) {
            btnLogs.text = getString(R.string.btn_logs, DiagLog.count())
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        super.onDestroy()
    }

    private fun bindViews() {
        txtStatus = findViewById(R.id.txtStatus)
        btnLogs = findViewById(R.id.btnLogs)
    }

    private fun setupListeners() {
        findViewById<TextView>(R.id.btnShizuku).setOnClickListener { requestShizuku() }
        findViewById<TextView>(R.id.btnGrantOverlay).setOnClickListener { grantOverlay() }
        findViewById<TextView>(R.id.btnStart).setOnClickListener { startPill() }
        findViewById<TextView>(R.id.btnStop).setOnClickListener { stopPill() }
        btnLogs.setOnClickListener { showLogDialog() }
    }

    private fun refreshStatus() {
        if (!this::txtStatus.isInitialized) return
        txtStatus.text = when {
            !ShizukuHelper.binderAlive() -> getString(R.string.shizuku_status_idle)
            ShizukuHelper.hasPermission() -> getString(R.string.shizuku_status_granted)
            else -> getString(R.string.shizuku_status_denied)
        }
        if (this::btnLogs.isInitialized) {
            btnLogs.text = getString(R.string.btn_logs, DiagLog.count())
        }
    }

    private fun showLogDialog() {
        val textView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 10f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 0)
        }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 900)
        )
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        container.addView(
            row,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.log_title)
            .setView(container)
            .setPositiveButton(R.string.log_close, null)
            .create()

        fun render(shell: String?) {
            val local = DiagLog.snapshot()
            textView.text = if (shell.isNullOrBlank()) {
                "$local\n\n(log UserService Shizuku belum bisa ditarik — pastikan pill aktif dan Shizuku berjalan)"
            } else {
                "$local\n\n--- LOG SHELL (UserService) ---\n$shell"
            }
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            btnLogs.text = getString(R.string.btn_logs, DiagLog.count())
        }

        fun refresh() {
            render(null)
            ShizukuHelper.fetchServiceLogs(this) { shell -> render(shell) }
        }

        fun copy() {
            val text = textView.text.toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("vdt-diag", text))
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
        }

        fun clear() {
            DiagLog.clear()
            ShizukuHelper.clearServiceLogs(this) { refresh() }
        }

        val btnRefresh = Button(this).apply { text = getString(R.string.log_refresh) }
        val btnCopy = Button(this).apply { text = getString(R.string.log_copy) }
        val btnClear = Button(this).apply { text = getString(R.string.log_clear) }
        btnRefresh.setOnClickListener { refresh() }
        btnCopy.setOnClickListener { copy() }
        btnClear.setOnClickListener { clear() }
        row.addView(btnRefresh, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btnCopy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btnClear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        dialog.show()
        refresh()
    }

    private fun requestShizuku() {
        if (!ShizukuHelper.binderAlive()) {
            Toast.makeText(this, R.string.shizuku_status_idle, Toast.LENGTH_LONG).show()
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            refreshStatus()
        } else {
            Shizuku.requestPermission(ShizukuHelper.PERMISSION_REQUEST_CODE)
        }
    }

    private fun grantOverlay() {
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        ShizukuHelper.grantOverlayViaShizuku(this) { granted ->
            if (granted) {
                DiagLog.ok("Overlay", "SYSTEM_ALERT_WINDOW diberikan via appops Shizuku")
            } else {
                DiagLog.error("Overlay", "gagal memberi SYSTEM_ALERT_WINDOW via appops")
            }
            Toast.makeText(
                this,
                if (granted) R.string.shizuku_status_granted else R.string.shizuku_status_denied,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun startPill() {
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        if (!ShizukuHelper.overlayGranted(this)) {
            ShizukuHelper.grantOverlayViaShizuku(this) { granted ->
                if (granted) launchPill() else {
                    Toast.makeText(this, R.string.btn_grant_overlay, Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        launchPill()
    }

    private fun launchPill() {
        ContextCompat.startForegroundService(this, Intent(this, PillService::class.java))
        Toast.makeText(this, R.string.pill_started_hint, Toast.LENGTH_LONG).show()
    }

    private fun stopPill() {
        startService(Intent(this, PillService::class.java).setAction(PillService.ACTION_STOP))
    }
}
