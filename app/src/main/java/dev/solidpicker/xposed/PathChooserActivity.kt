package dev.solidpicker.xposed

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.CountDownTimer
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlin.math.ceil

class PathChooserActivity : AppCompatActivity() {

    companion object {
        private const val INITIAL_TIMER_MS = 4000L
        private const val TICK_MS = 50L
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var localPresets: List<PresetPath>
    private lateinit var networkPresets: List<PresetPath>

    private lateinit var btnPanel1: MaterialButton
    private lateinit var btnPanel2: MaterialButton
    private lateinit var tvCountdown: TextView
    private lateinit var progressTimer: LinearProgressIndicator
    private lateinit var scrollChooserPaths: ScrollView

    private val p1Buttons = mutableListOf<MaterialButton>()
    private val p1CheckBoxes = mutableListOf<CheckBox>()
    private val p2Buttons = mutableListOf<MaterialButton>()
    private val p2CheckBoxes = mutableListOf<CheckBox>()

    // Defaults: Panel 1 active, default local path for Panel 1, default network path for Panel 2
    private var activePanel = 0
    private var selectedP1Index = 0
    private var selectedP2Index = 0

    // 3 regions tap tracking (at least 1 tap in each region -> auto-launch)
    private var activePanelTapped = false
    private var panel1Tapped = false
    private var panel2Tapped = false
    private var launched = false

    private var countDownTimer: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_path_chooser)

        val (openedPrefs, _) = Prefs.openPrefs(this)
        prefs = openedPrefs

        val allPresets = Prefs.getPresets(prefs)
        localPresets = allPresets.filter { !it.isNetwork }
            .ifEmpty { PresetPath.defaultPresets() }
        networkPresets = allPresets.filter { it.isNetwork }

        // Panel 1 initial selection: 24h temp default > Panel 1 permanent default > 0
        val tempP1 = Prefs.getActiveTempDefaultP1(prefs)
        selectedP1Index = if (tempP1 != null) {
            localPresets.indexOfFirst { it.path == tempP1 }.takeIf { it >= 0 }
                ?: Prefs.getDefaultLocalIndex(prefs, localPresets)
        } else {
            Prefs.getDefaultLocalIndex(prefs, localPresets)
        }

        // Panel 2 initial selection: 24h temp default > Panel 2 permanent default > 0
        val tempP2 = Prefs.getActiveTempDefaultP2(prefs)
        selectedP2Index = if (networkPresets.isEmpty()) {
            -1
        } else if (tempP2 != null) {
            networkPresets.indexOfFirst { it.fsId == tempP2.first && it.path == tempP2.second }
                .takeIf { it >= 0 }
                ?: Prefs.getDefaultNetworkIndex(prefs, networkPresets)
        } else {
            Prefs.getDefaultNetworkIndex(prefs, networkPresets)
        }

        // If no network presets exist, Panel 2 region is already satisfied so user isn't blocked
        if (networkPresets.isEmpty()) {
            panel2Tapped = true
        }

        btnPanel1 = findViewById(R.id.btnPanel1)
        btnPanel2 = findViewById(R.id.btnPanel2)
        tvCountdown = findViewById(R.id.tvCountdown)
        progressTimer = findViewById(R.id.progressTimer)
        scrollChooserPaths = findViewById(R.id.scrollChooserPaths)

        findViewById<View>(R.id.chooserBackdrop).setOnClickListener {
            cancelAndFinish()
        }

        btnPanel1.setOnClickListener { onActivePanelClicked(0) }
        btnPanel2.setOnClickListener { onActivePanelClicked(1) }

        findViewById<MaterialButton>(R.id.btnSystemPicker).setOnClickListener {
            stopTimer()
            launchSystemPickerFallback()
        }

