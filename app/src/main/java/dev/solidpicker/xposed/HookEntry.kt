package dev.solidpicker.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[SolidPicker]"
        private const val SOLID_EXPLORER_PACKAGE = "pl.solidexplorer2"
        private val DOCUMENTS_UI_PACKAGES = setOf(
            "com.google.android.documentsui",
            "com.android.documentsui"
        )
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            in DOCUMENTS_UI_PACKAGES -> {
                XposedBridge.log("$TAG Loaded in ${lpparam.packageName} (process=${lpparam.processName})")
                DocumentsUiHook.install(lpparam)
            }
            SOLID_EXPLORER_PACKAGE -> {
                XposedBridge.log("$TAG Loaded in ${lpparam.packageName} (process=${lpparam.processName})")
                SolidExplorerHook.install(lpparam)
                SolidEnhancementsHook.install(lpparam)
            }
        }
    }
}
