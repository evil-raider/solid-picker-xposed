package dev.solidpicker.xposed

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Hooks Solid Explorer's StartupResolver so that when SolidExplorerPicker is opened
 * (via GET_CONTENT / OPEN_DOCUMENT), it skips the hardcoded RecentsPlugin fallback
 * and opens the user's normal default startup folder (e.g., Internal Storage root).
 */
object SolidExplorerHook {

    private const val TAG = "[SolidPicker/Solid]"
    private const val STARTUP_RESOLVER_CLASS = "pl.solidexplorer.panel.StartupResolver"

    private val inResolve = ThreadLocal<Boolean>()

    private val prefs: XSharedPreferences by lazy {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.PREFS_NAME).apply {
            makeWorldReadable()
        }
    }

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val resolverClass = XposedHelpers.findClassIfExists(
            STARTUP_RESOLVER_CLASS,
            lpparam.classLoader
        )
        if (resolverClass == null) {
            XposedBridge.log("$TAG Class not found: $STARTUP_RESOLVER_CLASS")
            return
        }

        XposedBridge.log("$TAG Hooking $STARTUP_RESOLVER_CLASS#resolve(int) & isActionFilePicker()")

        XposedHelpers.findAndHookMethod(
            resolverClass,
            "resolve",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    prefs.reload()
                    val enabled = prefs.getBoolean(Prefs.KEY_ENABLED, true)
                    val skipRecents = prefs.getBoolean(Prefs.KEY_SOLID_SKIP_RECENTS, true)
                    inResolve.set(enabled && skipRecents)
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
    }

    private fun log(message: String) {
        if (prefs.getBoolean(Prefs.KEY_DEBUG_LOG, true)) {
            XposedBridge.log("$TAG $message")
        }
    }
}