        populatePanel1Block(tempP1)
        populatePanel2Block(tempP2)
        updateSelectionStyles()
        capScrollHeightToScreen()
        startTimer(INITIAL_TIMER_MS)
    }

    override fun onPause() {
        stopTimer()
        if (!launched && !isFinishing) {
            setResult(RESULT_CANCELED)
            finish()
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopTimer()
        super.onDestroy()
    }

    /**
     * ScrollView ignores android:maxHeight, so dynamically clamp its height to 55% of screen height
     * when the list has many items, keeping the bottom "System picker" action always visible.
     */
    private fun capScrollHeightToScreen() {
        scrollChooserPaths.post {
            val maxAllowed = (resources.displayMetrics.heightPixels * 0.55f).toInt()
            if (scrollChooserPaths.height > maxAllowed && maxAllowed > 0) {
                val lp = scrollChooserPaths.layoutParams
                lp.height = maxAllowed
                scrollChooserPaths.layoutParams = lp
            }
        }
    }

    private fun populatePanel1Block(activeTempP1: String?) {
        val container = findViewById<LinearLayout>(R.id.containerPanel1Paths)
        container.removeAllViews()
        p1Buttons.clear()
        p1CheckBoxes.clear()

        localPresets.forEachIndexed { index, preset ->
            val isTemp24h = activeTempP1 != null && preset.path == activeTempP1
            val (row, cb, btn) = createPathRow(
                preset = preset,
                isTempChecked = isTemp24h,
                onCheckToggled = { checked ->
                    if (checked) {
                        Prefs.setTempDefaultP1(prefs, preset.path)
                        p1CheckBoxes.forEachIndexed { i, box -> box.isChecked = (i == index) }
                        onPanel1PathClicked(index)
                    } else {
                        Prefs.setTempDefaultP1(prefs, null)
                        startTimer(INITIAL_TIMER_MS)
                    }
                },
                onPathClicked = { onPanel1PathClicked(index) }
            )
            p1CheckBoxes.add(cb)
            p1Buttons.add(btn)
            container.addView(row)
        }
    }

    private fun populatePanel2Block(activeTempP2: Pair<Long, String>?) {
        val container = findViewById<LinearLayout>(R.id.containerPanel2Paths)
        container.removeAllViews()
        p2Buttons.clear()
        p2CheckBoxes.clear()

        if (networkPresets.isEmpty()) {
            val tvEmpty = TextView(this).apply {
                setText(R.string.chooser_no_network_paths)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            }
            container.addView(tvEmpty)
            return
        }

        networkPresets.forEachIndexed { index, preset ->
            val isTemp24h = activeTempP2 != null &&
                preset.fsId == activeTempP2.first &&
                preset.path == activeTempP2.second
            val (row, cb, btn) = createPathRow(
                preset = preset,
                isTempChecked = isTemp24h,
                onCheckToggled = { checked ->
                    if (checked) {
                        Prefs.setTempDefaultP2(prefs, preset)
                        p2CheckBoxes.forEachIndexed { i, box -> box.isChecked = (i == index) }
                        onPanel2PathClicked(index)
                    } else {
                        Prefs.setTempDefaultP2(prefs, null)
                        startTimer(INITIAL_TIMER_MS)
                    }
                },
                onPathClicked = { onPanel2PathClicked(index) }
            )
            p2CheckBoxes.add(cb)
            p2Buttons.add(btn)
            container.addView(row)
        }
    }

    private fun createPathRow(
        preset: PresetPath,
        isTempChecked: Boolean,
        onCheckToggled: (Boolean) -> Unit,
        onPathClicked: () -> Unit
    ): Triple<LinearLayout, CheckBox, MaterialButton> {
        val density = resources.displayMetrics.density
        val marginBottom = (6 * density).toInt()
        val padV = (8 * density).toInt()
        val padH = (12 * density).toInt()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                this.bottomMargin = marginBottom
            }
        }

        val cb = CheckBox(this).apply {
            text = getString(R.string.chooser_default_24h_short)
            textSize = 11f
            isChecked = isTempChecked
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, (4 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (4 * density).toInt()
            }
            setOnClickListener {
                onCheckToggled(isChecked)
            }
        }

        val btn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            val prefix = if (preset.isNetwork) "🌐 " else "📁 "
            text = if (preset.isNetwork) {
                "$prefix${preset.label}"
            } else {
                "$prefix${preset.label}\n${preset.path}"
            }
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            isAllCaps = false
            isSingleLine = false
            maxLines = 6
            ellipsize = null
            cornerRadius = (10 * density).toInt()
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            setOnClickListener { onPathClicked() }
        }

        row.addView(cb)
        row.addView(btn)
        return Triple(row, cb, btn)
    }

    private fun onActivePanelClicked(panel: Int) {
        activePanel = panel
        activePanelTapped = true
        updateSelectionStyles()
        onAnyRegionTapped()
    }

    private fun onPanel1PathClicked(index: Int) {
        selectedP1Index = index
        panel1Tapped = true
        updateSelectionStyles()
        onAnyRegionTapped()
    }

    private fun onPanel2PathClicked(index: Int) {
        selectedP2Index = index
        panel2Tapped = true
        updateSelectionStyles()
        onAnyRegionTapped()
    }

    private fun onAnyRegionTapped() {
        if (activePanelTapped && panel1Tapped && panel2Tapped) {
            launchTargetPicker()
        } else {
            startTimer(INITIAL_TIMER_MS)
        }
    }

    private fun updateSelectionStyles() {
        val density = resources.displayMetrics.density
        val selectedBg = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimary,
            0xFF2E7D32.toInt()
        )
        val selectedFg = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnPrimary,
            0xFFFFFFFF.toInt()
        )
        val defaultTextColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface,
            0xFF1C1B1F.toInt()
        )
        val outlineColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOutline,
            0xFF79747E.toInt()
        )
        val transparent = ColorStateList.valueOf(0x00000000)

        fun styleButton(btn: MaterialButton, selected: Boolean) {
            if (selected) {
                btn.backgroundTintList = ColorStateList.valueOf(selectedBg)
                btn.setTextColor(selectedFg)
                btn.strokeColor = ColorStateList.valueOf(selectedBg)
                btn.strokeWidth = (2 * density).toInt()
            } else {
                btn.backgroundTintList = transparent
                btn.setTextColor(defaultTextColor)
                btn.strokeColor = ColorStateList.valueOf(outlineColor)
                btn.strokeWidth = (1 * density).toInt()
            }
        }

        styleButton(btnPanel1, activePanel == 0)
        styleButton(btnPanel2, activePanel == 1)
        p1Buttons.forEachIndexed { idx, btn -> styleButton(btn, idx == selectedP1Index) }
        p2Buttons.forEachIndexed { idx, btn -> styleButton(btn, idx == selectedP2Index) }
    }

    private fun startTimer(durationMs: Long) {
        stopTimer()
        progressTimer.max = durationMs.toInt()
        progressTimer.progress = durationMs.toInt()
        progressTimer.visibility = View.VISIBLE

        countDownTimer = object : CountDownTimer(durationMs, TICK_MS) {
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
    }

    private fun resolveSafeTargetComponent(): ComponentName {
        val allowedPackage = prefs.getString(Prefs.KEY_TARGET_PACKAGE, Prefs.DEFAULT_TARGET_PACKAGE)
            ?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_TARGET_PACKAGE }
        val requested = intent.getStringExtra(Prefs.EXTRA_TARGET_COMPONENT)
            ?.let { ComponentName.unflattenFromString(it) }
        return if (requested != null && requested.packageName == allowedPackage) {
            requested
        } else {
            ComponentName(Prefs.DEFAULT_TARGET_PACKAGE, "pl.solidexplorer.SolidExplorerPicker")
        }
    }

    private fun launchTargetPicker() {
        if (launched) return
        launched = true
        stopTimer()

        val targetComponent = resolveSafeTargetComponent()
        val p1 = localPresets.getOrElse(selectedP1Index) { localPresets.first() }
        val p2 = if (selectedP2Index in networkPresets.indices) networkPresets[selectedP2Index] else null

        val forward = Intent(intent).apply {
            action = Intent.ACTION_GET_CONTENT
            if (type == null) type = "*/*"
            component = targetComponent
            removeExtra(Prefs.EXTRA_TARGET_COMPONENT)
            removeExtra(Prefs.EXTRA_ORIGINAL_ACTION)

            putExtra(Prefs.EXTRA_SOLID_PANEL, activePanel)
            putExtra(Prefs.EXTRA_SOLID_P1_FS_ID, p1.fsId)
            putExtra(Prefs.EXTRA_SOLID_P1_PATH, p1.path)
            if (p2 != null) {
                putExtra(Prefs.EXTRA_SOLID_P2_FS_ID, p2.fsId)
                putExtra(Prefs.EXTRA_SOLID_P2_PATH, p2.path)
            }

            addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

        try {
            startActivity(forward)
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        } catch (_: Throwable) {
            // Automatic fallback to system picker if Solid Explorer was uninstalled/disabled
            launched = false
            launchSystemPickerFallback()
        }
    }

    private fun launchSystemPickerFallback() {
        if (launched) return
        launched = true
        stopTimer()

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
