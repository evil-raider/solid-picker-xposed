package dev.solidpicker.xposed

import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject

data class PresetPath(
    val label: String,
    val path: String,
    val fsId: Long = 0L // 0 = LocalStorage, >0 = Solid Explorer FileSystemDescriptor.mId (SMB/SFTP/Cloud)
) {
    val isNetwork: Boolean get() = fsId > 0L

    fun toJson(): JSONObject = JSONObject().apply {
        put("label", label)
        put("path", path)
        put("fsId", fsId)
    }

    companion object {
        fun defaultPresets(): List<PresetPath> = listOf(
            PresetPath("Внутренняя память", "/storage/emulated/0", 0L),
            PresetPath("Download", "/storage/emulated/0/Download", 0L)
        )

        fun fromJsonList(json: String?): List<PresetPath> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val label = obj.optString("label")
                        if (label.isBlank()) continue
                        val path = obj.optString("path").ifBlank { "/" }
                        val fsId = obj.optLong("fsId", 0L)
                        add(PresetPath(label, path, fsId))
                    }
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }

        fun toJsonList(items: List<PresetPath>): String {
            val arr = JSONArray()
            items.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        /**
         * Converts an ACTION_OPEN_DOCUMENT_TREE result URI (from com.android.externalstorage.documents)
         * into a pair of (absolutePath, relativePathFromPrimary).
         */
        fun parseExternalStorageTreeUri(treeUri: Uri): Pair<String, String>? {
            return try {
                val docId = DocumentsContract.getTreeDocumentId(treeUri) ?: return null
                val parts = docId.split(":", limit = 2)
                if (parts.isEmpty()) return null
                val volume = parts[0]
                val rel = if (parts.size > 1) parts[1].trim('/') else ""
                val base = if (volume.equals("primary", ignoreCase = true)) {
                    "/storage/emulated/0"
                } else {
                    "/storage/$volume"
                }
                val abs = if (rel.isEmpty()) base else "$base/$rel"
                abs to rel
            } catch (_: Throwable) {
                null
            }
        }
    }
}
