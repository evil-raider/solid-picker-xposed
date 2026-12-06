package dev.solidpicker.xposed

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private var moduleActive = false

    private lateinit var etTargetPackage: TextInputEditText
    private lateinit var tvTargetStatus: TextView
    private lateinit var tvDefaultFolder: TextView
    private lateinit var tvTestResult: TextView
    private lateinit var containerPresetList: LinearLayout

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: result.data?.clipData?.let { clip ->
            if (clip.itemCount > 0) clip.getItemAt(0).uri else null
        }
        tvTestResult.text = if (result.resultCode == RESULT_OK && uri != null) {
            getString(R.string.test_result, formatPickedUri(uri))
        } else {
            getString(R.string.test_canceled)
        }
    }

    private val addLocalPresetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val parsed = PresetPath.parseExternalStorageTreeUri(uri) ?: return@registerForActivityResult
        val (absPath, relPath) = parsed
        val label = relPath.substringAfterLast('/').ifBlank { getString(R.string.default_folder_root) }
        addPreset(PresetPath(label = label, path = absPath, fsId = 0L))
    }

    private val pickDefaultFolderLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val parsed = PresetPath.parseExternalStorageTreeUri(uri) ?: return@registerForActivityResult
        val (_, relPath) = parsed
        prefs.edit().putString(Prefs.KEY_DEFAULT_FOLDER, relPath).apply()
        updateDefaultFolderDisplay()
        Toast.makeText(this, R.string.saved_toast, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val (openedPrefs, active) = Prefs.openPrefs(this)
        prefs = openedPrefs
        moduleActive = active

        bindStatusCard()
        bindTargetControls()
        bindPresetControls()
        bindBehaviorControls()
        bindTestControls()
    }

    private fun bindStatusCard() {
        val card = findViewById<MaterialCardView>(R.id.cardStatus)
        val tvTitle = findViewById<TextView>(R.id.tvStatusTitle)
        val tvDesc = findViewById<TextView>(R.id.tvStatusDesc)

        if (moduleActive) {
            card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_active_bg))
            val fg = ContextCompat.getColor(this, R.color.status_active_fg)
            tvTitle.setTextColor(fg)
            tvDesc.setTextColor(fg)
            tvTitle.setText(R.string.status_active_title)
            tvDesc.setText(R.string.status_active_desc)
        } else {
            card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_inactive_bg))
            val fg = ContextCompat.getColor(this, R.color.status_inactive_fg)
            tvTitle.setTextColor(fg)
            tvDesc.setTextColor(fg)
            tvTitle.setText(R.string.status_inactive_title)
            tvDesc.setText(R.string.status_inactive_desc)
        }
    }

    private fun bindTargetControls() {
        etTargetPackage = findViewById(R.id.etTargetPackage)
        tvTargetStatus = findViewById(R.id.tvTargetStatus)

        val currentTarget = prefs.getString(Prefs.KEY_TARGET_PACKAGE, Prefs.DEFAULT_TARGET_PACKAGE)
            ?: Prefs.DEFAULT_TARGET_PACKAGE
        etTargetPackage.setText(currentTarget)
        updateTargetStatus(currentTarget)

        findViewById<Button>(R.id.btnSaveTarget).setOnClickListener {
            val pkg = etTargetPackage.text?.toString()?.trim().orEmpty()
                .ifEmpty { Prefs.DEFAULT_TARGET_PACKAGE }
            etTargetPackage.setText(pkg)
            prefs.edit().putString(Prefs.KEY_TARGET_PACKAGE, pkg).apply()
            updateTargetStatus(pkg)
            Toast.makeText(this, R.string.saved_toast, Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnChooseApp).setOnClickListener {
            showInstalledPickerAppsDialog()
        }
    }

    private fun bindPresetControls() {
        bindSwitch(R.id.swShowChooser, Prefs.KEY_SHOW_CHOOSER_DIALOG, true)
        containerPresetList = findViewById(R.id.containerPresetList)
        renderPresetList()

        findViewById<Button>(R.id.btnAddLocalFolder).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                putExtra(Prefs.EXTRA_BYPASSED, true)
            }
            addLocalPresetLauncher.launch(intent)
        }

        findViewById<Button>(R.id.btnAddSolidNetwork).setOnClickListener {
            showSolidNetworksDialog()
        }
    }

    private fun renderPresetList() {
        containerPresetList.removeAllViews()
        val presets = Prefs.getPresets(prefs)
        val defaultIdx = prefs.getInt(Prefs.KEY_DEFAULT_PRESET_INDEX, 0)
            .coerceIn(0, (presets.size - 1).coerceAtLeast(0))

        val density = resources.displayMetrics.density
        val pad = (10 * density).toInt()
        val marginBottom = (8 * density).toInt()

        presets.forEachIndexed { index, preset ->
            val card = MaterialCardView(this).apply {
                radius = 12 * density
                strokeWidth = (1 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    this.bottomMargin = marginBottom
                }
            }

            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
            }

            // Full wrapped path text (never truncated)
            val prefix = if (preset.isNetwork) "🌐 " else "📁 "
            val tvLabel = TextView(this).apply {
                text = "$prefix${preset.label}"
                isSingleLine = false
                maxLines = 4
                ellipsize = null
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            }
            outer.addView(tvLabel)

            if (!preset.isNetwork) {
                val tvPath = TextView(this).apply {
                    text = preset.path
                    isSingleLine = false
                    maxLines = 6
                    ellipsize = null
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                }
                outer.addView(tvPath)
            }

            // Bottom row: "Default" checkbox + Delete button
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (4 * density).toInt()
                }
            }

            val cbDefault = CheckBox(this).apply {
                text = getString(R.string.preset_default_cb)
                isChecked = index == defaultIdx
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    prefs.edit().putInt(Prefs.KEY_DEFAULT_PRESET_INDEX, index).apply()
                    renderPresetList()
                }
            }
            row.addView(cbDefault)

            val btnUp = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.borderlessButtonStyle
            ).apply {
                text = "↑"
                minWidth = (36 * density).toInt()
                minimumWidth = (36 * density).toInt()
                isEnabled = index > 0
                setOnClickListener {
                    movePreset(index, index - 1)
                }
            }
            row.addView(btnUp)

            val btnDown = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.borderlessButtonStyle
            ).apply {
                text = "↓"
                minWidth = (36 * density).toInt()
                minimumWidth = (36 * density).toInt()
                isEnabled = index < presets.lastIndex
                setOnClickListener {
                    movePreset(index, index + 1)
                }
            }
            row.addView(btnDown)

            val btnDelete = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.borderlessButtonStyle
            ).apply {
                text = "✕"
                minWidth = (36 * density).toInt()
                minimumWidth = (36 * density).toInt()
                setOnClickListener {
                    removePresetAt(index)
                }
            }
            row.addView(btnDelete)

            outer.addView(row)
            card.addView(outer)
            containerPresetList.addView(card)
        }
    }

    private fun movePreset(fromIndex: Int, toIndex: Int) {
        val current = Prefs.getPresets(prefs).toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)

        val oldDefault = prefs.getInt(Prefs.KEY_DEFAULT_PRESET_INDEX, 0)
        val newDefault = when (oldDefault) {
            fromIndex -> toIndex
            toIndex -> fromIndex
            else -> oldDefault
        }.coerceIn(0, current.lastIndex)

        Prefs.savePresets(prefs, current)
        prefs.edit().putInt(Prefs.KEY_DEFAULT_PRESET_INDEX, newDefault).apply()
        renderPresetList()
    }

    private fun addPreset(newPreset: PresetPath) {
        val current = Prefs.getPresets(prefs).toMutableList()
        if (current.none { it.fsId == newPreset.fsId && it.path == newPreset.path }) {
            current.add(newPreset)
            Prefs.savePresets(prefs, current)
            renderPresetList()
            Toast.makeText(this, getString(R.string.preset_added_toast, newPreset.label), Toast.LENGTH_SHORT).show()
        }
    }

    private fun removePresetAt(index: Int) {
        val current = Prefs.getPresets(prefs).toMutableList()
        if (current.size <= 1) {
            Toast.makeText(this, R.string.preset_cannot_delete_last, Toast.LENGTH_SHORT).show()
            return
        }
        current.removeAt(index)
        val oldDefault = prefs.getInt(Prefs.KEY_DEFAULT_PRESET_INDEX, 0)
        val newDefault = when {
            oldDefault == index -> 0
            oldDefault > index -> oldDefault - 1
            else -> oldDefault
        }.coerceIn(0, current.lastIndex)

        Prefs.savePresets(prefs, current)
        prefs.edit().putInt(Prefs.KEY_DEFAULT_PRESET_INDEX, newDefault).apply()
        renderPresetList()
    }

    private fun showSolidNetworksDialog() {
        val synced = PresetPath.fromJsonList(prefs.getString(Prefs.KEY_SYNCED_NETWORKS, null))
        if (synced.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_pick_network_title)
                .setMessage(R.string.no_synced_networks)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val labels = synced.map { "🌐 ${it.label}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_pick_network_title)
            .setItems(labels) { _, which ->
                addPreset(synced[which])
            }
            .show()
    }

    private fun bindBehaviorControls() {
        bindSwitch(R.id.swEnabled, Prefs.KEY_ENABLED, true)
        bindSwitch(R.id.swGetContent, Prefs.KEY_REDIRECT_GET_CONTENT, true)
        bindSwitch(R.id.swOpenDocument, Prefs.KEY_REDIRECT_OPEN_DOCUMENT, true)
        bindSwitch(R.id.swTreeCreate, Prefs.KEY_REDIRECT_TREE_CREATE, true)
        bindSwitch(R.id.swOverrideInitial, Prefs.KEY_OVERRIDE_INITIAL_URI, true)
        bindSwitch(R.id.swSolidSkipRecents, Prefs.KEY_SOLID_SKIP_RECENTS, true)
        bindSwitch(R.id.swSolidPinFolders, Prefs.KEY_SOLID_PIN_FOLDERS, true)
        bindSwitch(R.id.swSolidJumpButton, Prefs.KEY_SOLID_JUMP_BUTTON, true)
        bindSwitch(R.id.swDebugLog, Prefs.KEY_DEBUG_LOG, true)

        val tvJumpAlpha = findViewById<TextView>(R.id.tvJumpAlpha)
        val sliderJumpAlpha = findViewById<com.google.android.material.slider.Slider>(R.id.sliderJumpAlpha)
        val currentAlpha = prefs.getInt(Prefs.KEY_SOLID_JUMP_ALPHA, Prefs.DEFAULT_JUMP_ALPHA)
            .coerceIn(15, 100)
        val snappedAlpha = ((currentAlpha + 2) / 5) * 5
        sliderJumpAlpha.value = snappedAlpha.toFloat()
        tvJumpAlpha.text = getString(R.string.pref_solid_jump_alpha, snappedAlpha)
        sliderJumpAlpha.addOnChangeListener { _, value, _ ->
            val pct = value.toInt().coerceIn(15, 100)
            tvJumpAlpha.text = getString(R.string.pref_solid_jump_alpha, pct)
            prefs.edit().putInt(Prefs.KEY_SOLID_JUMP_ALPHA, pct).apply()
        }

        tvDefaultFolder = findViewById(R.id.tvDefaultFolder)
        updateDefaultFolderDisplay()

        findViewById<Button>(R.id.btnPickDefaultFolder).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                putExtra(Prefs.EXTRA_BYPASSED, true)
            }
            pickDefaultFolderLauncher.launch(intent)
        }

        findViewById<Button>(R.id.btnResetDefaultFolder).setOnClickListener {
            prefs.edit().putString(Prefs.KEY_DEFAULT_FOLDER, "").apply()
            updateDefaultFolderDisplay()
            Toast.makeText(this, R.string.saved_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateDefaultFolderDisplay() {
        val folder = prefs.getString(Prefs.KEY_DEFAULT_FOLDER, Prefs.DEFAULT_FOLDER)?.trim().orEmpty()
        val display = if (folder.isEmpty()) {
            getString(R.string.default_folder_root)
        } else {
            "/storage/emulated/0/$folder"
        }
        tvDefaultFolder.text = getString(R.string.default_folder_display, display)
    }

    private fun bindSwitch(viewId: Int, key: String, defaultValue: Boolean) {
        val sw = findViewById<MaterialSwitch>(viewId)
        sw.isChecked = prefs.getBoolean(key, defaultValue)
        sw.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(key, isChecked).apply()
        }
    }

    private fun bindTestControls() {
        tvTestResult = findViewById(R.id.tvTestResult)

        findViewById<Button>(R.id.btnTestGetContent).setOnClickListener {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            pickerLauncher.launch(intent)
        }

        findViewById<Button>(R.id.btnTestOpenDoc).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            pickerLauncher.launch(intent)
        }

        findViewById<Button>(R.id.btnTestOpenTree).setOnClickListener {
            pickerLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
        }
    }

    private fun updateTargetStatus(packageName: String) {
        val appInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        if (appInfo == null) {
            tvTargetStatus.text = getString(R.string.target_status_not_found, packageName)
            return
        }

        val label = packageManager.getApplicationLabel(appInfo).toString()
        val hasGetContent = queryActivitiesCompat(
            Intent(Intent.ACTION_GET_CONTENT).setPackage(packageName).setType("*/*")
        ).isNotEmpty()
        val hasProvider = queryProvidersCompat(
            Intent("android.content.action.DOCUMENTS_PROVIDER").setPackage(packageName)
        ).isNotEmpty()

        val caps = buildList {
            if (hasGetContent) add(getString(R.string.cap_get_content))
            if (hasProvider) add(getString(R.string.cap_provider))
        }.ifEmpty { listOf(getString(R.string.cap_none)) }

        tvTargetStatus.text = getString(
            R.string.target_status_found,
            label,
            caps.joinToString(", ")
        )
    }

    private fun showInstalledPickerAppsDialog() {
        val excluded = setOf("com.google.android.documentsui", "com.android.documentsui", packageName)
        val candidates = linkedMapOf<String, String>()

        val getContentApps = queryActivitiesCompat(
            Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
        )
        for (ri in getContentApps) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg in excluded) continue
            val label = ri.loadLabel(packageManager).toString()
            candidates.putIfAbsent(pkg, "$label ($pkg)")
        }

        val providerApps = queryProvidersCompat(
            Intent("android.content.action.DOCUMENTS_PROVIDER")
        )
        for (ri in providerApps) {
            val pkg = ri.providerInfo?.packageName ?: continue
            if (pkg in excluded) continue
            val label = ri.loadLabel(packageManager).toString()
            candidates.putIfAbsent(pkg, "$label ($pkg)")
        }

        if (candidates.isEmpty()) {
            Toast.makeText(this, R.string.no_picker_apps, Toast.LENGTH_SHORT).show()
            return
        }

        val entries = candidates.entries.sortedBy { it.value.lowercase() }
        val labels = entries.map { it.value }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_pick_app_title)
            .setItems(labels) { _, which ->
                val selectedPkg = entries[which].key
                etTargetPackage.setText(selectedPkg)
                prefs.edit().putString(Prefs.KEY_TARGET_PACKAGE, selectedPkg).apply()
                updateTargetStatus(selectedPkg)
                Toast.makeText(this, R.string.saved_toast, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    @Suppress("DEPRECATION")
    private fun queryActivitiesCompat(intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            packageManager.queryIntentActivities(intent, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryProvidersCompat(intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentContentProviders(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            packageManager.queryIntentContentProviders(intent, 0)
        }
    }

    private fun formatPickedUri(uri: Uri): String {
        val displayName = try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }

        var decoded = uri.toString()
        repeat(3) {
            val next = Uri.decode(decoded)
            if (next == decoded) return@repeat
            decoded = next
        }

        return if (!displayName.isNullOrBlank()) {
            "$displayName\n$decoded"
        } else {
            decoded
        }
    }
}
