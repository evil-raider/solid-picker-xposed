package dev.solidpicker.xposed

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hooks Solid Explorer's StartupResolver, SolidExplorer#isActionPick, HorizontalPager, and SEDatabase:
 * 1. Enables both Panel 1 and Panel 2 inside SolidExplorerPicker.
 * 2. Bypasses hardcoded RecentsPlugin in file picker mode (opens default/root folder).
 * 3. Loads Panel 1's chosen local path AND Panel 2's chosen network path simultaneously,
 *    and switches HorizontalPager to the chosen active panel (1 or 2), including onNewIntent.
 * 4. Syncs Solid Explorer's configured network/cloud FileSystemDescriptors to SolidPicker app
 *    only when the list actually changes (throttled, zero unnecessary background wakeups).
 */
object SolidExplorerHook {

    private const val TAG = "[SolidPicker/Solid]"
    private const val STARTUP_RESOLVER_CLASS = "pl.solidexplorer.panel.StartupResolver"
    private const val STARTUP_BUNDLE_CLASS = "pl.solidexplorer.panel.StartupResolver\$StartupBundle"
    private const val LOCAL_STORAGE_CLASS = "pl.solidexplorer.filesystem.storage.LocalStorage"
    private const val FS_DESCRIPTOR_CLASS = "pl.solidexplorer.filesystem.FileSystemDescriptor"
    private const val SE_DATABASE_CLASS = "pl.solidexplorer.common.database.SEDatabase"
    private const val SOLID_PICKER_ACTIVITY = "pl.solidexplorer.SolidExplorerPicker"
    private const val SOLID_MAIN_ACTIVITY = "pl.solidexplorer.SolidExplorer"
    private const val NETWORK_SYNC_COOLDOWN_MS = 60_000L

    private val inResolve = ThreadLocal<Boolean>()
    private val panelSwitched: MutableSet<Activity> =
        Collections.newSetFromMap(Collections.synchronizedMap(WeakHashMap()))
    private val syncInFlight = AtomicBoolean(false)

    @Volatile
    private var lastSyncedJson: String? = null

    @Volatile
    private var lastSyncCheckMs: Long = 0L

