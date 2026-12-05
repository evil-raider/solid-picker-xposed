package dev.solidpicker.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[SolidPicker]"
        private val TARGET_PACKAGES = setOf(
            "com.google.android.documentsui",
            "com.android.documentsui"
        )
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName !in TARGET_PACKAGES) return
        XposedBridge.log("$TAG Loaded in ${lpparam.packageName} (process=${lpparam.processName})")
        DocumentsUiHook.install(lpparam)
    }
}
