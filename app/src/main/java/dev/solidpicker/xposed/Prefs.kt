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
    const val KEY_DEFAULT_PRESET_INDEX = "default_preset_index"
    const val KEY_SYNCED_NETWORKS = "synced_networks"
    const val KEY_DEBUG_LOG = "debug_log"

    const val DEFAULT_TARGET_PACKAGE = "pl.solidexplorer2"
    const val DEFAULT_FOLDER = ""

    // Cross-process Intent extras
    const val EXTRA_BYPASSED = "dev.solidpicker.xposed.EXTRA_BYPASSED"
    const val EXTRA_SOLID_PANEL = "dev.solidpicker.xposed.EXTRA_SOLID_PANEL"
    const val EXTRA_SOLID_FS_ID = "dev.solidpicker.xposed.EXTRA_SOLID_FS_ID"
    const val EXTRA_SOLID_PATH = "dev.solidpicker.xposed.EXTRA_SOLID_PATH"
    const val EXTRA_TARGET_COMPONENT = "dev.solidpicker.xposed.EXTRA_TARGET_COMPONENT"
    const val EXTRA_ORIGINAL_ACTION = "dev.solidpicker.xposed.EXTRA_ORIGINAL_ACTION"

    // Network sync broadcast between SolidExplorerHook and SolidPicker app
    const val ACTION_SYNC_NETWORKS_RESULT = "dev.solidpicker.xposed.ACTION_SYNC_NETWORKS_RESULT"
    const val EXTRA_NETWORKS_JSON = "dev.solidpicker.xposed.EXTRA_NETWORKS_JSON"

    /**
     * LSPosed intercepts MODE_WORLD_READABLE when xposedsharedprefs=true and the module is active.
     * If the module is not active in LSPosed, Android throws SecurityException.
     */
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
}
