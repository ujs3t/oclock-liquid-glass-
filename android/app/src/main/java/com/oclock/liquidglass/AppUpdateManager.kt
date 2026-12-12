package com.oclock.liquidglass

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class AppUpdate(val code: Long, val name: String, val url: String, val sha256: String, val bytes: Long) {
    fun json() = JSONObject().put("versionCode", code).put("versionName", name)
        .put("apkUrl", url).put("sha256", sha256).put("size", bytes).toString()
    companion object {
        fun parse(raw: String): AppUpdate {
            val j = JSONObject(raw)
            val info = AppUpdate(j.getLong("versionCode"), j.getString("versionName"),
                j.getString("apkUrl"), j.getString("sha256"), j.getLong("size"))
            require(info.code > 0 && info.name.length in 1..80 && AppUpdatePolicy.allowedApk(info.url) &&
                AppUpdatePolicy.validHash(info.sha256) && info.bytes in 1..AppUpdatePolicy.MAX_APK_BYTES)
            return info
        }
    }
}

internal object UpdateRepository {
    fun prefs(context: Context) = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    @Suppress("DEPRECATION")
    fun installedCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }
    fun available(context: Context): AppUpdate? = try {
        AppUpdate.parse(prefs(context).getString("available", "") ?: "").takeIf {
            AppUpdatePolicy.isNewer(it.code, installedCode(context))
        }
    } catch (_: Exception) { null }
    fun check(context: Context): AppUpdate? {
        val connection = URL(AppUpdatePolicy.MANIFEST_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.setRequestProperty("Cache-Control", "no-cache")
        try {
            require(connection.responseCode == 200)
            val raw = connection.inputStream.use { stream ->
                val bytes = stream.readBytesLimited(16384)
                String(bytes, Charsets.UTF_8)
            }
            val update = AppUpdate.parse(raw)
            prefs(context).edit().putString("available", update.json())
                .putLong("last_check", System.currentTimeMillis()).apply()
            val available = available(context)
            if (available != null) AppUpdateNotifications.showAvailable(context, available)
            else AppUpdateNotifications.clearIfInstalled(context)
            return available
        } finally { connection.disconnect() }
    }
    private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            require(out.size() + n <= limit)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}

class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try { UpdateRepository.check(applicationContext); Result.success() }
        catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.success() }
    }
}

/** DownloadManager survives process death. Installation is only opened in a resumed activity,
 * after size, SHA-256, package, version and signer checks. Android owns user consent. */
