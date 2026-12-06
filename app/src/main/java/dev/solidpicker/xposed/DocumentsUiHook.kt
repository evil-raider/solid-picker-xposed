package dev.solidpicker.xposed

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.Collections
import java.util.WeakHashMap

object DocumentsUiHook {

    private const val TAG = "[SolidPicker]"
    private const val TRAMPOLINE_ACTIVITY_CLASS = "com.android.documentsui.picker.TrampolineActivity"
    private const val PICK_ACTIVITY_CLASS = "com.android.documentsui.picker.PickActivity"
    private const val DOCUMENTS_PROVIDER_ACTION = "android.content.action.DOCUMENTS_PROVIDER"
    private const val EXTERNAL_STORAGE_AUTHORITY = PresetPath.EXTERNAL_STORAGE_AUTHORITY

    private val PICKER_ACTIONS = setOf(
        Intent.ACTION_GET_CONTENT,
        Intent.ACTION_OPEN_DOCUMENT,
        Intent.ACTION_CREATE_DOCUMENT,
        Intent.ACTION_OPEN_DOCUMENT_TREE
    )

    private val pendingTrampolineForwards: MutableMap<Activity, Intent> =
        Collections.synchronizedMap(WeakHashMap())

    private val pendingPickForwards: MutableMap<Activity, Intent> =
        Collections.synchronizedMap(WeakHashMap())

