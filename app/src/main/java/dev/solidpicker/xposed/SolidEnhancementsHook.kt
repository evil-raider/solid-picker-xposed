package dev.solidpicker.xposed

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.ConcurrentHashMap

/**
 * Adds two enhancements inside Solid Explorer (both main app and picker):
 * 1. Per-folder pinned directories (pinned folders stay at the very top of their parent directory,
 *    toggled via the selection overflow menu with a 📌 indicator).
 * 2. Floating cyclic jump button (⇅) to toggle between the start of folders and start of files.
 */
object SolidEnhancementsHook {

    private const val TAG = "[SolidPicker/Enhance]"
    private const val PINNED_PREFS_NAME = "solidpicker_pinned_folders"
    private const val MENU_ID_PIN_TOGGLE = 0x7F0F9991
    private const val JUMP_BUTTON_TAG = "solidpicker_jump_btn"
    private const val PIN_PREFIX = "📌 "

    private const val SE_FILE_CLASS = "pl.solidexplorer.filesystem.SEFile"
    private const val PANEL_CLASS = "pl.solidexplorer.panel.Panel"
    private const val SOLID_ADAPTER_CLASS = "pl.solidexplorer.common.SolidAdapter"
    private const val POPUP_MENU_CLASS = "androidx.appcompat.widget.PopupMenu"
    private const val SOLID_MAIN_ACTIVITY = "pl.solidexplorer.SolidExplorer"
    private const val SOLID_PICKER_ACTIVITY = "pl.solidexplorer.SolidExplorerPicker"

    private val COMPARATOR_CLASSES = listOf(
        "pl.solidexplorer.common.ordering.FileNameComparator",
        "pl.solidexplorer.common.ordering.FileDateComparator",
        "pl.solidexplorer.common.ordering.FileSizeComparator",
        "pl.solidexplorer.common.ordering.FileTypeComparator"
    )

    private val modulePrefs: XSharedPreferences by lazy {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.PREFS_NAME).apply {
            makeWorldReadable()
        }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var pinnedPrefs: SharedPreferences? = null

    // parentPath -> Set of pinned folder names (cached in memory for O(1) compare())
    private val pinnedCache = ConcurrentHashMap<String, Set<String>>()

    @Volatile
    private var pinEnabledCached = true

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        val seFileClass = XposedHelpers.findClassIfExists(SE_FILE_CLASS, cl) ?: return

