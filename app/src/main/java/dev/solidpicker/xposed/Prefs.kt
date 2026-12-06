package dev.solidpicker.xposed

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val PREFS_NAME = "solid_picker_prefs"

    const val KEY_ENABLED = "enabled"
    const val KEY_TARGET_PACKAGE = "target_package"
    const val KEY_REDIRECT_GET_CONTENT = "redirect_get_content"
    const val KEY_REDIRECT_OPEN_DOCUMENT = "redirect_open_document"
    const val KEY_REDIRECT_TREE_CREATE = "redirect_tree_create"
    const val KEY_OVERRIDE_INITIAL_URI = "override_initial_uri"
    const val KEY_DEFAULT_FOLDER = "default_folder"
    const val KEY_SOLID_SKIP_RECENTS = "solid_skip_recents"
    const val KEY_SHOW_CHOOSER_DIALOG = "show_chooser_dialog"
    const val KEY_PRESET_PATHS = "preset_paths"
    const val KEY_DEFAULT_PRESET_INDEX = "default_preset_index" // legacy fallback
    const val KEY_DEFAULT_LOCAL_PATH = "default_local_path"
    const val KEY_DEFAULT_NETWORK_KEY = "default_network_key"
    const val KEY_SYNCED_NETWORKS = "synced_networks"
    const val KEY_SOLID_PIN_FOLDERS = "solid_pin_folders"
    const val KEY_SOLID_JUMP_BUTTON = "solid_jump_button"
    const val KEY_SOLID_JUMP_ALPHA = "solid_jump_alpha"
    const val KEY_DEBUG_LOG = "debug_log"

    const val DEFAULT_JUMP_ALPHA = 60

    // 24-hour temporary default per panel
    const val KEY_TEMP_P1_PATH = "temp_default_p1_path"
    const val KEY_TEMP_P1_EXPIRES = "temp_default_p1_expires"
    const val KEY_TEMP_P2_FS_ID = "temp_default_p2_fs_id"
    const val KEY_TEMP_P2_PATH = "temp_default_p2_path"
    const val KEY_TEMP_P2_EXPIRES = "temp_default_p2_expires"

    const val DEFAULT_TARGET_PACKAGE = "pl.solidexplorer2"
    const val DEFAULT_FOLDER = ""
    const val DAY_MS = 24L * 60L * 60L * 1000L

    // Cross-process Intent extras
    const val EXTRA_BYPASSED = "dev.solidpicker.xposed.EXTRA_BYPASSED"
    const val EXTRA_SOLID_PANEL = "dev.solidpicker.xposed.EXTRA_SOLID_PANEL"
    const val EXTRA_SOLID_P1_FS_ID = "dev.solidpicker.xposed.EXTRA_SOLID_P1_FS_ID"
    const val EXTRA_SOLID_P1_PATH = "dev.solidpicker.xposed.EXTRA_SOLID_P1_PATH"
    const val EXTRA_SOLID_P2_FS_ID = "dev.solidpicker.xposed.EXTRA_SOLID_P2_FS_ID"
    const val EXTRA_SOLID_P2_PATH = "dev.solidpicker.xposed.EXTRA_SOLID_P2_PATH"
    const val EXTRA_TARGET_COMPONENT = "dev.solidpicker.xposed.EXTRA_TARGET_COMPONENT"
    const val EXTRA_ORIGINAL_ACTION = "dev.solidpicker.xposed.EXTRA_ORIGINAL_ACTION"

    // Network sync broadcast between SolidExplorerHook and SolidPicker app
    const val ACTION_SYNC_NETWORKS_RESULT = "dev.solidpicker.xposed.ACTION_SYNC_NETWORKS_RESULT"
    const val EXTRA_NETWORKS_JSON = "dev.solidpicker.xposed.EXTRA_NETWORKS_JSON"

    @SuppressLint("WorldReadableFiles")
    @Suppress("DEPRECATION")
    fun openPrefs(context: Context): Pair<SharedPreferences, Boolean> {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
            prefs to true
        } catch (_: SecurityException) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs to false
        }
    }

    fun getPresets(prefs: SharedPreferences): List<PresetPath> {
        val list = PresetPath.fromJsonList(prefs.getString(KEY_PRESET_PATHS, null))
        return list.ifEmpty { PresetPath.defaultPresets() }
    }

    fun savePresets(prefs: SharedPreferences, items: List<PresetPath>) {
        prefs.edit().putString(KEY_PRESET_PATHS, PresetPath.toJsonList(items)).apply()
    }

    fun networkKey(preset: PresetPath): String = "${preset.fsId}:${preset.path}"

    fun getDefaultLocalIndex(prefs: SharedPreferences, localPresets: List<PresetPath>): Int {
        if (localPresets.isEmpty()) return 0
        val savedPath = prefs.getString(KEY_DEFAULT_LOCAL_PATH, null)
        if (!savedPath.isNullOrBlank()) {
            val idx = localPresets.indexOfFirst { it.path == savedPath }
            if (idx >= 0) return idx
        }
        // Fallback to legacy single index if present
        val allPresets = getPresets(prefs)
        val legacy = allPresets.getOrNull(prefs.getInt(KEY_DEFAULT_PRESET_INDEX, 0))
        if (legacy != null && !legacy.isNetwork) {
            val idx = localPresets.indexOfFirst { it.path == legacy.path }
            if (idx >= 0) return idx
        }
        return 0
    }

    fun getDefaultNetworkIndex(prefs: SharedPreferences, networkPresets: List<PresetPath>): Int {
        if (networkPresets.isEmpty()) return -1
        val savedKey = prefs.getString(KEY_DEFAULT_NETWORK_KEY, null)
        if (!savedKey.isNullOrBlank()) {
            val idx = networkPresets.indexOfFirst { networkKey(it) == savedKey }
            if (idx >= 0) return idx
        }
        val allPresets = getPresets(prefs)
        val legacy = allPresets.getOrNull(prefs.getInt(KEY_DEFAULT_PRESET_INDEX, 0))
        if (legacy != null && legacy.isNetwork) {
            val idx = networkPresets.indexOfFirst { networkKey(it) == networkKey(legacy) }
            if (idx >= 0) return idx
        }
        return 0
    }

    fun getActiveTempDefaultP1(prefs: SharedPreferences): String? {
        val expires = prefs.getLong(KEY_TEMP_P1_EXPIRES, 0L)
        if (System.currentTimeMillis() >= expires) return null
        return prefs.getString(KEY_TEMP_P1_PATH, null)?.takeIf { it.isNotBlank() }
    }

    fun setTempDefaultP1(prefs: SharedPreferences, path: String?) {
        prefs.edit().apply {
            if (path.isNullOrBlank()) {
                remove(KEY_TEMP_P1_PATH)
                remove(KEY_TEMP_P1_EXPIRES)
            } else {
                putString(KEY_TEMP_P1_PATH, path)
                putLong(KEY_TEMP_P1_EXPIRES, System.currentTimeMillis() + DAY_MS)
            }
        }.apply()
    }

    fun getActiveTempDefaultP2(prefs: SharedPreferences): Pair<Long, String>? {
        val expires = prefs.getLong(KEY_TEMP_P2_EXPIRES, 0L)
        if (System.currentTimeMillis() >= expires) return null
        val fsId = prefs.getLong(KEY_TEMP_P2_FS_ID, -1L)
        val path = prefs.getString(KEY_TEMP_P2_PATH, null) ?: return null
        if (fsId <= 0L) return null
        return fsId to path
    }

    fun setTempDefaultP2(prefs: SharedPreferences, preset: PresetPath?) {
        prefs.edit().apply {
            if (preset == null) {
                remove(KEY_TEMP_P2_FS_ID)
                remove(KEY_TEMP_P2_PATH)
                remove(KEY_TEMP_P2_EXPIRES)
            } else {
                putLong(KEY_TEMP_P2_FS_ID, preset.fsId)
                putString(KEY_TEMP_P2_PATH, preset.path)
                putLong(KEY_TEMP_P2_EXPIRES, System.currentTimeMillis() + DAY_MS)
            }
        }.apply()
    }
}
