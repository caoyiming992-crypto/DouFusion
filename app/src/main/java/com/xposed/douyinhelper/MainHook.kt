package com.xposed.douyinhelper

import android.app.Application
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xposed.douyinhelper.hook.SharePanelHook
import com.xposed.douyinhelper.hook.SelectedCommentHook
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class MainHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(p: XC_LoadPackage.LoadPackageParam) {
        if (p.packageName != HookBridge.PACKAGE || p.processName != p.packageName) return
        runCatching {
            val attach = object : XC_MethodHook() {
                var unhook: Unhook? = null
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val app = param.thisObject as? Application ?: return
                        if (app.packageName != p.packageName || !HookBridge.initialize(app)) return
                        unhook?.unhook()
                        HookBridge.startInstall {
                            if (HookBridge.supported(app)) app.mainExecutor.execute { EntryPoints(app).start() }
                        }
                    }
                }
            }
            attach.unhook = XposedHelpers.findAndHookMethod(
                Application::class.java, "attach", Context::class.java, attach)
        }
    }

    private class EntryPoints(private val app: Application) : Application.ActivityLifecycleCallbacks {
        private val panels = SharePanelHook()
        private val comments = SelectedCommentHook()
        private val retry = HookProbeRetry()

        fun start() {
            app.registerActivityLifecycleCallbacks(this)
            probe(app.classLoader)
            Handler(Looper.getMainLooper()).postDelayed({ probe(app.classLoader) }, 2_200L)
        }

        private fun probe(loader: ClassLoader) {
            if (!retry.shouldProbe(loader, SystemClock.elapsedRealtime())) return
            HookBridge.startInstall {
                HookBridge.addProbe(panels.install(loader))
                HookBridge.addProbe(comments.install(loader))
                if (panels.installed && comments.installed) retry.complete()
                HookBridge.refresh(force = true)
            }
        }

        override fun onActivityResumed(activity: Activity) {
            HookBridge.resumed(activity)
            probe(activity.classLoader)
            comments.refreshVisible()
            HookBridge.refresh()
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = HookBridge.paused(activity)
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
