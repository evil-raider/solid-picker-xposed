package dev.solidpicker.xposed

import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.CountDownTimer
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlin.math.ceil

class PathChooserActivity : AppCompatActivity() {

    companion object {
        private const val AUTO_LAUNCH_MS = 3000L
        private const val TICK_MS = 50L
    }

    private lateinit var presets: List<PresetPath>
    private lateinit var btnPanel1: MaterialButton
    private lateinit var btnPanel2: MaterialButton
    private lateinit var tvCountdown: TextView
    private lateinit var progressTimer: LinearProgressIndicator
    private val pathButtons = mutableListOf<MaterialButton>()

    private var selectedPanel = 0 // 0 = Panel 1, 1 = Panel 2 (default: Panel 1)
    private var selectedPathIndex = 0 // default: 1st path
    private var panelTapped = false
    private var pathTapped = false
    private var launched = false

    private var countDownTimer: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_path_chooser)

        val (prefs, _) = Prefs.openPrefs(this)
        presets = Prefs.getPresets(prefs)
        selectedPathIndex = prefs.getInt(Prefs.KEY_DEFAULT_PRESET_INDEX, 0)
            .coerceIn(0, (presets.size - 1).coerceAtLeast(0))

        btnPanel1 = findViewById(R.id.btnPanel1)
        btnPanel2 = findViewById(R.id.btnPanel2)
        tvCountdown = findViewById(R.id.tvCountdown)
        progressTimer = findViewById(R.id.progressTimer)

        findViewById<View>(R.id.chooserBackdrop).setOnClickListener {
            cancelAndFinish()
        }

        btnPanel1.setOnClickListener { onPanelClicked(0) }
        btnPanel2.setOnClickListener { onPanelClicked(1) }

        findViewById<MaterialButton>(R.id.btnSystemPicker).setOnClickListener {
            stopTimer()
            launchSystemPickerFallback()
        }

        populatePathButtons()
        updateSelectionStyles()
        startAutoLaunchTimer()
    }

    override fun onDestroy() {
        stopTimer()
        super.onDestroy()
    }

    private fun populatePathButtons() {
        val container = findViewById<LinearLayout>(R.id.containerPaths)
        container.removeAllViews()
        pathButtons.clear()

        val density = resources.displayMetrics.density
        val marginBottom = (8 * density).toInt()
        val padV = (10 * density).toInt()
        val padH = (14 * density).toInt()

        presets.forEachIndexed { index, preset ->
            val btn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                val prefix = if (preset.isNetwork) "🌐 " else "📁 "
                val displayText = if (preset.isNetwork) {
                    "$prefix${preset.label}"
                } else {
                    "$prefix${preset.label}\n${preset.path}"
                }
                text = displayText
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                isAllCaps = false
                isSingleLine = false
                maxLines = 6
                ellipsize = null
                cornerRadius = (10 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    this.bottomMargin = marginBottom
                }
                setOnClickListener { onPathClicked(index) }
            }
            pathButtons.add(btn)
            container.addView(btn)
        }
    }

    private fun onPanelClicked(panel: Int) {
        stopTimer()
        selectedPanel = panel
        panelTapped = true
        updateSelectionStyles()

        if (panelTapped && pathTapped) {
            launchTargetPicker()
        } else {
            tvCountdown.setText(R.string.chooser_hint_pick_path)
        }
    }

    private fun onPathClicked(index: Int) {
        stopTimer()
        selectedPathIndex = index
        pathTapped = true
        updateSelectionStyles()

        if (panelTapped && pathTapped) {
            launchTargetPicker()
        } else {
            tvCountdown.setText(R.string.chooser_hint_pick_panel)
        }
    }

    private fun updateSelectionStyles() {
        val primaryColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimaryContainer,
            0xFFD0E8D0.toInt()
        )
        val onPrimaryColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnPrimaryContainer,
            0xFF002107.toInt()
        )
        val defaultTextColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface,
            0xFF1C1B1F.toInt()
        )
        val transparent = ColorStateList.valueOf(0x00000000)

        fun styleButton(btn: MaterialButton, selected: Boolean) {
            if (selected) {
                btn.backgroundTintList = ColorStateList.valueOf(primaryColor)
                btn.setTextColor(onPrimaryColor)
            } else {
                btn.backgroundTintList = transparent
                btn.setTextColor(defaultTextColor)
            }
        }

        styleButton(btnPanel1, selectedPanel == 0)
        styleButton(btnPanel2, selectedPanel == 1)
        pathButtons.forEachIndexed { idx, btn ->
            styleButton(btn, idx == selectedPathIndex)
        }
    }

    private fun startAutoLaunchTimer() {
        progressTimer.max = AUTO_LAUNCH_MS.toInt()
        progressTimer.progress = AUTO_LAUNCH_MS.toInt()
        progressTimer.visibility = View.VISIBLE

        countDownTimer = object : CountDownTimer(AUTO_LAUNCH_MS, TICK_MS) {
            override fun onTick(millisUntilFinished: Long) {
                progressTimer.progress = millisUntilFinished.toInt()
                val sec = ceil(millisUntilFinished / 1000.0).toInt().coerceAtLeast(1)
                tvCountdown.text = getString(R.string.chooser_countdown, sec)
            }

            override fun onFinish() {
                progressTimer.progress = 0
                launchTargetPicker()
            }
        }.start()
    }

    private fun stopTimer() {
        countDownTimer?.cancel()
        countDownTimer = null
        progressTimer.visibility = View.GONE
    }

    private fun launchTargetPicker() {
        if (launched) return
        launched = true
        stopTimer()

        val targetComponentStr = intent.getStringExtra(Prefs.EXTRA_TARGET_COMPONENT)
        val targetComponent = targetComponentStr?.let { ComponentName.unflattenFromString(it) }
        val preset = presets.getOrElse(selectedPathIndex) { PresetPath.defaultPresets().first() }

        val forward = Intent(intent).apply {
            action = Intent.ACTION_GET_CONTENT
            if (type == null) type = "*/*"
            component = targetComponent ?: ComponentName(
                Prefs.DEFAULT_TARGET_PACKAGE,
                "pl.solidexplorer.SolidExplorerPicker"
            )
            removeExtra(Prefs.EXTRA_TARGET_COMPONENT)
            removeExtra(Prefs.EXTRA_ORIGINAL_ACTION)
            putExtra(Prefs.EXTRA_SOLID_PANEL, selectedPanel)
            putExtra(Prefs.EXTRA_SOLID_FS_ID, preset.fsId)
            putExtra(Prefs.EXTRA_SOLID_PATH, preset.path)
            addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

        try {
            startActivity(forward)
        } catch (_: Throwable) {
            setResult(RESULT_CANCELED)
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun launchSystemPickerFallback() {
        if (launched) return
        launched = true

        val origAction = intent.getStringExtra(Prefs.EXTRA_ORIGINAL_ACTION) ?: Intent.ACTION_GET_CONTENT
        val fallback = Intent(intent).apply {
            action = origAction
            component = null
            setPackage(null)
            removeExtra(Prefs.EXTRA_TARGET_COMPONENT)
            removeExtra(Prefs.EXTRA_ORIGINAL_ACTION)
            putExtra(Prefs.EXTRA_BYPASSED, true)
            addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

        try {
            startActivity(fallback)
        } catch (_: Throwable) {
            setResult(RESULT_CANCELED)
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun cancelAndFinish() {
        stopTimer()
        setResult(RESULT_CANCELED)
        finish()
    }
}
