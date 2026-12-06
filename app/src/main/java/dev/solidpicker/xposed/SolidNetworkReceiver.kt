package dev.solidpicker.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives the synced list of network/cloud FileSystemDescriptors from SolidExplorerHook
 * running inside pl.solidexplorer2. Validates payload size and JSON structure before persisting.
 */
class SolidNetworkReceiver : BroadcastReceiver() {

    companion object {
        private const val MAX_PAYLOAD_CHARS = 65_536
        private const val MAX_ENTRIES = 100
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Prefs.ACTION_SYNC_NETWORKS_RESULT) return
        val rawJson = intent.getStringExtra(Prefs.EXTRA_NETWORKS_JSON) ?: return
        if (rawJson.length > MAX_PAYLOAD_CHARS) return

        val validated = PresetPath.fromJsonList(rawJson)
            .filter { it.isNetwork && it.label.length <= 200 && it.path.length <= 512 }
            .take(MAX_ENTRIES)

        val sanitizedJson = PresetPath.toJsonList(validated)
        val (prefs, _) = Prefs.openPrefs(context)
        if (prefs.getString(Prefs.KEY_SYNCED_NETWORKS, null) != sanitizedJson) {
            prefs.edit().putString(Prefs.KEY_SYNCED_NETWORKS, sanitizedJson).apply()
        }
    }
}