    private val prefs: XSharedPreferences by lazy {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.PREFS_NAME).apply {
            makeWorldReadable()
        }
    }

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookTrampolineActivity(lpparam)
        hookPickActivity(lpparam)
    }

    private fun reloadPrefsIfChanged() {
        if (prefs.hasFileChanged()) {
            prefs.reload()
        }
    }

    /**
     * On modern Android (14-17+), TrampolineActivity receives GET_CONTENT / OPEN_DOCUMENT first
     * and forwards to PickActivity. Swapping its outgoing startActivity() Intent redirects
     * directly to Solid Explorer without ever creating PickActivity (zero crash, zero flicker).
     */
    private fun hookTrampolineActivity(lpparam: XC_LoadPackage.LoadPackageParam) {
        val trampolineClass = XposedHelpers.findClassIfExists(
            TRAMPOLINE_ACTIVITY_CLASS,
            lpparam.classLoader
        ) ?: return

        XposedBridge.log("$TAG Hooking $TRAMPOLINE_ACTIVITY_CLASS")

        XposedHelpers.findAndHookMethod(
            trampolineClass,
            "onCreate",
            Bundle::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val activity = param.thisObject as? Activity ?: return
                        if (param.args[0] != null) return
                        val forward = computeDirectForwardIfEnabled(activity) ?: return
                        pendingTrampolineForwards[activity] = forward
                        log("TrampolineActivity queued forward -> ${forward.component}")
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG Error in TrampolineActivity.onCreate: $t")
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    pendingTrampolineForwards.remove(activity)
                }
            }
        )

        val swapIntentHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                val forward = pendingTrampolineForwards.remove(activity) ?: return
                log("TrampolineActivity redirecting startActivity -> ${forward.component}")
                param.args[0] = forward
            }
        }

        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "startActivity",
            Intent::class.java,
            swapIntentHook
        )
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "startActivity",
            Intent::class.java,
            Bundle::class.java,
            swapIntentHook
        )
    }

    private fun hookPickActivity(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pickActivityClass = XposedHelpers.findClassIfExists(
            PICK_ACTIVITY_CLASS,
            lpparam.classLoader
        )

        val onCreateTarget = pickActivityClass ?: Activity::class.java
        XposedBridge.log("$TAG Hooking ${onCreateTarget.name}#onCreate(Bundle)")

        XposedHelpers.findAndHookMethod(
            onCreateTarget,
            "onCreate",
            Bundle::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val activity = param.thisObject as? Activity ?: return
                        if (param.args[0] != null) return
                        handlePickBeforeOnCreate(activity)
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG Error in PickActivity.beforeOnCreate: $t")
                    }
                }
            }
        )

        // Forward in Activity#onResume() so PickActivity/BaseActivity finish onCreate + onStart +
        // onPostCreate (including mRootsMonitor initialization) and never crash in onDestroy().
        XposedBridge.log("$TAG Hooking android.app.Activity#onResume()")

        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val activity = param.thisObject as? Activity ?: return
                        val forwardIntent = pendingPickForwards.remove(activity) ?: return
                        log("PickActivity forwarding ${activity.intent?.action} -> ${forwardIntent.component}")
                        activity.startActivity(forwardIntent)
                        activity.finish()
                        @Suppress("DEPRECATION")
                        activity.overridePendingTransition(0, 0)
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG Error in onResume forward: $t")
                    }
                }
            }
        )
    }

    private fun computeDirectForwardIfEnabled(activity: Activity): Intent? {
        reloadPrefsIfChanged()
        if (!prefs.getBoolean(Prefs.KEY_ENABLED, true)) return null

        val intent = activity.intent ?: return null
        val action = intent.action ?: return null
        if (intent.getBooleanExtra(Prefs.EXTRA_BYPASSED, false)) return null

        val targetPackage = getTargetPackage()

        return when (action) {
            Intent.ACTION_GET_CONTENT -> {
                if (!prefs.getBoolean(Prefs.KEY_REDIRECT_GET_CONTENT, true)) return null
                buildForwardIntent(activity, intent, targetPackage, forceGetContent = false)
            }

            Intent.ACTION_OPEN_DOCUMENT -> {
                if (!prefs.getBoolean(Prefs.KEY_REDIRECT_OPEN_DOCUMENT, true)) return null
                if (findTargetProviderRootUri(activity, targetPackage, requiredFlag = 0) != null) {
                    return null
                }
                buildForwardIntent(activity, intent, targetPackage, forceGetContent = true)
            }

            else -> null
        }
    }

    private fun handlePickBeforeOnCreate(activity: Activity) {
        reloadPrefsIfChanged()
        if (!prefs.getBoolean(Prefs.KEY_ENABLED, true)) {
            log("Module disabled in settings, skipping")
            return
        }

        val intent = activity.intent ?: return
        val action = intent.action ?: return
        if (action !in PICKER_ACTIONS) return
        if (intent.getBooleanExtra(Prefs.EXTRA_BYPASSED, false)) return

        val targetPackage = getTargetPackage()
        log("Intercepted action=$action type=${intent.type} target=$targetPackage caller=${activity.callingPackage}")

        when (action) {
            Intent.ACTION_GET_CONTENT -> {
                if (!prefs.getBoolean(Prefs.KEY_REDIRECT_GET_CONTENT, true)) return
                val forward = buildForwardIntent(activity, intent, targetPackage, forceGetContent = false)
                if (forward != null) {
                    pendingPickForwards[activity] = forward
                } else {
                    log("No GET_CONTENT handler found in $targetPackage; falling back to DocumentsUI")
                }
            }

            Intent.ACTION_OPEN_DOCUMENT -> {
                if (!prefs.getBoolean(Prefs.KEY_REDIRECT_OPEN_DOCUMENT, true)) return
                val providerRoot = findTargetProviderRootUri(activity, targetPackage, requiredFlag = 0)
                if (providerRoot != null) {
                    applyInitialUri(intent, providerRoot, forceOverride = true)
                    log("OPEN_DOCUMENT -> target DocumentsProvider root: $providerRoot")
                    return
                }
                val forward = buildForwardIntent(activity, intent, targetPackage, forceGetContent = true)
                if (forward != null) {
                    pendingPickForwards[activity] = forward
                } else {
                    log("No picker handler found in $targetPackage for OPEN_DOCUMENT")
                }
            }

            Intent.ACTION_CREATE_DOCUMENT,
            Intent.ACTION_OPEN_DOCUMENT_TREE -> {
                if (!prefs.getBoolean(Prefs.KEY_REDIRECT_TREE_CREATE, true)) return
                val requiredFlag = if (action == Intent.ACTION_CREATE_DOCUMENT) {
                    DocumentsContract.Root.FLAG_SUPPORTS_CREATE
                } else {
                    DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
                }

                val overrideExisting = prefs.getBoolean(Prefs.KEY_OVERRIDE_INITIAL_URI, true)
                if (!overrideExisting && intent.hasExtra(DocumentsContract.EXTRA_INITIAL_URI)) {
                    log("Keeping caller-supplied EXTRA_INITIAL_URI")
                    return
                }

                val providerRoot = findTargetProviderRootUri(activity, targetPackage, requiredFlag)
                if (providerRoot != null) {
                    applyInitialUri(intent, providerRoot, forceOverride = true)
                    log("$action -> target DocumentsProvider root: $providerRoot")
                    return
                }

                val defaultFolder = prefs.getString(Prefs.KEY_DEFAULT_FOLDER, Prefs.DEFAULT_FOLDER)
                    ?.trim()
                    .orEmpty()
                val initialUri = buildExternalStorageInitialUri(defaultFolder)
                applyInitialUri(intent, initialUri, forceOverride = true)
                log("$action -> Storage initial URI: $initialUri")
            }
        }
    }

    /**
     * Builds initial URI supporting both legacy relative primary paths ("Download") and full
     * volume-qualified document IDs ("primary:Download", "1234-5678:Photos", "1234-5678:").
     */
    private fun buildExternalStorageInitialUri(savedFolder: String): Uri {
        if (savedFolder.isEmpty()) {
            return DocumentsContract.buildRootUri(EXTERNAL_STORAGE_AUTHORITY, "primary")
        }
        return if (savedFolder.contains(":")) {
            val parts = savedFolder.split(":", limit = 2)
            val vol = parts[0].ifBlank { "primary" }
            val rel = parts.getOrElse(1) { "" }.trim('/')
            if (rel.isEmpty()) {
                DocumentsContract.buildRootUri(EXTERNAL_STORAGE_AUTHORITY, vol)
            } else {
                DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "$vol:$rel")
            }
        } else {
            val rel = savedFolder.trim('/')
            if (rel.isEmpty()) {
                DocumentsContract.buildRootUri(EXTERNAL_STORAGE_AUTHORITY, "primary")
            } else {
                DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "primary:$rel")
            }
        }
    }

    private fun getTargetPackage(): String {
        return prefs.getString(
            Prefs.KEY_TARGET_PACKAGE,
            Prefs.DEFAULT_TARGET_PACKAGE
        )?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_TARGET_PACKAGE }
    }

    private fun buildForwardIntent(
        activity: Activity,
        original: Intent,
        targetPackage: String,
        forceGetContent: Boolean
    ): Intent? {
        val pm = activity.packageManager
        val mimeType = original.type ?: "*/*"
        val resolveInfo = resolveGetContentActivity(pm, targetPackage, mimeType) ?: return null
        val targetComponent = ComponentName(
            resolveInfo.activityInfo.packageName,
            resolveInfo.activityInfo.name
        )

        val showChooser = prefs.getBoolean(Prefs.KEY_SHOW_CHOOSER_DIALOG, true) &&
            targetPackage == Prefs.DEFAULT_TARGET_PACKAGE

        return Intent(original).apply {
            if (forceGetContent) {
                action = Intent.ACTION_GET_CONTENT
                if (type == null) {
                    type = "*/*"
                }
            }
            if (showChooser) {
                component = ComponentName(
                    BuildConfig.APPLICATION_ID,
                    "${BuildConfig.APPLICATION_ID}.PathChooserActivity"
                )
                putExtra(Prefs.EXTRA_TARGET_COMPONENT, targetComponent.flattenToString())
                putExtra(Prefs.EXTRA_ORIGINAL_ACTION, original.action ?: Intent.ACTION_GET_CONTENT)
            } else {
                component = targetComponent
            }
            addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
    }

    private fun resolveGetContentActivity(
        pm: PackageManager,
        targetPackage: String,
        mimeType: String
    ): ResolveInfo? {
        val probes = buildList {
            add(Intent(Intent.ACTION_GET_CONTENT).apply {
                setPackage(targetPackage)
                type = mimeType
                addCategory(Intent.CATEGORY_OPENABLE)
            })
            add(Intent(Intent.ACTION_GET_CONTENT).apply {
                setPackage(targetPackage)
                type = mimeType
            })
            if (mimeType != "*/*") {
                add(Intent(Intent.ACTION_GET_CONTENT).apply {
                    setPackage(targetPackage)
                    type = "*/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                })
                add(Intent(Intent.ACTION_GET_CONTENT).apply {
                    setPackage(targetPackage)
                    type = "*/*"
                })
            }
        }

        for (probe in probes) {
            val matches = queryActivitiesCompat(pm, probe)
            val exported = matches.firstOrNull { it.activityInfo?.exported == true }
                ?: matches.firstOrNull()
            if (exported != null) return exported
        }
        return null
    }

    private fun findTargetProviderRootUri(
        activity: Activity,
        targetPackage: String,
        requiredFlag: Int
    ): Uri? {
        val pm = activity.packageManager
        val providerIntent = Intent(DOCUMENTS_PROVIDER_ACTION).setPackage(targetPackage)
        val providers = queryProvidersCompat(pm, providerIntent)
        if (providers.isEmpty()) return null

        for (ri in providers) {
            val authority = ri.providerInfo?.authority ?: continue
            val rootsUri = DocumentsContract.buildRootsUri(authority)
            try {
                activity.contentResolver.query(
                    rootsUri,
                    arrayOf(
                        DocumentsContract.Root.COLUMN_ROOT_ID,
                        DocumentsContract.Root.COLUMN_FLAGS
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_ROOT_ID)
                    val flagsIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_FLAGS)
                    while (cursor.moveToNext()) {
                        if (idIdx < 0) continue
                        val rootId = cursor.getString(idIdx) ?: continue
                        val flags = if (flagsIdx >= 0) cursor.getInt(flagsIdx) else 0
                        if (requiredFlag == 0 || (flags and requiredFlag) != 0) {
                            return DocumentsContract.buildRootUri(authority, rootId)
                        }
                    }
                }
            } catch (t: Throwable) {
                log("Failed to query roots for authority=$authority: $t")
            }
        }
        return null
    }

    private fun applyInitialUri(intent: Intent, uri: Uri, forceOverride: Boolean) {
        if (forceOverride || !intent.hasExtra(DocumentsContract.EXTRA_INITIAL_URI)) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            pm.queryIntentActivities(intent, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryProvidersCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentContentProviders(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            pm.queryIntentContentProviders(intent, 0)
        }
    }

    private fun log(message: String) {
        if (prefs.getBoolean(Prefs.KEY_DEBUG_LOG, false)) {
            XposedBridge.log("$TAG $message")
        }
    }
}
