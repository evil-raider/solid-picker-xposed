package dev.solidpicker.xposed

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private var moduleActive = false

    private lateinit var etTargetPackage: TextInputEditText
    private lateinit var tvTargetStatus: TextView
    private lateinit var etDefaultFolder: TextInputEditText
    private lateinit var tvTestResult: TextView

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val (openedPrefs, active) = Prefs.openPrefs(this)
        prefs = openedPrefs
        moduleActive = active

        bindStatusCard()
        bindTargetControls()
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

    private fun bindBehaviorControls() {
        bindSwitch(R.id.swEnabled, Prefs.KEY_ENABLED, true)
        bindSwitch(R.id.swGetContent, Prefs.KEY_REDIRECT_GET_CONTENT, true)
        bindSwitch(R.id.swOpenDocument, Prefs.KEY_REDIRECT_OPEN_DOCUMENT, true)
        bindSwitch(R.id.swTreeCreate, Prefs.KEY_REDIRECT_TREE_CREATE, true)
        bindSwitch(R.id.swOverrideInitial, Prefs.KEY_OVERRIDE_INITIAL_URI, true)
        bindSwitch(R.id.swSolidSkipRecents, Prefs.KEY_SOLID_SKIP_RECENTS, true)
        bindSwitch(R.id.swDebugLog, Prefs.KEY_DEBUG_LOG, true)

        etDefaultFolder = findViewById(R.id.etDefaultFolder)
        etDefaultFolder.setText(prefs.getString(Prefs.KEY_DEFAULT_FOLDER, Prefs.DEFAULT_FOLDER))
        etDefaultFolder.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString(Prefs.KEY_DEFAULT_FOLDER, s?.toString()?.trim().orEmpty()).apply()
            }
        })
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

    private fun formatPickedUri(uri: android.net.Uri): String {
        val displayName = try {
            contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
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
            val next = android.net.Uri.decode(decoded)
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
