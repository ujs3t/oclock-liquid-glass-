package com.oclock.liquidglass

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Local OS notices on discovery, not a push server. WorkManager timing is owned by Android. */
internal object AppUpdateNotifications {
    const val CHANNEL_ID = "oclock_app_updates_v1"
    const val ACTION_SHOW_UPDATE = "com.oclock.liquidglass.SHOW_APP_UPDATE"
    const val REQUEST_PERMISSION = 204
    private const val NOTIFICATION_ID = 4103

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "تحديثات التطبيق", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "إشعار عند اكتشاف إصدار جديد من OClock"
            enableVibration(false)
        })
    }

    fun requestPermissionIfNeeded(activity: Activity, userRequested: Boolean = false) {
        ensureChannel(activity)
        if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(activity,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            if (userRequested) openSettings(activity)
            return
        }
        val prefs = UpdateRepository.prefs(activity)
        val asked = prefs.getBoolean("update_notification_permission_asked", false)
        if (asked && !userRequested) return
        if (asked && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)) {
            if (userRequested) openSettings(activity)
            return
        }
        prefs.edit().putBoolean("update_notification_permission_asked", true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_PERMISSION)
    }

    private fun openSettings(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID))
        } catch (_: Exception) {
            try { activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)) } catch (_: Exception) {}
        }
    }

    /** Dedupe is persisted only AFTER a permitted notify succeeds, never when permission is denied. */
    @Synchronized fun showAvailable(context: Context, update: AppUpdate) {
        try {
            ensureChannel(context)
            val installed = UpdateRepository.installedCode(context)
            val prefs = UpdateRepository.prefs(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val permitted = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
            if (!AppUpdatePolicy.shouldNotify(update.code, installed, prefs.getLong("last_notified_code", -1L), permitted)) return
            val intent = Intent(context, MainActivity::class.java).setAction(ACTION_SHOW_UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap = PendingIntent.getActivity(context, NOTIFICATION_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_update_notification)
                .setColor(0xff75cfff.toInt())
                .setContentTitle("تحديث جديد لـ OClock · ${update.name}")
                .setContentText("اضغط لفتح التطبيق ومراجعة التحديث")
                .setStyle(NotificationCompat.BigTextStyle().bigText("الإصدار ${update.name} متوفر. اضغط لفتح التطبيق وتنزيله بأمان؛ التثبيت يحتاج موافقتك."))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .addAction(R.drawable.ic_update_notification, "عرض التحديث", tap)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
            prefs.edit().putLong("last_notified_code", update.code).apply()
        } catch (_: Exception) {
            // Permission/channel may change between the check and notify. Never mark delivery on failure.
        }
    }

    fun clearIfInstalled(context: Context) {
        try {
            if (UpdateRepository.available(context) == null) {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
            }
        } catch (_: Exception) {}
    }
}
