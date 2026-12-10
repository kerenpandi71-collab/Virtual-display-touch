package com.vdt.virtualdisplay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var txtStatus: TextView

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuHelper.PERMISSION_REQUEST_CODE &&
                grantResult == PackageManager.PERMISSION_GRANTED
            ) {
                runOnUiThread { refreshStatus() }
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
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        super.onDestroy()
    }

    private fun bindViews() {
        txtStatus = findViewById(R.id.txtStatus)
    }

    private fun setupListeners() {
        findViewById<TextView>(R.id.btnShizuku).setOnClickListener { requestShizuku() }
        findViewById<TextView>(R.id.btnGrantOverlay).setOnClickListener { grantOverlay() }
        findViewById<TextView>(R.id.btnStart).setOnClickListener { startPill() }
        findViewById<TextView>(R.id.btnStop).setOnClickListener { stopPill() }
    }

    private fun refreshStatus() {
        if (!this::txtStatus.isInitialized) return
        txtStatus.text = when {
            !ShizukuHelper.binderAlive() -> getString(R.string.shizuku_status_idle)
            ShizukuHelper.hasPermission() -> getString(R.string.shizuku_status_granted)
            else -> getString(R.string.shizuku_status_denied)
        }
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
