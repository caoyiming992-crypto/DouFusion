package com.xposed.douyinhelper

import org.junit.Assert.*
import org.junit.Test

class HookProbeRetryTest {
    @Test fun activityLoaderRecoversBeforeWindowReopenAndStopsAfterInstallation() {
        val retry = HookProbeRetry()
        val bootstrap = object : ClassLoader() {}
        val actualActivity = object : ClassLoader() {}
        assertTrue(retry.shouldProbe(bootstrap, 0))
        assertFalse(retry.shouldProbe(bootstrap, 500))
        assertTrue(retry.shouldProbe(actualActivity, 600))
        assertTrue(retry.shouldProbe(actualActivity, 2_800))
        retry.complete()
        assertFalse(retry.shouldProbe(actualActivity, 120_000))
    }
}
