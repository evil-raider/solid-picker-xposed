package dev.solidpicker.xposed

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * Enhancements inside Solid Explorer (both main app and picker):
 * 1. Per-folder pinned directories (pinned folders stay at the very top of their parent directory,
 *    loaded on cold start in onCreate, fast cached reflection in Comparators, multi-parent support,
 *    and 📌 badge via ListItemProvider#fill).
 * 2. Semi-transparent floating cyclic jump button (Folder ⇅ File) in Solid Explorer's theme color,
 *    centered at the bottom, with event-driven selection-bar lift (0% CPU at idle / scrolling),
 *    pre-built vector paths, configurable opacity, and breadcrumb-bar offset compensation.
 */
object SolidEnhancementsHook {

    private const val TAG = "[SolidPicker/Enhance]"
    private const val PINNED_PREFS_NAME = "solidpicker_pinned_folders"
    private const val MENU_ID_PIN_TOGGLE = 0x7F0F9991
    private const val JUMP_BUTTON_TAG = "solidpicker_jump_btn"
    private const val PIN_PREFIX = "📌 "
    private const val SOLID_DEFAULT_BLUE = 0xFF0288D1.toInt()
    private const val TOOLBAR_ANIM_DURATION_MS = 180L
    private const val TOOLBAR_SETTLE_DELAY_MS = 260L

    private const val SE_FILE_CLASS = "pl.solidexplorer.filesystem.SEFile"
    private const val PANEL_CLASS = "pl.solidexplorer.panel.Panel"
    private const val HORIZONTAL_PAGER_CLASS = "pl.solidexplorer.common.gui.HorizontalPager"
    private const val BREADCRUMB_CLASS = "pl.solidexplorer.panel.ui.Breadcrumb"
    private const val LIST_ITEM_PROVIDER_CLASS = "pl.solidexplorer.common.gui.lists.ListItemProvider"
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
    private var pinnedPrefs: SharedPreferences? = null

    private val pinnedCache = ConcurrentHashMap<String, Set<String>>()

    @Volatile
    private var pinEnabledCached = true

    // Cached reflection handles for zero-overhead hot paths (Comparator.compare, jump, selection bar)
    private var mIsDirectory: Method? = null
    private var mGetParentPath: Method? = null
    private var mGetName: Method? = null
    private var mPagerGetCurrentScreen: Method? = null
    private var mPanelGetListView: Method? = null
    private var mPanelIsSelectionMode: Method? = null
    private var fActivityPager: Field? = null
    private var fActivityPanels: Field? = null
    private var fPanelActivity: Field? = null
    private var fPanelBottomBar: Field? = null
    private var fPanelBreadcrumb: Field? = null
    private var fBreadcrumbStrip: Field? = null
    private var fProviderView: Field? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        val seFileClass = XposedHelpers.findClassIfExists(SE_FILE_CLASS, cl) ?: return

        initReflectionCache(cl, seFileClass)
        hookComparators(cl, seFileClass)
        hookOverflowMenu(cl, seFileClass)
        hookPinVisualBadge(cl, seFileClass)
        hookActivityAndSelectionEvents(cl, seFileClass)
    }

    private fun initReflectionCache(cl: ClassLoader, seFileClass: Class<*>) {
        mIsDirectory = XposedHelpers.findMethodExactIfExists(seFileClass, "isDirectory")
        mGetParentPath = XposedHelpers.findMethodExactIfExists(seFileClass, "getParentPath")
        mGetName = XposedHelpers.findMethodExactIfExists(seFileClass, "getName")

        XposedHelpers.findClassIfExists(HORIZONTAL_PAGER_CLASS, cl)?.let { cls ->
            mPagerGetCurrentScreen = XposedHelpers.findMethodExactIfExists(cls, "getCurrentScreen")
        }
        XposedHelpers.findClassIfExists(PANEL_CLASS, cl)?.let { cls ->
            mPanelGetListView = XposedHelpers.findMethodExactIfExists(cls, "getListView")
            mPanelIsSelectionMode = XposedHelpers.findMethodExactIfExists(cls, "isSelectionModeEnabled")
            fPanelActivity = XposedHelpers.findFieldIfExists(cls, "y")
            fPanelBottomBar = XposedHelpers.findFieldIfExists(cls, "R")
            fPanelBreadcrumb = XposedHelpers.findFieldIfExists(cls, "H")
        }
        XposedHelpers.findClassIfExists(SOLID_MAIN_ACTIVITY, cl)?.let { cls ->
            fActivityPager = XposedHelpers.findFieldIfExists(cls, "c")
            fActivityPanels = XposedHelpers.findFieldIfExists(cls, "l")
        }
        XposedHelpers.findClassIfExists(BREADCRUMB_CLASS, cl)?.let { cls ->
            fBreadcrumbStrip = XposedHelpers.findFieldIfExists(cls, "b")
        }
        XposedHelpers.findClassIfExists(LIST_ITEM_PROVIDER_CLASS, cl)?.let { cls ->
            fProviderView = XposedHelpers.findFieldIfExists(cls, "d")
        }
    }

    private fun reloadPrefsIfChanged() {
        if (modulePrefs.hasFileChanged()) {
            modulePrefs.reload()
        }
    }

    @Synchronized
    private fun ensurePinnedPrefs(context: Context): SharedPreferences? {
        if (pinnedPrefs == null) {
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
        var end = path.length
        while (end > 1 && path[end - 1] == '/') end--
        return if (end == path.length) path else path.substring(0, end)
    }

    private fun isPinned(parentPath: String?, folderName: String?): Boolean {
        if (folderName.isNullOrEmpty() || pinnedCache.isEmpty()) return false
        val key = normalizeParent(parentPath)
        return pinnedCache[key]?.contains(folderName) == true
    }

    @Synchronized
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

    private fun callIsDirectory(seFile: Any): Boolean {
        return try {
            val m = mIsDirectory
            (if (m != null) m.invoke(seFile) else XposedHelpers.callMethod(seFile, "isDirectory")) as? Boolean
                ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun callGetParentPath(seFile: Any): String? {
        return try {
            val m = mGetParentPath
            (if (m != null) m.invoke(seFile) else XposedHelpers.callMethod(seFile, "getParentPath")) as? String
        } catch (_: Throwable) {
            null
        }
    }

    private fun callGetName(seFile: Any): String? {
        return try {
            val m = mGetName
            (if (m != null) m.invoke(seFile) else XposedHelpers.callMethod(seFile, "getName")) as? String
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookComparators(cl: ClassLoader, seFileClass: Class<*>) {
        val compareHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!pinEnabledCached || pinnedCache.isEmpty()) return
                val f1 = param.args[0] ?: return
                val f2 = param.args[1] ?: return
                val d1 = callIsDirectory(f1)
                val d2 = callIsDirectory(f2)
                if (!d1 && !d2) return

                val p1 = d1 && isPinned(callGetParentPath(f1), callGetName(f1))
                val p2 = d2 && isPinned(callGetParentPath(f2), callGetName(f2))

                if (p1 && !p2) {
                    param.result = -1
                } else if (!p1 && p2) {
                    param.result = 1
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
                        reloadPrefsIfChanged()
                        val pinEnabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true) &&
                            modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                        pinEnabledCached = pinEnabled
                        if (!pinEnabled) return

                        val panel = param.thisObject ?: return
                        val activity = (fPanelActivity?.get(panel) ?: XposedHelpers.getObjectField(panel, "y")) as? Activity
                            ?: return
                        ensurePinnedPrefs(activity)

                        val popupMenu = param.args[0] ?: return
                        val menu = XposedHelpers.callMethod(popupMenu, "getMenu") as? Menu ?: return
                        menu.removeItem(MENU_ID_PIN_TOGGLE)

                        val adapter = XposedHelpers.getObjectField(panel, "E") ?: return
                        val selectionData = XposedHelpers.callMethod(adapter, "getCheckedItems") ?: return
                        val selectedSet = XposedHelpers.getObjectField(selectionData, "f") as? Collection<*>
                            ?: return
                        if (selectedSet.isEmpty()) return

                        // Group selected directories by their own parentPath (handles Search results too)
                        val byParent = linkedMapOf<String, MutableList<String>>()
                        for (item in selectedSet) {
                            if (item == null || !seFileClass.isInstance(item) || !callIsDirectory(item)) continue
                            val name = callGetName(item)?.takeIf { it.isNotBlank() } ?: continue
                            val parent = normalizeParent(callGetParentPath(item))
                            byParent.getOrPut(parent) { mutableListOf() }.add(name)
                        }
                        if (byParent.isEmpty()) return

                        val allPinned = byParent.entries.all { (parent, names) ->
                            names.all { isPinned(parent, it) }
                        }
                        val title = if (allPinned) "📌 Открепить" else "📌 Закрепить вверху"
                        val item = menu.add(Menu.NONE, MENU_ID_PIN_TOGGLE, 0, title)
                        item.setOnMenuItemClickListener {
                            for ((parent, names) in byParent) {
                                setPinned(activity, parent, names, pin = !allPinned)
                            }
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
        val providerClass = XposedHelpers.findClassIfExists(LIST_ITEM_PROVIDER_CLASS, cl) ?: return
        try {
            XposedHelpers.findAndHookMethod(
                providerClass,
                "fill",
                seFileClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val item = param.args[0] ?: return
                        val view = try {
                            (fProviderView?.get(param.thisObject)
                                ?: XposedHelpers.getObjectField(param.thisObject, "d")) as? View
                        } catch (_: Throwable) {
                            null
                        } ?: return

                        try {
                            val isDir = callIsDirectory(item)
                            val name = callGetName(item) ?: return
                            val pinned = pinEnabledCached && isDir && isPinned(callGetParentPath(item), name)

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
            XposedBridge.log("$TAG Failed to hook ListItemProvider#fill: $t")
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

    private fun hookActivityAndSelectionEvents(cl: ClassLoader, seFileClass: Class<*>) {
        // 1) Load pinnedCache in onCreate BEFORE Solid Explorer runs initial directory sort (cold start fix)
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onCreate",
            Bundle::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val clsName = activity.javaClass.name
                    if (clsName != SOLID_MAIN_ACTIVITY && clsName != SOLID_PICKER_ACTIVITY) return
                    ensurePinnedPrefs(activity)
                    reloadPrefsIfChanged()
                    val enabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true)
                    pinEnabledCached = enabled && modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                }
            }
        )

        // 2) Setup/update jump button on onResume
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val clsName = activity.javaClass.name
                    if (clsName != SOLID_MAIN_ACTIVITY && clsName != SOLID_PICKER_ACTIVITY) return

                    ensurePinnedPrefs(activity)
                    reloadPrefsIfChanged()
                    val enabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true)
                    pinEnabledCached = enabled && modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                    val showJump = enabled && modulePrefs.getBoolean(Prefs.KEY_SOLID_JUMP_BUTTON, true)
                    val alphaPercent = modulePrefs.getInt(Prefs.KEY_SOLID_JUMP_ALPHA, Prefs.DEFAULT_JUMP_ALPHA)
                        .coerceIn(15, 100)

                    activity.window?.decorView?.post {
                        updateJumpButton(activity, seFileClass, showJump, alphaPercent / 100f)
                    }
                }
            }
        )

        // 3) Event-driven bottom selection bar tracking (0% CPU at idle & during normal scrolling)
        val panelClass = XposedHelpers.findClassIfExists(PANEL_CLASS, cl)
        if (panelClass != null) {
            val panelEventHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val panel = param.thisObject ?: return
                    val activity = try {
                        (fPanelActivity?.get(panel) ?: XposedHelpers.getObjectField(panel, "y")) as? Activity
                    } catch (_: Throwable) {
                        null
                    } ?: return
                    scheduleJumpButtonSync(activity, animate = true)
                }
            }

            tryHook(panelClass, "enableSelectionMode", arrayOf(Boolean::class.javaPrimitiveType), panelEventHook)
            tryHook(panelClass, "disableSelectionMode", arrayOf(Boolean::class.javaPrimitiveType), panelEventHook)
            tryHook(panelClass, "enableClipboardMode", emptyArray(), panelEventHook)
            tryHook(panelClass, "animateBottomToolbar", emptyArray(), panelEventHook)
        }

        val pagerClass = XposedHelpers.findClassIfExists(HORIZONTAL_PAGER_CLASS, cl)
        if (pagerClass != null) {
            tryHook(
                pagerClass,
                "dispatchPageChanged",
                arrayOf(Int::class.javaPrimitiveType),
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val pagerView = param.thisObject as? View ?: return
                        val activity = findActivity(pagerView.context) ?: return
                        scheduleJumpButtonSync(activity, animate = true)
                    }
                }
            )
        }
    }

    private fun tryHook(
        cls: Class<*>,
        methodName: String,
        paramTypes: Array<Class<*>?>,
        hook: XC_MethodHook
    ) {
        try {
            val args = arrayOfNulls<Any>(paramTypes.size + 1)
            for (i in paramTypes.indices) args[i] = paramTypes[i]
            args[paramTypes.size] = hook
            XposedHelpers.findAndHookMethod(cls, methodName, *args)
        } catch (_: Throwable) {
        }
    }

    private fun findActivity(context: Context?): Activity? {
        var ctx = context
        while (ctx is android.content.ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return ctx as? Activity
    }

    private fun resolveSolidThemeColor(activity: Activity): Int {
        try {
            val panels = (fActivityPanels?.get(activity) ?: XposedHelpers.getObjectField(activity, "l")) as? Array<*>
            val panel = panels?.firstOrNull()
            if (panel != null) {
                val actionBar = XposedHelpers.getObjectField(panel, "f") as? View
                val bg = actionBar?.background
                if (bg is ColorDrawable && bg.color != Color.TRANSPARENT) {
                    return bg.color
                }
                val parentBg = (actionBar?.parent as? View)?.background
                if (parentBg is ColorDrawable && parentBg.color != Color.TRANSPARENT) {
                    return parentBg.color
                }
            }
        } catch (_: Throwable) {
        }
        return SOLID_DEFAULT_BLUE
    }

    private fun updateJumpButton(
        activity: Activity,
        seFileClass: Class<*>,
        visible: Boolean,
        buttonAlpha: Float
    ) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = content.findViewWithTag<View>(JUMP_BUTTON_TAG)
        if (!visible) {
            existing?.visibility = View.GONE
            return
        }

        val themeColor = resolveSolidThemeColor(activity)
        val density = activity.resources.displayMetrics.density
        val navInsetBottom = getNavBarBottomInset(activity)
        val marginBottom = (18 * density).toInt() + navInsetBottom

        if (existing != null) {
            existing.visibility = View.VISIBLE
            existing.alpha = buttonAlpha
            (existing.background as? GradientDrawable)?.setColor(themeColor)
            val lp = existing.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.bottomMargin != marginBottom) {
                lp.bottomMargin = marginBottom
                existing.layoutParams = lp
            }
            existing.bringToFront()
            scheduleJumpButtonSync(activity, animate = false)
            return
        }

        val size = (50 * density).toInt()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10 * density
            setColor(themeColor)
        }

        val pad = (8 * density).toInt()
        val btn = ImageView(activity).apply {
            tag = JUMP_BUTTON_TAG
            contentDescription = "Переход папки ⇅ файлы"
            setImageDrawable(FolderFileJumpDrawable(Color.WHITE, density))
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = bg
            alpha = buttonAlpha
            elevation = 6 * density
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                this.bottomMargin = marginBottom
            }
            setOnClickListener {
                performCyclicJump(activity, seFileClass)
            }
        }

        content.addView(btn)
        btn.bringToFront()

        // Re-sync only when the window layout bounds actually change (e.g. rotation / nav bar change)
        content.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && btn.visibility == View.VISIBLE) {
                val updatedMargin = (18 * density).toInt() + getNavBarBottomInset(activity)
                val lp = btn.layoutParams as? FrameLayout.LayoutParams
                if (lp != null && lp.bottomMargin != updatedMargin) {
                    lp.bottomMargin = updatedMargin
                    btn.layoutParams = lp
                }
                scheduleJumpButtonSync(activity, animate = false)
            }
        }

        scheduleJumpButtonSync(activity, animate = false)
    }

    private fun scheduleJumpButtonSync(activity: Activity, animate: Boolean) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val btn = content.findViewWithTag<View>(JUMP_BUTTON_TAG) ?: return
        if (btn.visibility != View.VISIBLE) return

        btn.post {
            syncJumpButtonOffset(activity, content, btn, animate)
        }
        // Final check after Solid's ~200ms slide animation settles
        btn.postDelayed({
            if (btn.isAttachedToWindow && btn.visibility == View.VISIBLE) {
                syncJumpButtonOffset(activity, content, btn, animate = true)
            }
        }, TOOLBAR_SETTLE_DELAY_MS)
    }

    /**
     * Aligns our centered jump button smoothly above Solid Explorer's bottom selection bar (Panel.R)
     * when selection mode is active, and returns it to rest (0f) when inactive.
     */
    private fun syncJumpButtonOffset(
        activity: Activity,
        content: View,
        btn: View,
        animate: Boolean
    ) {
        try {
            val panel = getActivePanel(activity) ?: return
            val density = activity.resources.displayMetrics.density
            val lp = btn.layoutParams as? FrameLayout.LayoutParams
            val baseBottomMargin = lp?.bottomMargin ?: ((18 * density).toInt() + getNavBarBottomInset(activity))

            val selectionActive = try {
                (mPanelIsSelectionMode?.invoke(panel) as? Boolean) ?: false
            } catch (_: Throwable) {
                false
            }

            val bottomBar = (fPanelBottomBar?.get(panel) ?: XposedHelpers.getObjectField(panel, "R")) as? View
            val barVisible = bottomBar != null && bottomBar.visibility == View.VISIBLE && bottomBar.height > 0

            val liftPx = if (barVisible && (selectionActive || bottomBar!!.translationY < bottomBar.height * 0.9f)) {
                val barLoc = IntArray(2)
                val contentLoc = IntArray(2)
                bottomBar!!.getLocationOnScreen(barLoc)
                content.getLocationOnScreen(contentLoc)
                // If selectionActive is true while bar is still sliding up, target its final resting top
                val finalBarTop = if (selectionActive && bottomBar.translationY > 0f) {
                    (barLoc[1] - bottomBar.translationY).toInt()
                } else {
                    barLoc[1]
                }
                val btnRestBottom = (contentLoc[1] + content.height) - baseBottomMargin
                val desiredBottom = finalBarTop - (18 * density).toInt()
                (btnRestBottom - desiredBottom).coerceAtLeast(0).toFloat()
            } else {
                0f
            }

            val targetY = -liftPx
            if (kotlin.math.abs(btn.translationY - targetY) < 1f) return
            if (animate) {
                btn.animate()
                    .translationY(targetY)
                    .setDuration(TOOLBAR_ANIM_DURATION_MS)
                    .start()
            } else {
                btn.animate().cancel()
                btn.translationY = targetY
            }
        } catch (_: Throwable) {
        }
    }

    private fun getActivePanel(activity: Activity): Any? {
        val pager = fActivityPager?.get(activity) ?: XposedHelpers.getObjectField(activity, "c") ?: return null
        val screenIdx = (try {
            mPagerGetCurrentScreen?.invoke(pager) ?: XposedHelpers.callMethod(pager, "getCurrentScreen")
        } catch (_: Throwable) {
            0
        } as? Int) ?: 0
        val panels = (fActivityPanels?.get(activity) ?: XposedHelpers.getObjectField(activity, "l")) as? Array<*>
            ?: return null
        return panels.getOrNull(screenIdx) ?: panels.firstOrNull()
    }

    private fun getNavBarBottomInset(activity: Activity): Int {
        return try {
            val rootInsets = activity.window?.decorView?.rootWindowInsets ?: return 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                rootInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                rootInsets.systemWindowInsetBottom
            }
        } catch (_: Throwable) {
            0
        }
    }

    private fun getBreadcrumbOverlapPx(panel: Any, absListView: AbsListView): Int {
        return try {
            val breadcrumb = fPanelBreadcrumb?.get(panel) ?: XposedHelpers.getObjectField(panel, "H") ?: return 0
            val strip = (fBreadcrumbStrip?.get(breadcrumb) ?: XposedHelpers.getObjectField(breadcrumb, "b")) as? View
                ?: return 0
            if (strip.visibility != View.VISIBLE || strip.height <= 0) return 0
            val listLoc = IntArray(2)
            val stripLoc = IntArray(2)
            absListView.getLocationOnScreen(listLoc)
            strip.getLocationOnScreen(stripLoc)
            val stripBottom = stripLoc[1] + strip.height
            (stripBottom - listLoc[1]).coerceAtLeast(0)
        } catch (_: Throwable) {
            0
        }
    }

    private fun getBreadcrumbFullHeightPx(panel: Any): Int {
        return try {
            val breadcrumb = fPanelBreadcrumb?.get(panel) ?: XposedHelpers.getObjectField(panel, "H") ?: return 0
            val strip = (fBreadcrumbStrip?.get(breadcrumb) ?: XposedHelpers.getObjectField(breadcrumb, "b")) as? View
                ?: return 0
            if (strip.height > 0) strip.height else 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun getFirstUnoccludedPosition(absListView: AbsListView, overlapPx: Int): Int {
        val firstVis = absListView.firstVisiblePosition
        val threshold = overlapPx + 6
        for (i in 0 until absListView.childCount) {
            val child = absListView.getChildAt(i) ?: continue
            if (child.bottom > threshold) {
                return firstVis + i
            }
        }
        return firstVis
    }

    private fun scrollToPositionWithOffset(absListView: AbsListView, pos: Int, offsetPx: Int) {
        if (absListView is ListView) {
            absListView.setSelectionFromTop(pos, offsetPx)
        } else {
            absListView.smoothScrollToPositionFromTop(pos, offsetPx, 0)
        }
    }

    private fun performCyclicJump(activity: Activity, seFileClass: Class<*>) {
        try {
            val panel = getActivePanel(activity) ?: return
            val absListView = (mPanelGetListView?.invoke(panel)
                ?: XposedHelpers.callMethod(panel, "getListView")) as? AbsListView ?: return
            val adapter = absListView.adapter ?: return
            val count = adapter.count
            if (count <= 0) return

            val headerCount = if (absListView is ListView) absListView.headerViewsCount else 0

            var firstFolderPos = -1
            var firstFilePos = -1

            for (i in 0 until count) {
                val item = try {
                    adapter.getItem(i)
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (!seFileClass.isInstance(item)) continue
                val isDir = callIsDirectory(item)
                if (isDir) {
                    if (firstFolderPos < 0) firstFolderPos = i
                } else {
                    if (firstFilePos < 0) firstFilePos = i
                }
                if (firstFolderPos >= 0 && firstFilePos >= 0) break
            }

            val overlapPx = getBreadcrumbOverlapPx(panel, absListView)
            val fullBreadcrumbH = getBreadcrumbFullHeightPx(panel)
            val firstUnoccluded = getFirstUnoccludedPosition(absListView, overlapPx)
            val lastVisible = absListView.lastVisiblePosition
            val atBottom = !absListView.canScrollVertically(1)

            val jumpToFolders: Boolean = when {
                firstFolderPos >= 0 && firstFilePos >= 0 -> {
                    firstUnoccluded >= firstFilePos || (firstFilePos <= lastVisible && atBottom)
                }
                firstFilePos >= 0 -> firstUnoccluded > firstFilePos || atBottom
                else -> true
            }

            if (jumpToFolders) {
                if (firstFolderPos <= headerCount) {
                    scrollToPositionWithOffset(absListView, 0, 0)
                } else {
                    val topOffset = maxOf(overlapPx, fullBreadcrumbH)
                    scrollToPositionWithOffset(absListView, firstFolderPos, topOffset)
                }
            } else {
                val topOffset = if (overlapPx > 0) overlapPx else fullBreadcrumbH
                scrollToPositionWithOffset(absListView, firstFilePos, topOffset)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Cyclic jump failed: $t")
        }
    }

    /**
     * Crisp vector Drawable with pre-computed Path geometry in onBoundsChange() (zero allocations in draw()).
     */
    private class FolderFileJumpDrawable(color: Int, density: Float) : Drawable() {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val cachedPath = Path()

        override fun onBoundsChange(b: Rect) {
            super.onBoundsChange(b)
            cachedPath.reset()
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return

            // 1) Top-left micro Folder icon
            val fLeft = b.left + w * 0.04f
            val fTop = b.top + h * 0.06f
            val fW = w * 0.42f
            val fH = h * 0.34f
            cachedPath.moveTo(fLeft, fTop + fH * 0.22f)
            cachedPath.lineTo(fLeft, fTop + fH)
            cachedPath.lineTo(fLeft + fW, fTop + fH)
            cachedPath.lineTo(fLeft + fW, fTop + fH * 0.22f)
            cachedPath.lineTo(fLeft + fW * 0.48f, fTop + fH * 0.22f)
            cachedPath.lineTo(fLeft + fW * 0.36f, fTop)
            cachedPath.lineTo(fLeft, fTop)
            cachedPath.close()

            // 2) Bottom-right micro File (document with folded corner) icon
            val dLeft = b.left + w * 0.56f
            val dTop = b.top + h * 0.50f
            val dW = w * 0.36f
            val dH = h * 0.44f
            val fold = dW * 0.35f
            cachedPath.moveTo(dLeft, dTop)
            cachedPath.lineTo(dLeft + dW - fold, dTop)
            cachedPath.lineTo(dLeft + dW, dTop + fold)
            cachedPath.lineTo(dLeft + dW, dTop + dH)
            cachedPath.lineTo(dLeft, dTop + dH)
            cachedPath.close()

            // Folded corner crease & text lines
            cachedPath.moveTo(dLeft + dW - fold, dTop)
            cachedPath.lineTo(dLeft + dW - fold, dTop + fold)
            cachedPath.lineTo(dLeft + dW, dTop + fold)
            cachedPath.moveTo(dLeft + dW * 0.22f, dTop + dH * 0.56f)
            cachedPath.lineTo(dLeft + dW * 0.78f, dTop + dH * 0.56f)
            cachedPath.moveTo(dLeft + dW * 0.22f, dTop + dH * 0.76f)
            cachedPath.lineTo(dLeft + dW * 0.68f, dTop + dH * 0.76f)

            // 3) Up-Down arrows
            val ux = b.left + w * 0.26f
            val uyTop = b.top + h * 0.54f
            val uyBot = b.top + h * 0.90f
            val ah = w * 0.10f
            cachedPath.moveTo(ux, uyBot)
            cachedPath.lineTo(ux, uyTop)
            cachedPath.moveTo(ux - ah, uyTop + ah)
            cachedPath.lineTo(ux, uyTop)
            cachedPath.lineTo(ux + ah, uyTop + ah)

            val dx = b.left + w * 0.74f
            val dyTop = b.top + h * 0.08f
            val dyBot = b.top + h * 0.42f
            cachedPath.moveTo(dx, dyTop)
            cachedPath.lineTo(dx, dyBot)
            cachedPath.moveTo(dx - ah, dyBot - ah)
            cachedPath.lineTo(dx, dyBot)
            cachedPath.lineTo(dx + ah, dyBot - ah)
        }

        override fun draw(canvas: Canvas) {
            if (!cachedPath.isEmpty) {
                canvas.drawPath(cachedPath, strokePaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