    private val prefs: XSharedPreferences by lazy {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.PREFS_NAME).apply {
            makeWorldReadable()
        }
    }

    private fun reloadPrefsIfChanged() {
        if (prefs.hasFileChanged()) {
            prefs.reload()
        }
    }

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        val resolverClass = XposedHelpers.findClassIfExists(STARTUP_RESOLVER_CLASS, cl)
        if (resolverClass == null) {
            XposedBridge.log("$TAG Class not found: $STARTUP_RESOLVER_CLASS")
            return
        }

        XposedBridge.log("$TAG Hooking $STARTUP_RESOLVER_CLASS, $SOLID_MAIN_ACTIVITY#isActionPick, Activity#onResume & onNewIntent")

        val solidMainClass = XposedHelpers.findClassIfExists(SOLID_MAIN_ACTIVITY, cl)
        if (solidMainClass != null) {
            XposedHelpers.findAndHookMethod(
                solidMainClass,
                "isActionPick",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (activity.javaClass.name != SOLID_PICKER_ACTIVITY) return
                        reloadPrefsIfChanged()
                        if (!prefs.getBoolean(Prefs.KEY_ENABLED, true)) return
                        if (prefs.getBoolean(Prefs.KEY_SHOW_CHOOSER_DIALOG, true) ||
                            activity.intent?.hasExtra(Prefs.EXTRA_SOLID_PANEL) == true
                        ) {
                            log("SolidExplorer#isActionPick() -> false (enabling 2 panels in SolidExplorerPicker)")
                            param.result = false
                        }
                    }
                }
            )
        }

        XposedHelpers.findAndHookMethod(
            resolverClass,
            "resolve",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        reloadPrefsIfChanged()
                        val enabled = prefs.getBoolean(Prefs.KEY_ENABLED, true)
                        if (!enabled) {
                            inResolve.set(false)
                            return
                        }

                        val panelIndex = param.args[0] as? Int ?: 0
                        val intent = XposedHelpers.getObjectField(param.thisObject, "c") as? Intent

                        if (intent != null) {
                            val (fsId, customPath) = when (panelIndex) {
                                0 -> intent.getLongExtra(Prefs.EXTRA_SOLID_P1_FS_ID, 0L) to
                                    intent.getStringExtra(Prefs.EXTRA_SOLID_P1_PATH)
                                1 -> intent.getLongExtra(Prefs.EXTRA_SOLID_P2_FS_ID, 0L) to
                                    intent.getStringExtra(Prefs.EXTRA_SOLID_P2_PATH)
                                else -> 0L to null
                            }

                            if (!customPath.isNullOrBlank()) {
                                val bundle = createCustomStartupBundle(cl, fsId, customPath)
                                if (bundle != null) {
                                    log("StartupResolver.resolve(panel=$panelIndex) -> custom fsId=$fsId path=$customPath")
                                    param.result = bundle
                                    return
                                }
                            }
                        }

                        val skipRecents = prefs.getBoolean(Prefs.KEY_SOLID_SKIP_RECENTS, true)
                        inResolve.set(skipRecents)
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG Error in resolve beforeHook: $t")
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    inResolve.set(false)
                }
            }
        )

        XposedHelpers.findAndHookMethod(
            resolverClass,
            "isActionFilePicker",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (inResolve.get() == true) {
                        log("Bypassing RecentsPlugin in StartupResolver.resolve -> using default startup location")
                        param.result = false
                    }
                }
            }
        )

        // Handle singleTop reuse of SolidExplorerPicker so panel switching also works on repeated intents
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onNewIntent",
            Intent::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    if (activity.javaClass.name != SOLID_PICKER_ACTIVITY) return
                    val newIntent = param.args[0] as? Intent ?: return
                    if (newIntent.hasExtra(Prefs.EXTRA_SOLID_PANEL)) {
                        panelSwitched.remove(activity)
                        maybeSwitchPanel(activity, newIntent)
                    }
                }
            }
        )

        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val clsName = activity.javaClass.name
                    if (clsName == SOLID_PICKER_ACTIVITY || clsName == SOLID_MAIN_ACTIVITY) {
                        syncNetworksAsyncIfNeeded(activity.applicationContext, cl)
                    }
                    if (clsName == SOLID_PICKER_ACTIVITY) {
                        maybeSwitchPanel(activity, activity.intent)
                    }
                }
            }
        )
    }

    private fun createCustomStartupBundle(cl: ClassLoader, fsId: Long, path: String): Any? {
        return try {
            val descriptor = if (fsId > 0L) {
                val descClass = XposedHelpers.findClass(FS_DESCRIPTOR_CLASS, cl)
                XposedHelpers.callStaticMethod(descClass, "getById", fsId)
            } else {
                val localClass = XposedHelpers.findClass(LOCAL_STORAGE_CLASS, cl)
                XposedHelpers.getStaticObjectField(localClass, "LOCAL_DESCRIPTOR")
            } ?: return null

            val bundleClass = XposedHelpers.findClass(STARTUP_BUNDLE_CLASS, cl)
            XposedHelpers.newInstance(bundleClass, descriptor, path)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Failed to create StartupBundle(fsId=$fsId, path=$path): $t")
            null
        }
    }

    private fun maybeSwitchPanel(activity: Activity, intent: Intent?) {
        if (intent == null || !intent.hasExtra(Prefs.EXTRA_SOLID_PANEL)) return
        if (!panelSwitched.add(activity)) return

        val targetPanel = intent.getIntExtra(Prefs.EXTRA_SOLID_PANEL, 0).coerceIn(0, 1)
        activity.window?.decorView?.post {
            try {
                val pager = XposedHelpers.getObjectField(activity, "c") ?: return@post
                XposedHelpers.callMethod(pager, "setCurrentScreen", targetPanel, false)
                log("Switched HorizontalPager to panel ${targetPanel + 1} (index=$targetPanel)")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to switch HorizontalPager screen: $t")
            }
        }
    }

    private fun syncNetworksAsyncIfNeeded(context: Context, cl: ClassLoader) {
        val now = System.currentTimeMillis()
        if (lastSyncedJson != null && now - lastSyncCheckMs < NETWORK_SYNC_COOLDOWN_MS) {
            return
        }
        if (!syncInFlight.compareAndSet(false, true)) return
        lastSyncCheckMs = now

        Thread({
            try {
                val dbClass = XposedHelpers.findClass(SE_DATABASE_CLASS, cl)
                val db = XposedHelpers.callStaticMethod(dbClass, "getInstance") ?: return@Thread
                val table = XposedHelpers.callMethod(db, "getTable", "file_systems") ?: return@Thread
                val rows = XposedHelpers.callMethod(table, "select") as? List<*> ?: return@Thread

                val localClass = XposedHelpers.findClass(LOCAL_STORAGE_CLASS, cl)
                val localDesc = XposedHelpers.getStaticObjectField(localClass, "LOCAL_DESCRIPTOR")
                val localId = try {
                    XposedHelpers.callMethod(localDesc, "getId") as? Long ?: -1L
                } catch (_: Throwable) {
                    -1L
                }

                val arr = JSONArray()
                for (row in rows) {
                    if (row == null) continue
                    val id = try {
                        XposedHelpers.getLongField(row, "mId")
                    } catch (_: Throwable) {
                        continue
                    }
                    if (id <= 0L || id == localId) continue
                    val displayName = try {
                        XposedHelpers.getObjectField(row, "mDisplayName") as? String
                    } catch (_: Throwable) {
                        null
                    }?.takeIf { it.isNotBlank() } ?: "Network #$id"

                    val desc = try {
                        XposedHelpers.getObjectField(row, "mDescription") as? String
                    } catch (_: Throwable) {
                        null
                    }.orEmpty()

                    val label = if (desc.isNotBlank() && desc != displayName) {
                        "$displayName ($desc)"
                    } else {
                        displayName
                    }

                    arr.put(
                        JSONObject().apply {
                            put("label", label)
                            put("path", "/")
                            put("fsId", id)
                        }
                    )
                }

                val json = arr.toString()
                if (json == lastSyncedJson) {
                    return@Thread
                }
                lastSyncedJson = json

                val broadcast = Intent(Prefs.ACTION_SYNC_NETWORKS_RESULT).apply {
                    component = ComponentName(
                        BuildConfig.APPLICATION_ID,
                        "${BuildConfig.APPLICATION_ID}.SolidNetworkReceiver"
                    )
                    putExtra(Prefs.EXTRA_NETWORKS_JSON, json)
                }
                context.sendBroadcast(broadcast)
                log("Synced ${arr.length()} Solid Explorer network/cloud locations")
            } catch (t: Throwable) {
                log("Network sync skipped/failed: $t")
            } finally {
                syncInFlight.set(false)
            }
        }, "SolidPicker-NetSync").start()
    }

    private fun log(message: String) {
        if (prefs.getBoolean(Prefs.KEY_DEBUG_LOG, false)) {
            XposedBridge.log("$TAG $message")
        }
    }
}
