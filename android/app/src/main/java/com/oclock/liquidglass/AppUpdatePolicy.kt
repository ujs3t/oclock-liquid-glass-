package com.oclock.liquidglass

import java.net.URI

/** All executable updates are pinned to this repository and checked before installation. */
object AppUpdatePolicy {
    const val MANIFEST_URL = "https://github.com/ujs3t/oclock-liquid-glass-/releases/download/v1.4.0-debug/update.json"
    const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    const val MAX_APK_BYTES = 80L * 1024 * 1024
    fun allowedApk(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && u.host == "github.com" && u.userInfo == null && u.port == -1 &&
            u.path.startsWith("/ujs3t/oclock-liquid-glass-/releases/download/") && u.path.endsWith(".apk") &&
            !u.path.contains("/../") && u.query == null && u.fragment == null
    } catch (_: Exception) { false }
    fun isNewer(remote: Long, installed: Long) = remote > installed
    fun shouldNotify(remote: Long, installed: Long, lastNotified: Long, permitted: Boolean): Boolean =
        permitted && isNewer(remote, installed) && remote > lastNotified
    fun validHash(hash: String) = hash.matches(Regex("[0-9a-fA-F]{64}"))
}
