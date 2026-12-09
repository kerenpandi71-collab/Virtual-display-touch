package com.vdt.virtualdisplay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    companion object { const val EXTRA_OPEN_SETTINGS = "open_settings" }

    private lateinit var txtStatus: TextView
    private lateinit var txtLauncherStatus: TextView
    private lateinit var lblScaleW: TextView
    private lateinit var lblScaleH: TextView
    private lateinit var lblOffsetX: TextView
    private lateinit var lblOffsetY: TextView
    private lateinit var seekScaleW: SeekBar
    private lateinit var seekScaleH: SeekBar
    private lateinit var seekOffsetX: SeekBar
    private lateinit var seekOffsetY: SeekBar
    private lateinit var editWidth: EditText
    private lateinit var editHeight: EditText
    private lateinit var editDensity: EditText
    private lateinit var radioAdaptive: RadioButton
    private lateinit var radioCustom: RadioButton
    private lateinit var groupMode: RadioGroup
    private lateinit var tabs: TabLayout
    private lateinit var pageVirtual: View
    private lateinit var pageSettings: View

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
        setupTabs()
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) tabs.getTabAt(1)?.select()
        loadPrefsToViews()
        setupListeners()
        refreshStatus()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        super.onDestroy()
    }

    private fun bindViews() {
        txtStatus = findViewById(R.id.txtStatus)
        txtLauncherStatus = findViewById(R.id.txtLauncherStatus)
        lblScaleW = findViewById(R.id.lblScaleW)
        lblScaleH = findViewById(R.id.lblScaleH)
        lblOffsetX = findViewById(R.id.lblOffsetX)
        lblOffsetY = findViewById(R.id.lblOffsetY)
        seekScaleW = findViewById(R.id.seekScaleW)
        seekScaleH = findViewById(R.id.seekScaleH)
        seekOffsetX = findViewById(R.id.seekOffsetX)
        seekOffsetY = findViewById(R.id.seekOffsetY)
        editWidth = findViewById(R.id.editWidth)
        editHeight = findViewById(R.id.editHeight)
        editDensity = findViewById(R.id.editDensity)
        radioAdaptive = findViewById(R.id.radioAdaptive)
        radioCustom = findViewById(R.id.radioCustom)
        groupMode = findViewById(R.id.groupMode)
        tabs = findViewById(R.id.mainTabs)
        pageVirtual = findViewById(R.id.pageVirtual)
        pageSettings = findViewById(R.id.pageSettings)
    }

    private fun loadPrefsToViews() {
        if (Prefs.mode(this) == Prefs.MODE_CUSTOM) {
            radioCustom.isChecked = true
        } else {
            radioAdaptive.isChecked = true
        }
        val point = android.graphics.Point()
        windowManager.defaultDisplay.getRealSize(point)
        editWidth.setText(Prefs.customWidth(this, point.x).toString())
        editHeight.setText(Prefs.customHeight(this, point.y).toString())
        editDensity.setText(Prefs.density(this, resources.displayMetrics.densityDpi).toString())

        seekScaleW.progress = ((Prefs.scaleW(this) - 0.5f) * 100f).toInt().coerceIn(0, 100)
        seekScaleH.progress = ((Prefs.scaleH(this) - 0.5f) * 100f).toInt().coerceIn(0, 100)
        seekOffsetX.progress = ((Prefs.offsetX(this) + 1f) * 100f).toInt().coerceIn(0, 200)
        seekOffsetY.progress = ((Prefs.offsetY(this) + 1f) * 100f).toInt().coerceIn(0, 200)
        updateLabels()
    }

    private fun setupTabs() {
        tabs.addTab(tabs.newTab().setText(R.string.tab_virtual))
        tabs.addTab(tabs.newTab().setText(R.string.tab_settings))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val showVirtual = tab.position == 0
                pageVirtual.visibility = if (showVirtual) View.VISIBLE else View.GONE
                pageSettings.visibility = if (showVirtual) View.GONE else View.VISIBLE
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        pageVirtual.visibility = View.VISIBLE
        pageSettings.visibility = View.GONE
    }

    private fun setupListeners() {
        findViewById<TextView>(R.id.btnShizuku).setOnClickListener { requestShizuku() }
        findViewById<TextView>(R.id.btnGrantOverlay).setOnClickListener { openAccessibilitySettings() }
        findViewById<TextView>(R.id.btnStart).setOnClickListener { startOverlay() }
        findViewById<TextView>(R.id.btnStop).setOnClickListener { stopOverlay() }

        groupMode.setOnCheckedChangeListener { _, checkedId ->
            Prefs.setMode(this, if (checkedId == R.id.radioCustom) Prefs.MODE_CUSTOM else Prefs.MODE_ADAPTIVE)
        }

        seekScaleW.setOnSeekBarChangeListener(sliderListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                progressToScale(progress),
                Prefs.scaleH(this),
                Prefs.offsetX(this),
                Prefs.offsetY(this)
            )
            updateLabels()
        })
        seekScaleH.setOnSeekBarChangeListener(sliderListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                progressToScale(progress),
                Prefs.offsetX(this),
                Prefs.offsetY(this)
            )
            updateLabels()
        })
        seekOffsetX.setOnSeekBarChangeListener(sliderListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                Prefs.scaleH(this),
                progressToOffset(progress),
                Prefs.offsetY(this)
            )
            updateLabels()
        })
        seekOffsetY.setOnSeekBarChangeListener(sliderListener { progress ->
            Prefs.setScaleAndOffsets(
                this,
                Prefs.scaleW(this),
                Prefs.scaleH(this),
                Prefs.offsetX(this),
                progressToOffset(progress)
            )
            updateLabels()
        })
    }

    private inline fun sliderListener(crossinline onProgress: (Int) -> Unit): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onProgress(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
    }

    private fun updateLabels() {
        lblScaleW.text = getString(R.string.scale_w, (Prefs.scaleW(this) * 100).toInt())
        lblScaleH.text = getString(R.string.scale_h, (Prefs.scaleH(this) * 100).toInt())
        lblOffsetX.text = getString(R.string.off_x, (Prefs.offsetX(this) * 100).toInt())
        lblOffsetY.text = getString(R.string.off_y, (Prefs.offsetY(this) * 100).toInt())
    }

    private fun refreshStatus() {
        if (!this::txtStatus.isInitialized) return
        txtStatus.text = when {
            !ShizukuHelper.binderAlive() -> getString(R.string.shizuku_status_idle)
            ShizukuHelper.hasPermission() -> getString(R.string.shizuku_status_granted)
            else -> getString(R.string.shizuku_status_denied)
        }
        val accessibilityStatus = when {
            VdtAccessibilityService.isConnected() -> getString(R.string.accessibility_service_enabled)
            VdtAccessibilityService.isEnabled(this) -> getString(R.string.accessibility_service_connecting)
            else -> getString(R.string.accessibility_service_disabled)
        }
        txtLauncherStatus.text = accessibilityStatus + "\\n" +
            getString(R.string.secondary_launcher_title) + "\\n" +
            SecondaryLauncherScanner.describe(this)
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

    private fun openAccessibilitySettings() {
        if (!VdtAccessibilityService.isEnabled(this)) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else {
            Toast.makeText(this, R.string.accessibility_service_connecting, Toast.LENGTH_SHORT).show()
            refreshStatus()
        }
    }

    private fun startOverlay() {
        if (!ShizukuHelper.hasPermission()) {
            Toast.makeText(this, R.string.shizuku_status_denied, Toast.LENGTH_LONG).show()
            return
        }
        if (!VdtAccessibilityService.isEnabled(this)) {
            Toast.makeText(this, R.string.accessibility_service_not_connected, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        launchOverlay()
    }

    private fun launchOverlay() {
        val customMode = radioCustom.isChecked
        if (customMode) {
            val w = editWidth.text.toString().toIntOrNull() ?: 0
            val h = editHeight.text.toString().toIntOrNull() ?: 0
            val dpi = editDensity.text.toString().toIntOrNull() ?: 0
            if (w <= 0 || h <= 0) {
                Toast.makeText(this, R.string.mode_custom, Toast.LENGTH_SHORT).show()
                return
            }
            Prefs.setCustom(this, w, h, if (dpi > 0) dpi else resources.displayMetrics.densityDpi)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
    }

    private fun stopOverlay() {
        startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
    }

    private fun progressToScale(progress: Int): Float = 0.5f + progress / 100f

    private fun progressToOffset(progress: Int): Float = (progress - 100) / 100f
}