class AppUpdateManager(private val activity: Activity,
    private val onDownloadProgress: (Float?) -> Unit = {},
    private val showNotice: (String, String?, (() -> Unit)?) -> Unit) {
    private fun show(message: String, action: String?, callback: (() -> Unit)?) {
        showNotice(message, action, callback)
        if (!message.startsWith("جارٍ تنزيل")) onDownloadProgress(null)
    }
    private val prefs = UpdateRepository.prefs(activity)
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val downloads = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private var resumed = false
    private var busy = false
    private var checking = false
    private var closed = false
    private var announced = -1L
    private var installerOpened = false
    private val poll = object : Runnable {
        override fun run() {
            if (!resumed || closed) return
            inspectDownload()
            if (!busy && prefs.getLong("download_id", -1) < 0) {
                UpdateRepository.available(activity)?.let { offer(it, false) }
                if (System.currentTimeMillis() - prefs.getLong("last_check", 0) >= AppUpdatePolicy.CHECK_INTERVAL_MS) check(false)
            }
            handler.postDelayed(this, if (prefs.getLong("download_id", -1) >= 0) 750L else 60000L)
        }
    }

    init {
        AppUpdateNotifications.ensureChannel(activity)
        AppUpdateNotifications.clearIfInstalled(activity)
        val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(activity).enqueueUniquePeriodicWork("oclock-app-updates", ExistingPeriodicWorkPolicy.KEEP, request)
        val current = UpdateRepository.installedCode(activity)
        val previous = prefs.getLong("seen_version", current)
        if (current > previous) handler.post { show("تم تحديث OClock بنجاح", null, null) }
        prefs.edit().putLong("seen_version", current).apply()
        val pending = pending()
        if (pending != null && pending.code <= current) clearDownload()
    }

    fun resume() {
        resumed = true
        UpdateRepository.available(activity)?.let { AppUpdateNotifications.showAvailable(activity, it) }
        // Return from the source-permission screen should continue a verified download.
        if (!prefs.getBoolean("install_prompted", false)) installerOpened = false
        handler.removeCallbacks(poll); handler.post(poll)
    }
    fun pause() { resumed = false; handler.removeCallbacks(poll) }
    fun close() { closed = true; pause(); executor.shutdownNow() }
    fun check(manual: Boolean = true) {
        if (checking || closed) return
        if (prefs.getLong("download_id", -1) >= 0) { installerOpened = false; inspectDownload(); return }
        checking = true
        if (manual) show("جارٍ البحث عن تحديث…", null, null)
        executor.execute {
            try {
                val update = UpdateRepository.check(activity)
                handler.post {
                    checking = false
                    if (closed || !resumed) return@post
                    if (update != null) offer(update, manual)
                    else if (manual) show("أنت تستخدم أحدث إصدار", null, null)
                }
            } catch (_: Exception) {
                // Back off offline/error checks; a manual tap always bypasses this timestamp.
                prefs.edit().putLong("last_check", System.currentTimeMillis() - AppUpdatePolicy.CHECK_INTERVAL_MS + 15 * 60 * 1000L).apply()
                handler.post { checking = false; if (manual && !closed) show("تعذّر فحص التحديث؛ حاول مجددًا", "إعادة المحاولة", { check() }) }
            }
        }
    }
    private fun offer(update: AppUpdate, manual: Boolean) {
        if (!manual && announced == update.code) return
        announced = update.code
        show("تحديث جديد · ${update.name}", "تنزيل", { download(update) })
    }
    private fun pending(): AppUpdate? = try { AppUpdate.parse(prefs.getString("pending", "") ?: "") } catch (_: Exception) { null }
    private fun apkFile(): File = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "oclock-update.apk")
    private fun download(update: AppUpdate) {
        if (prefs.getLong("download_id", -1) >= 0 || busy) return
        try {
            val file = apkFile()
            file.parentFile?.mkdirs()
            file.delete()
            val request = DownloadManager.Request(Uri.parse(update.url))
                .setTitle("تحديث OClock ${update.name}")
                .setDescription("بعد التنزيل، وافق على التثبيت لتحديث التطبيق")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, file.name)
            prefs.edit().putString("pending", update.json()).putLong("download_id", downloads.enqueue(request)).apply()
            show("جارٍ تنزيل التحديث…", "إلغاء", { clearDownload(); show("تم إلغاء التنزيل", null, null) })
            onDownloadProgress(-1f)
            handler.removeCallbacks(poll); handler.post(poll)
        } catch (_: Exception) { show("تعذّر بدء التنزيل", "إعادة المحاولة", { download(update) }) }
    }
    private fun inspectDownload() {
        if (busy || installerOpened) return
        val id = prefs.getLong("download_id", -1)
        if (id < 0) return
        try {
            downloads.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (!cursor.moveToFirst()) { clearDownload(); return }
                when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        if (prefs.getBoolean("install_prompted", false)) {
                            installerOpened = true
                            show("التحديث جاهز للتثبيت", "تثبيت", { installerOpened = false; verifyAndInstall() })
                        } else verifyAndInstall()
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val update = pending()
                        clearDownload()
                        show("فشل تنزيل التحديث", "إعادة المحاولة", { if (update != null) download(update) else check() })
                    }
                    else -> {
                        val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        if (total > AppUpdatePolicy.MAX_APK_BYTES || done > AppUpdatePolicy.MAX_APK_BYTES) {
                            clearDownload()
                            show("حجم التحديث غير صالح؛ تم إيقاف التنزيل", null, null)
                            return
                        }
                        show("جارٍ تنزيل التحديث", "إلغاء", { clearDownload(); show("تم إلغاء التنزيل", null, null) })
                        onDownloadProgress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
                    }
                }
            }
        } catch (_: Exception) { show("تعذّر متابعة التنزيل", "إعادة المحاولة", { inspectDownload() }) }
    }
    @Suppress("DEPRECATION")
    private fun verifyAndInstall() {
        val expected = pending() ?: run { clearDownload(); return }
        busy = true
        show("اكتمل التنزيل · جارٍ فحص الأمان", null, null)
        onDownloadProgress(1f)
        executor.execute {
            try {
                val file = apkFile()
                require(file.length() == expected.bytes && file.length() <= AppUpdatePolicy.MAX_APK_BYTES) { "size" }
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                }
                require(digest.digest().joinToString("") { "%02x".format(it) }.equals(expected.sha256, true)) { "hash" }
                val pm = activity.packageManager
                val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
                val archive = pm.getPackageArchiveInfo(file.path, flags) ?: error("package")
                val installed = pm.getPackageInfo(activity.packageName, flags)
                require(archive.packageName == activity.packageName) { "package" }
                val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
                require(code == expected.code && code > UpdateRepository.installedCode(activity)) { "version" }
                val oldSigners = if (Build.VERSION.SDK_INT >= 28) installed.signingInfo?.apkContentsSigners else installed.signatures
                val newSigners = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
                require(!oldSigners.isNullOrEmpty() && !newSigners.isNullOrEmpty() && oldSigners.toSet() == newSigners.toSet()) { "signer" }
                handler.post {
                    busy = false
                    if (!closed && resumed) openInstaller()
                }
            } catch (error: Exception) {
                handler.post {
                    busy = false
                    clearDownload()
                    if (!closed) show(if (error.message == "signer") "توقيع التحديث مختلف؛ لن يتم تثبيته حفاظًا على بياناتك" else "لم يجتز التحديث فحص الأمان؛ أعد التنزيل", "فحص", { check() })
                }
            }
        }
    }
    private fun openInstaller() {
        if (!resumed || closed) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            installerOpened = true
            show("اسمح لـ OClock بتثبيت التحديث، ثم ارجع للتطبيق", "السماح", {
                try { installerOpened = false; activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) }
                catch (_: Exception) { installerOpened = false }
            })
            return
        }
        try {
            installerOpened = true
            prefs.edit().putBoolean("install_prompted", true).apply()
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile())
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            show("التحديث جاهز؛ أكّد التثبيت في نافذة أندرويد", "تثبيت", { installerOpened = false; verifyAndInstall() })
        } catch (_: Exception) { installerOpened = false; show("تعذّر فتح المثبّت", "إعادة المحاولة", { openInstaller() }) }
    }
    /** Cancels any pending/stale update download, deletes the cached APK, and resets update-check cache. */
    fun clearCachedUpdate() {
        clearDownload()
        installerOpened = false
        onDownloadProgress(-1f)
        prefs.edit().remove("available").remove("last_check").apply()
    }
    private fun clearDownload() {
        val id = prefs.getLong("download_id", -1)
        if (id >= 0) try { downloads.remove(id) } catch (_: Exception) {}
        prefs.edit().remove("download_id").remove("pending").remove("install_prompted").apply()
        apkFile().delete()
    }
}
