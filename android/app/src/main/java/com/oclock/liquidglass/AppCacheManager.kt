package com.oclock.liquidglass

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.Locale

/**
 * Safe cache management across version updates and manual user cleanup.
 *
 * Strictly deletes ONLY regenerable disk/RAM caches (clock glyph/boot cache,
 * extracted home icon caches, blurred/sprite/matte GPU caches, and stale downloaded
 * update APKs). Never removes user config, custom wallpaper/subject files, photo
 * widget images, Home layout/widgets, or PIN credentials.
 */
internal object AppCacheManager {
    private const val META_PREFS = "oclock_cache_meta"
    private const val KEY_LAST_VERSION_CODE = "last_cache_version_code"

    fun currentVersionCode(context: Context): Long = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(0L)

    /**
     * Automatically clears stale regenerable disk & memory caches once whenever the
     * installed app's versionCode changes, preventing cross-version cache conflicts
     * while preserving saved performance reports and all user data.
     */
    fun purgeOnVersionUpgrade(context: Context): Boolean {
        val current = currentVersionCode(context)
        val prefs = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getLong(KEY_LAST_VERSION_CODE, -1L)
        if (previous == current && current > 0L) return false
        if (previous != -1L && previous != current) {
            clearDiskCaches(context, includeUpdateApk = true, includePerfReports = false)
            clearMemoryCaches(includeCustomWallRam = false)
            // Clear stale update manifest/pending state when upgraded past pending version.
            val upPrefs = UpdateRepository.prefs(context)
            if (upPrefs.getLong("download_id", -1L) < 0L) {
                upPrefs.edit()
                    .remove("available")
                    .remove("pending")
                    .remove("install_prompted")
                    .remove("last_check")
                    .apply()
            }
            prefs.edit().putLong(KEY_LAST_VERSION_CODE, current).apply()
            return true
        }
        // First time recording on an existing or fresh install: still drop any legacy
        // pre-v7 icon cache directories left over by much older releases.
        deleteLegacyIconDirs(context.cacheDir)
        prefs.edit().putLong(KEY_LAST_VERSION_CODE, current).apply()
        return false
    }

    /** Measures regenerable cache bytes (cacheDir excluding perf/ unless requested + update APK). */
    fun measureCacheBytes(context: Context, includePerfReports: Boolean = false): Long {
        var total = 0L
        val cacheDir = context.cacheDir
        if (cacheDir != null && cacheDir.exists()) {
            val children = cacheDir.listFiles() ?: emptyArray()
            for (child in children) {
                if (!includePerfReports && child.isDirectory && child.name == "perf") continue
                total += directoryBytes(child)
            }
        }
        val apk = updateApkFile(context)
        if (apk != null && apk.exists() && apk.isFile) {
            total += apk.length().coerceAtLeast(0L)
        }
        return total
    }

    /**
     * Clears all regenerable disk caches, optional downloaded update APK, stale update
     * metadata, and static in-memory render caches. Returns total bytes freed on disk.
     */
    fun clearAll(
        context: Context,
        includeUpdateApk: Boolean = true,
        includePerfReports: Boolean = false,
        includeCustomWallRam: Boolean = true
    ): Long {
        val freed = clearDiskCaches(context, includeUpdateApk, includePerfReports)
        clearMemoryCaches(includeCustomWallRam = includeCustomWallRam)
        val upPrefs = UpdateRepository.prefs(context)
        if (includeUpdateApk && upPrefs.getLong("download_id", -1L) < 0L) {
            upPrefs.edit()
                .remove("available")
                .remove("pending")
                .remove("install_prompted")
                .remove("last_check")
                .apply()
        } else {
            upPrefs.edit().remove("last_check").apply()
        }
        val current = currentVersionCode(context)
        if (current > 0L) {
            context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_VERSION_CODE, current).apply()
        }
        return freed
    }

    fun clearMemoryCaches(includeCustomWallRam: Boolean = false) {
        HomeEditItemView.clearAppSpriteCache()
        HomeSurfaceFrame.clearMattePlateCache()
        HomeInnerLight.clearCache()
        HomeIconTint.clearFilterCache()
        LiquidGlassShaders.clearBlurredBackdropCache()
        ClockGlassView.clearCachedArtifact()
        ClockGlyphRenderer.clearAllStaticCaches()
        WallpaperEngine.clearPresetCache()
        if (includeCustomWallRam) {
            StateStore.clearRamCaches()
        }
    }

    fun formatBytesArabic(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "فارغ"
            safe < 1024L * 1024L -> "${(safe / 1024L).coerceAtLeast(1L)} KB"
            else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        }
    }

    private fun clearDiskCaches(
        context: Context,
        includeUpdateApk: Boolean,
        includePerfReports: Boolean
    ): Long {
        var freed = 0L
        val cacheDir = context.cacheDir
        if (cacheDir != null && cacheDir.exists()) {
            val children = cacheDir.listFiles() ?: emptyArray()
            for (child in children) {
                if (!includePerfReports && child.isDirectory && child.name == "perf") continue
                freed += deleteRecursivelyCounting(child)
            }
        }
        // Recreate expected icon cache folder cleanly so background discovery never races mkdirs.
        runCatching { File(context.cacheDir, "home_glyphs_v7").mkdirs() }
        if (includeUpdateApk) {
            val apk = updateApkFile(context)
            if (apk != null && apk.exists() && apk.isFile) {
                val len = apk.length().coerceAtLeast(0L)
                if (apk.delete()) freed += len
            }
        }
        return freed
    }

    private fun deleteLegacyIconDirs(cacheDir: File?) {
        if (cacheDir == null || !cacheDir.exists()) return
        val children = cacheDir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory && child.name.startsWith("home_glyphs_") && child.name != "home_glyphs_v7") {
                deleteRecursivelyCounting(child)
            }
        }
    }

    private fun updateApkFile(context: Context): File? = runCatching {
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "oclock-update.apk") }
    }.getOrNull()

    private fun directoryBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length().coerceAtLeast(0L)
        var sum = 0L
        val children = file.listFiles() ?: return 0L
        for (c in children) sum += directoryBytes(c)
        return sum
    }

    private fun deleteRecursivelyCounting(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length().coerceAtLeast(0L)
            return if (file.delete()) len else 0L
        }
        var sum = 0L
        val children = file.listFiles()
        if (children != null) {
            for (c in children) sum += deleteRecursivelyCounting(c)
        }
        file.delete()
        return sum
    }
}
