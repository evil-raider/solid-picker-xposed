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
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import java.util.concurrent.ConcurrentHashMap

/**
 * Enhancements inside Solid Explorer (both main app and picker):
 * 1. Per-folder pinned directories (pinned folders stay at the very top of their parent directory,
 *    toggled via the selection overflow menu with a 📌 indicator via ListItemProvider#fill).
 * 2. Semi-transparent floating cyclic jump button (Folder ⇅ File) in Solid Explorer's theme color,
 *    centered at the bottom at the level of Solid's round FAB, with configurable opacity,
 *    breadcrumb-bar offset compensation, and reliable toggle even when files are near the bottom.
 */
object SolidEnhancementsHook {

    private const val TAG = "[SolidPicker/Enhance]"
    private const val PINNED_PREFS_NAME = "solidpicker_pinned_folders"
    private const val MENU_ID_PIN_TOGGLE = 0x7F0F9991
    private const val JUMP_BUTTON_TAG = "solidpicker_jump_btn"
    private const val PIN_PREFIX = "📌 "
    private const val SOLID_DEFAULT_BLUE = 0xFF0288D1.toInt()

    private const val SE_FILE_CLASS = "pl.solidexplorer.filesystem.SEFile"
    private const val PANEL_CLASS = "pl.solidexplorer.panel.Panel"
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

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        val seFileClass = XposedHelpers.findClassIfExists(SE_FILE_CLASS, cl) ?: return

