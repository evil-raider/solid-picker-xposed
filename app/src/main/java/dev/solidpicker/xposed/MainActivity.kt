package dev.solidpicker.xposed

import android.content.ActivityNotFoundException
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
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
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
        val parsed = PresetPath.parseExternalStorageTreeUri(uri)
        if (parsed == null) {
            Toast.makeText(this, R.string.err_unsupported_folder_provider, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val label = parsed.relativePath.substringAfterLast('/').ifBlank {
            if (parsed.volume.equals("primary", ignoreCase = true)) {
                getString(R.string.default_folder_root)
            } else {
                parsed.volume
            }
        }
        addPreset(PresetPath(label = label, path = parsed.absolutePath, fsId = 0L))
    }

    private val pickDefaultFolderLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val parsed = PresetPath.parseExternalStorageTreeUri(uri)
        if (parsed == null) {
            Toast.makeText(this, R.string.err_unsupported_folder_provider, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val valueToSave = if (parsed.volume.equals("primary", ignoreCase = true) && parsed.relativePath.isEmpty()) {
            ""
        } else {
            parsed.documentId
        }
        prefs.edit().putString(Prefs.KEY_DEFAULT_FOLDER, valueToSave).apply()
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

    private fun safeLaunch(launcher: ActivityResultLauncher<Intent>, intent: Intent) {
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.err_no_picker_handler, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, R.string.err_no_picker_handler, Toast.LENGTH_SHORT).show()
        }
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
            val raw = etTargetPackage.text?.toString()?.trim().orEmpty()
            val pkg = raw.replace(Regex("\\s+"), "").ifEmpty { Prefs.DEFAULT_TARGET_PACKAGE }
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
            safeLaunch(addLocalPresetLauncher, intent)
        }

        findViewById<Button>(R.id.btnAddSolidNetwork).setOnClickListener {
            showSolidNetworksDialog()
        }
    }

    private fun renderPresetList() {
        containerPresetList.removeAllViews()
        val allPresets = Prefs.getPresets(prefs)
        val locals = allPresets.filter { !it.isNetwork }
        val networks = allPresets.filter { it.isNetwork }

        val defaultLocalIdx = Prefs.getDefaultLocalIndex(prefs, locals)
        val defaultNetworkIdx = Prefs.getDefaultNetworkIndex(prefs, networks)

        renderPresetGroup(
            headerRes = R.string.preset_group_local,
            items = locals,
            defaultIndex = defaultLocalIdx,
            isNetworkGroup = false
        )
        if (networks.isNotEmpty()) {
            renderPresetGroup(
                headerRes = R.string.preset_group_network,
                items = networks,
                defaultIndex = defaultNetworkIdx,
                isNetworkGroup = true
            )
        }
    }

    private fun renderPresetGroup(
        headerRes: Int,
        items: List<PresetPath>,
        defaultIndex: Int,
        isNetworkGroup: Boolean
    ) {
        val density = resources.displayMetrics.density
        val pad = (10 * density).toInt()
        val marginBottom = (8 * density).toInt()

        val tvHeader = TextView(this).apply {
            setText(headerRes)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
                this.bottomMargin = (6 * density).toInt()
            }
        }
        containerPresetList.addView(tvHeader)

        items.forEachIndexed { index, preset ->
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
                isChecked = index == defaultIndex
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    if (isNetworkGroup) {
                        prefs.edit().putString(Prefs.KEY_DEFAULT_NETWORK_KEY, Prefs.networkKey(preset)).apply()
                    } else {
                        prefs.edit().putString(Prefs.KEY_DEFAULT_LOCAL_PATH, preset.path).apply()
                    }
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
                    movePresetWithinGroup(isNetworkGroup, index, index - 1)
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
                isEnabled = index < items.lastIndex
                setOnClickListener {
                    movePresetWithinGroup(isNetworkGroup, index, index + 1)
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
                    removePresetFromGroup(isNetworkGroup, index)
                }
            }
            row.addView(btnDelete)

            outer.addView(row)
            card.addView(outer)
            containerPresetList.addView(card)
        }
    }

    private fun movePresetWithinGroup(isNetworkGroup: Boolean, fromIndex: Int, toIndex: Int) {
        val all = Prefs.getPresets(prefs)
        val locals = all.filter { !it.isNetwork }.toMutableList()
        val networks = all.filter { it.isNetwork }.toMutableList()
        val group = if (isNetworkGroup) networks else locals
        if (fromIndex !in group.indices || toIndex !in group.indices) return
        val item = group.removeAt(fromIndex)
        group.add(toIndex, item)
        Prefs.savePresets(prefs, locals + networks)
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

    private fun removePresetFromGroup(isNetworkGroup: Boolean, indexInGroup: Int) {
        val all = Prefs.getPresets(prefs)
        val locals = all.filter { !it.isNetwork }.toMutableList()
        val networks = all.filter { it.isNetwork }.toMutableList()

        if (!isNetworkGroup) {
            if (locals.size <= 1) {
                Toast.makeText(this, R.string.preset_cannot_delete_last, Toast.LENGTH_SHORT).show()
                return
            }
            if (indexInGroup !in locals.indices) return
            locals.removeAt(indexInGroup)
        } else {
            if (indexInGroup !in networks.indices) return
            networks.removeAt(indexInGroup)
        }

        Prefs.savePresets(prefs, locals + networks)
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
        bindSwitch(R.id.swDebugLog, Prefs.KEY_DEBUG_LOG, false)

        val tvJumpAlpha = findViewById<TextView>(R.id.tvJumpAlpha)
        val sliderJumpAlpha = findViewById<Slider>(R.id.sliderJumpAlpha)
        val currentAlpha = prefs.getInt(Prefs.KEY_SOLID_JUMP_ALPHA, Prefs.DEFAULT_JUMP_ALPHA)
            .coerceIn(15, 100)
        val snappedAlpha = ((currentAlpha + 2) / 5) * 5
        sliderJumpAlpha.value = snappedAlpha.toFloat()
        tvJumpAlpha.text = getString(R.string.pref_solid_jump_alpha, snappedAlpha)
        sliderJumpAlpha.addOnChangeListener { _, value, _ ->
            val pct = value.toInt().coerceIn(15, 100)
            tvJumpAlpha.text = getString(R.string.pref_solid_jump_alpha, pct)
        }
        sliderJumpAlpha.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                val pct = slider.value.toInt().coerceIn(15, 100)
                prefs.edit().putInt(Prefs.KEY_SOLID_JUMP_ALPHA, pct).apply()
            }
        })

        tvDefaultFolder = findViewById(R.id.tvDefaultFolder)
        updateDefaultFolderDisplay()

        findViewById<Button>(R.id.btnPickDefaultFolder).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                putExtra(Prefs.EXTRA_BYPASSED, true)
            }
            safeLaunch(pickDefaultFolderLauncher, intent)
        }

        findViewById<Button>(R.id.btnResetDefaultFolder).setOnClickListener {
            prefs.edit().putString(Prefs.KEY_DEFAULT_FOLDER, "").apply()
            updateDefaultFolderDisplay()
            Toast.makeText(this, R.string.saved_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateDefaultFolderDisplay() {
        val folder = prefs.getString(Prefs.KEY_DEFAULT_FOLDER, Prefs.DEFAULT_FOLDER)?.trim().orEmpty()
        val display = when {
            folder.isEmpty() -> getString(R.string.default_folder_root)
            folder.contains(":") -> {
                val parts = folder.split(":", limit = 2)
                val vol = parts[0]
                val rel = parts.getOrElse(1) { "" }.trim('/')
                val base = if (vol.equals("primary", ignoreCase = true)) "/storage/emulated/0" else "/storage/$vol"
                if (rel.isEmpty()) base else "$base/$rel"
            }
            else -> "/storage/emulated/0/${folder.trim('/')}"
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
            safeLaunch(pickerLauncher, intent)
        }

        findViewById<Button>(R.id.btnTestOpenDoc).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            safeLaunch(pickerLauncher, intent)
        }

        findViewById<Button>(R.id.btnTestOpenTree).setOnClickListener {
            safeLaunch(pickerLauncher, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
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