        hookComparators(cl, seFileClass)
        hookOverflowMenu(cl, seFileClass)
        hookPinVisualBadge(cl, seFileClass)
        hookActivityJumpButton(cl, seFileClass)
    }

    private fun ensurePinnedPrefs(context: Context): SharedPreferences? {
        if (pinnedPrefs == null) {
            appContext = context.applicationContext
            pinnedPrefs = context.applicationContext.getSharedPreferences(
                PINNED_PREFS_NAME,
                Context.MODE_PRIVATE
            )
            loadAllPinnedIntoCache()
        }
        return pinnedPrefs
    }

    private fun loadAllPinnedIntoCache() {
        val sp = pinnedPrefs ?: return
        pinnedCache.clear()
        for ((key, value) in sp.all) {
            @Suppress("UNCHECKED_CAST")
            val set = (value as? Set<String>)?.toSet() ?: continue
            if (set.isNotEmpty()) {
                pinnedCache[key] = set
            }
        }
    }

    private fun normalizeParent(path: String?): String {
        if (path.isNullOrBlank()) return "/"
        return path.trimEnd('/').ifEmpty { "/" }
    }

    private fun isPinned(parentPath: String?, folderName: String?): Boolean {
        if (folderName.isNullOrEmpty()) return false
        val key = normalizeParent(parentPath)
        return pinnedCache[key]?.contains(folderName) == true
    }

    private fun setPinned(context: Context, parentPath: String?, folderNames: List<String>, pin: Boolean) {
        val sp = ensurePinnedPrefs(context) ?: return
        val key = normalizeParent(parentPath)
        val updated = (pinnedCache[key] ?: emptySet()).toMutableSet()
        if (pin) {
            updated.addAll(folderNames)
        } else {
            updated.removeAll(folderNames.toSet())
        }
        if (updated.isEmpty()) {
            pinnedCache.remove(key)
            sp.edit().remove(key).apply()
        } else {
            pinnedCache[key] = updated.toSet()
            sp.edit().putStringSet(key, updated).apply()
        }
    }

    private fun hookComparators(cl: ClassLoader, seFileClass: Class<*>) {
        val compareHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!pinEnabledCached || pinnedCache.isEmpty()) return
                val f1 = param.args[0] ?: return
                val f2 = param.args[1] ?: return
                try {
                    val d1 = XposedHelpers.callMethod(f1, "isDirectory") as? Boolean ?: false
                    val d2 = XposedHelpers.callMethod(f2, "isDirectory") as? Boolean ?: false
                    if (!d1 && !d2) return

                    val p1 = if (d1) {
                        val parent = XposedHelpers.callMethod(f1, "getParentPath") as? String
                        val name = XposedHelpers.callMethod(f1, "getName") as? String
                        isPinned(parent, name)
                    } else false

                    val p2 = if (d2) {
                        val parent = XposedHelpers.callMethod(f2, "getParentPath") as? String
                        val name = XposedHelpers.callMethod(f2, "getName") as? String
                        isPinned(parent, name)
                    } else false

                    if (p1 && !p2) {
                        param.result = -1
                    } else if (!p1 && p2) {
                        param.result = 1
                    }
                } catch (_: Throwable) {
                    // Never break comparator sorting
                }
            }
        }

        for (clsName in COMPARATOR_CLASSES) {
            val cmpClass = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            try {
                XposedHelpers.findAndHookMethod(
                    cmpClass,
                    "compare",
                    seFileClass,
                    seFileClass,
                    compareHook
                )
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook $clsName#compare: $t")
            }
        }
    }

    private fun hookOverflowMenu(cl: ClassLoader, seFileClass: Class<*>) {
        val panelClass = XposedHelpers.findClassIfExists(PANEL_CLASS, cl) ?: return
        val popupMenuClass = XposedHelpers.findClassIfExists(POPUP_MENU_CLASS, cl) ?: return

        XposedHelpers.findAndHookMethod(
            panelClass,
            "onPrepareOverflowMenu",
            popupMenuClass,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        modulePrefs.reload()
                        val enabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true) &&
                            modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                        pinEnabledCached = enabled
                        if (!enabled) return

                        val panel = param.thisObject ?: return
                        val activity = XposedHelpers.getObjectField(panel, "y") as? Activity ?: return
                        ensurePinnedPrefs(activity)

                        val popupMenu = param.args[0] ?: return
                        val menu = XposedHelpers.callMethod(popupMenu, "getMenu") as? Menu ?: return
                        menu.removeItem(MENU_ID_PIN_TOGGLE)

                        val adapter = XposedHelpers.getObjectField(panel, "E") ?: return
                        val selectionData = XposedHelpers.callMethod(adapter, "getCheckedItems") ?: return
                        val selectedSet = XposedHelpers.getObjectField(selectionData, "f") as? Collection<*>
                            ?: return
                        if (selectedSet.isEmpty()) return

                        val selectedDirs = selectedSet.filterNotNull().filter { item ->
                            seFileClass.isInstance(item) &&
                                (XposedHelpers.callMethod(item, "isDirectory") as? Boolean == true)
                        }
                        if (selectedDirs.isEmpty()) return

                        val parentPath = XposedHelpers.callMethod(selectedDirs.first(), "getParentPath") as? String
                        val dirNames = selectedDirs.mapNotNull {
                            XposedHelpers.callMethod(it, "getName") as? String
                        }.filter { it.isNotBlank() }
                        if (dirNames.isEmpty()) return

                        val allPinned = dirNames.all { isPinned(parentPath, it) }
                        val title = if (allPinned) "📌 Открепить" else "📌 Закрепить вверху"

                        val item = menu.add(Menu.NONE, MENU_ID_PIN_TOGGLE, 0, title)
                        item.setOnMenuItemClickListener {
                            setPinned(activity, parentPath, dirNames, pin = !allPinned)
                            try {
                                XposedHelpers.callMethod(adapter, "clearCheckedItems")
                            } catch (_: Throwable) {
                            }
                            try {
                                val explorer = XposedHelpers.getObjectField(panel, "M")
                                if (explorer != null) {
                                    XposedHelpers.callMethod(explorer, "refreshWithoutBrowse")
                                }
                            } catch (_: Throwable) {
                            }
                            val msg = if (allPinned) "Откреплено" else "Закреплено вверху"
                            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                            true
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG Error in onPrepareOverflowMenu: $t")
                    }
                }
            }
        )
    }

    private fun hookPinVisualBadge(cl: ClassLoader, seFileClass: Class<*>) {
        val adapterClass = XposedHelpers.findClassIfExists(SOLID_ADAPTER_CLASS, cl) ?: return
        try {
            XposedHelpers.findAndHookMethod(
                adapterClass,
                "getView",
                Any::class.java,
                View::class.java,
                ViewGroup::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!pinEnabledCached) return
                        val item = param.args[0] ?: return
                        if (!seFileClass.isInstance(item)) return
                        val view = param.result as? View ?: return

                        try {
                            val isDir = XposedHelpers.callMethod(item, "isDirectory") as? Boolean ?: false
                            val name = XposedHelpers.callMethod(item, "getName") as? String ?: return
                            val parent = if (isDir) {
                                XposedHelpers.callMethod(item, "getParentPath") as? String
                            } else null
                            val pinned = isDir && isPinned(parent, name)

                            val titleView = findTitleTextView(view, name) ?: return
                            val currentText = titleView.text?.toString() ?: return
                            if (pinned && !currentText.startsWith(PIN_PREFIX)) {
                                titleView.text = "$PIN_PREFIX$name"
                            } else if (!pinned && currentText.startsWith(PIN_PREFIX)) {
                                titleView.text = currentText.removePrefix(PIN_PREFIX)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Failed to hook SolidAdapter#getView: $t")
        }
    }

    private fun findTitleTextView(root: View, expectedName: String): TextView? {
        if (root is TextView) {
            val txt = root.text?.toString()
            if (txt == expectedName || txt == "$PIN_PREFIX$expectedName") {
                return root
            }
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findTitleTextView(root.getChildAt(i), expectedName)
                if (found != null) return found
            }
        }
        return null
    }

    private fun hookActivityJumpButton(cl: ClassLoader, seFileClass: Class<*>) {
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val clsName = activity.javaClass.name
                    if (clsName != SOLID_MAIN_ACTIVITY && clsName != SOLID_PICKER_ACTIVITY) return

                    ensurePinnedPrefs(activity)
                    modulePrefs.reload()
                    val enabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true)
                    pinEnabledCached = enabled && modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                    val showJump = enabled && modulePrefs.getBoolean(Prefs.KEY_SOLID_JUMP_BUTTON, true)

                    updateJumpButton(activity, seFileClass, showJump)
                }
            }
        )
    }

    private fun updateJumpButton(activity: Activity, seFileClass: Class<*>, visible: Boolean) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = content.findViewWithTag<View>(JUMP_BUTTON_TAG)
        if (!visible) {
            existing?.visibility = View.GONE
            return
        }
        if (existing != null) {
            existing.visibility = View.VISIBLE
            existing.bringToFront()
            return
        }

        val density = activity.resources.displayMetrics.density
        val size = (44 * density).toInt()
        val marginEnd = (16 * density).toInt()
        val marginBottom = (92 * density).toInt()

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10 * density
            setColor(Color.argb(215, 45, 55, 72))
            setStroke((1 * density).toInt(), Color.argb(140, 255, 255, 255))
        }

        val btn = TextView(activity).apply {
            tag = JUMP_BUTTON_TAG
            text = "⇅"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = bg
            elevation = 8 * density
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                this.marginEnd = marginEnd
                this.bottomMargin = marginBottom
            }
            setOnClickListener {
                performCyclicJump(activity, seFileClass)
            }
        }

        content.addView(btn)
        btn.bringToFront()
    }

    private fun performCyclicJump(activity: Activity, seFileClass: Class<*>) {
        try {
            val pager = XposedHelpers.getObjectField(activity, "c") ?: return
            val screenIdx = (XposedHelpers.callMethod(pager, "getCurrentScreen") as? Int) ?: 0
            val panels = XposedHelpers.getObjectField(activity, "l") as? Array<*> ?: return
            val panel = panels.getOrNull(screenIdx) ?: panels.firstOrNull() ?: return
            val absListView = XposedHelpers.callMethod(panel, "getListView") as? AbsListView ?: return
            val adapter = absListView.adapter ?: return
            val count = adapter.count
            if (count <= 0) return

            var firstFolderPos = -1
            var firstFilePos = -1

            for (i in 0 until count) {
                val item = try {
                    adapter.getItem(i)
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (!seFileClass.isInstance(item)) continue
                val isDir = XposedHelpers.callMethod(item, "isDirectory") as? Boolean ?: false
                if (isDir) {
                    if (firstFolderPos < 0) firstFolderPos = i
                } else {
                    if (firstFilePos < 0) firstFilePos = i
                }
                if (firstFolderPos >= 0 && firstFilePos >= 0) break
            }

            val currentTop = absListView.firstVisiblePosition
            val targetPos = when {
                firstFolderPos >= 0 && firstFilePos >= 0 -> {
                    if (currentTop < firstFilePos) firstFilePos else firstFolderPos
                }
                firstFilePos >= 0 -> if (currentTop > 0) 0 else firstFilePos
                else -> 0
            }

            absListView.setSelection(targetPos)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Cyclic jump failed: $t")
        }
    }
}