        hookComparators(cl, seFileClass)
        hookOverflowMenu(cl, seFileClass)
        hookPinVisualBadge(cl, seFileClass)
        hookActivityJumpButton(seFileClass)
    }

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
                        val pinEnabled = modulePrefs.getBoolean(Prefs.KEY_ENABLED, true) &&
                            modulePrefs.getBoolean(Prefs.KEY_SOLID_PIN_FOLDERS, true)
                        pinEnabledCached = pinEnabled
                        if (!pinEnabled) return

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
        val providerClass = XposedHelpers.findClassIfExists(LIST_ITEM_PROVIDER_CLASS, cl) ?: return
        try {
            XposedHelpers.findAndHookMethod(
                providerClass,
                "fill",
                seFileClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!pinEnabledCached) return
                        val item = param.args[0] ?: return
                        val view = try {
                            XposedHelpers.getObjectField(param.thisObject, "d") as? View
                        } catch (_: Throwable) {
                            null
                        } ?: return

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

    private fun hookActivityJumpButton(seFileClass: Class<*>) {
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
                    val alphaPercent = modulePrefs.getInt(Prefs.KEY_SOLID_JUMP_ALPHA, Prefs.DEFAULT_JUMP_ALPHA)
                        .coerceIn(15, 100)

                    activity.window?.decorView?.post {
                        updateJumpButton(activity, seFileClass, showJump, alphaPercent / 100f)
                    }
                }
            }
        )
    }

    private fun resolveSolidThemeColor(activity: Activity): Int {
        try {
            val panels = XposedHelpers.getObjectField(activity, "l") as? Array<*>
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
            existing.bringToFront()
            syncJumpButtonOffset(activity, content, existing, marginBottom, density)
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

        content.viewTreeObserver.addOnPreDrawListener {
            if (btn.visibility == View.VISIBLE) {
                syncJumpButtonOffset(activity, content, btn, marginBottom, density)
            }
            true
        }
    }

    /**
     * Moves our centered jump button up in lockstep with Solid Explorer's bottom selection bar
     * (Panel.R), keeping its bottom edge 18dp above the top of the selection bar (pixel-aligned
     * with the native yellow FAB, without double-counting the navigation bar inset).
     */
    private fun syncJumpButtonOffset(
        activity: Activity,
        content: View,
        btn: View,
        baseBottomMargin: Int,
        density: Float
    ) {
        try {
            val pager = XposedHelpers.getObjectField(activity, "c") ?: return
            val screenIdx = (XposedHelpers.callMethod(pager, "getCurrentScreen") as? Int) ?: 0
            val panels = XposedHelpers.getObjectField(activity, "l") as? Array<*> ?: return
            val panel = panels.getOrNull(screenIdx) ?: panels.firstOrNull() ?: return

            val bottomBar = XposedHelpers.getObjectField(panel, "R") as? View
            val liftPx = if (bottomBar != null && bottomBar.visibility == View.VISIBLE && bottomBar.height > 0) {
                val barLoc = IntArray(2)
                val contentLoc = IntArray(2)
                bottomBar.getLocationOnScreen(barLoc)
                content.getLocationOnScreen(contentLoc)
                val btnRestBottom = (contentLoc[1] + content.height) - baseBottomMargin
                val desiredBottom = barLoc[1] - (18 * density).toInt()
                (btnRestBottom - desiredBottom).coerceAtLeast(0).toFloat()
            } else {
                0f
            }

            val desiredTranslationY = -liftPx
            if (btn.translationY != desiredTranslationY) {
                btn.translationY = desiredTranslationY
            }
        } catch (_: Throwable) {
        }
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

    /**
     * Measures how many pixels of the floating BreadcrumbStrip currently overlap the top of absListView.
     */
    private fun getBreadcrumbOverlapPx(panel: Any, absListView: AbsListView): Int {
        return try {
            val breadcrumb = XposedHelpers.getObjectField(panel, "H") ?: return 0
            val strip = XposedHelpers.getObjectField(breadcrumb, "b") as? View ?: return 0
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

    /**
     * Returns the full height of the BreadcrumbStrip (used when jumping UP, because the bar expands).
     */
    private fun getBreadcrumbFullHeightPx(panel: Any): Int {
        return try {
            val breadcrumb = XposedHelpers.getObjectField(panel, "H") ?: return 0
            val strip = XposedHelpers.getObjectField(breadcrumb, "b") as? View ?: return 0
            if (strip.height > 0) strip.height else 0
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Finds the adapter position of the first item that is actually visible BELOW the breadcrumb bar.
     */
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
            val pager = XposedHelpers.getObjectField(activity, "c") ?: return
            val screenIdx = (XposedHelpers.callMethod(pager, "getCurrentScreen") as? Int) ?: 0
            val panels = XposedHelpers.getObjectField(activity, "l") as? Array<*> ?: return
            val panel = panels.getOrNull(screenIdx) ?: panels.firstOrNull() ?: return
            val absListView = XposedHelpers.callMethod(panel, "getListView") as? AbsListView ?: return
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
                val isDir = XposedHelpers.callMethod(item, "isDirectory") as? Boolean ?: false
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
                    // Already at/past first file, OR first file is visible and list is already at bottom
                    firstUnoccluded >= firstFilePos || (firstFilePos <= lastVisible && atBottom)
                }
                firstFilePos >= 0 -> firstUnoccluded > firstFilePos || atBottom
                else -> true
            }

            if (jumpToFolders) {
                if (firstFolderPos <= headerCount) {
                    // Scroll to 0 so Solid Explorer's native header spacer sits behind the breadcrumb bar
                    scrollToPositionWithOffset(absListView, 0, 0)
                } else {
                    val topOffset = maxOf(overlapPx, fullBreadcrumbH)
                    scrollToPositionWithOffset(absListView, firstFolderPos, topOffset)
                }
            } else {
                // Jumping to first file: reserve room for the breadcrumb bar so the first file isn't clipped
                val topOffset = if (overlapPx > 0) overlapPx else fullBreadcrumbH
                scrollToPositionWithOffset(absListView, firstFilePos, topOffset)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Cyclic jump failed: $t")
        }
    }

    /**
     * Crisp vector Drawable showing:
     * - Top-left: micro Folder icon
     * - Bottom-right: micro File (folded-corner document) icon
     * - Up/Down arrows between them
     */
    private class FolderFileJumpDrawable(color: Int, private val density: Float) : Drawable() {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return

            // 1) Top-left micro Folder icon
            val fLeft = b.left + w * 0.04f
            val fTop = b.top + h * 0.06f
            val fW = w * 0.42f
            val fH = h * 0.34f
            val folderPath = Path().apply {
                moveTo(fLeft, fTop + fH * 0.22f)
                lineTo(fLeft, fTop + fH)
                lineTo(fLeft + fW, fTop + fH)
                lineTo(fLeft + fW, fTop + fH * 0.22f)
                lineTo(fLeft + fW * 0.48f, fTop + fH * 0.22f)
                lineTo(fLeft + fW * 0.36f, fTop)
                lineTo(fLeft, fTop)
                close()
            }
            canvas.drawPath(folderPath, strokePaint)

            // 2) Bottom-right micro File (document with folded corner) icon
            val dLeft = b.left + w * 0.56f
            val dTop = b.top + h * 0.50f
            val dW = w * 0.36f
            val dH = h * 0.44f
            val fold = dW * 0.35f
            val docPath = Path().apply {
                moveTo(dLeft, dTop)
                lineTo(dLeft + dW - fold, dTop)
                lineTo(dLeft + dW, dTop + fold)
                lineTo(dLeft + dW, dTop + dH)
                lineTo(dLeft, dTop + dH)
                close()
            }
            canvas.drawPath(docPath, strokePaint)
            canvas.drawLine(dLeft + dW - fold, dTop, dLeft + dW - fold, dTop + fold, strokePaint)
            canvas.drawLine(dLeft + dW - fold, dTop + fold, dLeft + dW, dTop + fold, strokePaint)
            canvas.drawLine(dLeft + dW * 0.22f, dTop + dH * 0.56f, dLeft + dW * 0.78f, dTop + dH * 0.56f, strokePaint)
            canvas.drawLine(dLeft + dW * 0.22f, dTop + dH * 0.76f, dLeft + dW * 0.68f, dTop + dH * 0.76f, strokePaint)

            // 3) Up-Down arrows
            val ux = b.left + w * 0.26f
            val uyTop = b.top + h * 0.54f
            val uyBot = b.top + h * 0.90f
            val ah = w * 0.10f
            canvas.drawLine(ux, uyBot, ux, uyTop, strokePaint)
            canvas.drawLine(ux - ah, uyTop + ah, ux, uyTop, strokePaint)
            canvas.drawLine(ux + ah, uyTop + ah, ux, uyTop, strokePaint)

            val dx = b.left + w * 0.74f
            val dyTop = b.top + h * 0.08f
            val dyBot = b.top + h * 0.42f
            canvas.drawLine(dx, dyTop, dx, dyBot, strokePaint)
            canvas.drawLine(dx - ah, dyBot - ah, dx, dyBot, strokePaint)
            canvas.drawLine(dx + ah, dyBot - ah, dx, dyBot, strokePaint)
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
