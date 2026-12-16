package com.xposed.douyinhelper

/** Activity resumes can supply a host loader after its early bootstrap has finished. */
internal class HookProbeRetry {
    private var lastLoader: ClassLoader? = null
    private var lastAttempt = 0L
    @Volatile private var installed = false

    fun shouldProbe(loader: ClassLoader, now: Long): Boolean {
        if (installed || (loader === lastLoader && now - lastAttempt < 2_000L)) return false
        lastLoader = loader
        lastAttempt = now
        return true
    }

    fun complete() { installed = true }
}
