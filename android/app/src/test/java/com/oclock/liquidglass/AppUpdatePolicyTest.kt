package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class AppUpdatePolicyTest {
    private val apk = "https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/OClock-Liquid-Glass-v1.4.0.apk"
    @Test fun onlyHttpsApksFromOurReleasePathAreAccepted() {
        assertTrue(AppUpdatePolicy.allowedApk(apk))
        for (url in listOf(apk.replace("https:", "http:"), apk.replace("github.com", "github.com.evil.example"),
            apk.replace("ujs3t/", "someone/"), apk + "?redirect=evil", apk + "#x", "file:///tmp/update.apk",
            apk.replace("github.com", "user@github.com"), apk.replace("github.com", "github.com:8080"),
            apk.replace("/v1.4.0-debug/", "/v1.4.0-debug/../"), apk.replace(".apk", ".zip"))) {
            assertFalse(url, AppUpdatePolicy.allowedApk(url))
        }
    }
    @Test fun updateRequiresStrictlyHigherBuildCode() {
        assertTrue(AppUpdatePolicy.isNewer(1002, 1001))
        assertFalse(AppUpdatePolicy.isNewer(1001, 1001))
        assertFalse(AppUpdatePolicy.isNewer(5, 1001))
    }
    @Test fun sha256MustBeExactly64HexDigits() {
        assertTrue(AppUpdatePolicy.validHash("ab12".repeat(16)))
        assertFalse(AppUpdatePolicy.validHash("ab12".repeat(15)))
        assertFalse(AppUpdatePolicy.validHash("z".repeat(64)))
    }
    @Test fun periodicChecksAreBatteryConscious() {
        assertEquals(21600000L, AppUpdatePolicy.CHECK_INTERVAL_MS)
        assertTrue(AppUpdatePolicy.MAX_APK_BYTES in 10000000L..100000000L)
    }
    @Test fun systemNoticeRequiresPermissionANewerVersionAndNoPreviousNoticeForThatBuild() {
        assertTrue(AppUpdatePolicy.shouldNotify(1200, 1100, -1, true))
        assertFalse(AppUpdatePolicy.shouldNotify(1200, 1100, 1200, true))
        assertFalse(AppUpdatePolicy.shouldNotify(1199, 1100, 1200, true))
        assertFalse(AppUpdatePolicy.shouldNotify(1200, 1200, -1, true))
        assertFalse(AppUpdatePolicy.shouldNotify(1100, 1200, -1, true))
        assertFalse(AppUpdatePolicy.shouldNotify(1200, 1100, -1, false))
        // A denied permission does not consume a version; it can alert after grant.
        assertTrue(AppUpdatePolicy.shouldNotify(1200, 1100, -1, true))
    }

}
