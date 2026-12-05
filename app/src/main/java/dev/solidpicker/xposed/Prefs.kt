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
    const val KEY_DEBUG_LOG = "debug_log"

    const val DEFAULT_TARGET_PACKAGE = "pl.solidexplorer2"
    const val DEFAULT_FOLDER = ""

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
}
