package dev.solidpicker.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives the synced list of network/cloud FileSystemDescriptors from SolidExplorerHook
 * running inside pl.solidexplorer2.
 */
class SolidNetworkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Prefs.ACTION_SYNC_NETWORKS_RESULT) return
        val json = intent.getStringExtra(Prefs.EXTRA_NETWORKS_JSON) ?: return
        val (prefs, _) = Prefs.openPrefs(context)
        prefs.edit().putString(Prefs.KEY_SYNCED_NETWORKS, json).apply()
    }
}
