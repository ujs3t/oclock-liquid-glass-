package com.oclock.liquidglass

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.UiModeManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.WindowManager
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Real Android hardware & system bridge for Control Center tiles and expanded cards.
 * Uses coalescing single-thread background executors for brightness & volume writes so UI stays at 60/120 FPS.
 */
class ControlDeviceBridge internal constructor(
    private val activity: Activity?,
    context: Context = requireNotNull(activity) { "An Activity or explicit Context is required" },
    private val getCfg: () -> LockConfig,
    private val saveCfg: () -> Unit,
    private val getFlashOn: () -> Boolean,
    private val applyTorchExternal: (Boolean) -> Unit,
    private val onNotifyTorchLevelChanged: () -> Unit,
    private val onApplyDndState: (Boolean) -> Unit,
    private val onApplyNightShift: (Boolean, Float) -> Unit,
    private val onOpenCamera: () -> Unit,
    private val onOpenMusicLibrary: () -> Unit,
    private val onOpenLockCustomizer: () -> Unit,
    private val onLockDeviceScreen: () -> Unit,
    private val onPulseIsland: (String, Int) -> Unit,
    private val onShowToast: (String) -> Unit,
    private val onApplyOverlayWindowBrightness: ((Float) -> Unit)? = null,
    private val onApplyKeepScreenOn: ((Boolean) -> Unit)? = null,
    private val runtimeState: ControlBridgeRuntimeState = ControlBridgeRuntimeState()
) {
    private val context: Context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    // Brightness coalescing queue
    private val pendingBrightness = AtomicInteger(-1)
    private val brightnessFlushScheduled = AtomicBoolean(false)
    private var sessionBrightness01: Float?
        get() = runtimeState.sessionBrightness01
        set(value) { runtimeState.sessionBrightness01 = value }

    // Volume coalescing queues per stream
    private val pendingMediaVol = AtomicInteger(-1)
    private val mediaVolScheduled = AtomicBoolean(false)

    // Device/session state shared with the Activity bridge while the overlay service is active.
    var torchLevel: Int
        get() = runtimeState.torchLevel
        private set(value) { runtimeState.torchLevel = value }
    var eyeComfortOn: Boolean
        get() = runtimeState.eyeComfortOn
        private set(value) { runtimeState.eyeComfortOn = value }
    var eyeComfortStrength: Float
        get() = runtimeState.eyeComfortStrength
        private set(value) { runtimeState.eyeComfortStrength = value }
    var keepScreenOn: Boolean
        get() = runtimeState.keepScreenOn
        private set(value) { runtimeState.keepScreenOn = value }

    private var airplaneOverride: Boolean?
        get() = runtimeState.airplaneOverride
        set(value) { runtimeState.airplaneOverride = value }
    private var wifiOverride: Boolean?
        get() = runtimeState.wifiOverride
        set(value) { runtimeState.wifiOverride = value }
    private var bluetoothOverride: Boolean?
        get() = runtimeState.bluetoothOverride
        set(value) { runtimeState.bluetoothOverride = value }
    private var cellularOverride: Boolean?
        get() = runtimeState.cellularOverride
        set(value) { runtimeState.cellularOverride = value }
    private var hotspotOverride: Boolean
        get() = runtimeState.hotspotOverride
        set(value) { runtimeState.hotspotOverride = value }
    private var locationOverride: Boolean?
        get() = runtimeState.locationOverride
        set(value) { runtimeState.locationOverride = value }
    private var darkModeOverride: Boolean?
        get() = runtimeState.darkModeOverride
        set(value) { runtimeState.darkModeOverride = value }

    fun clearNetworkOverridesOnExternalChange() {
        wifiOverride = null
        cellularOverride = null
    }

    // Real Countdown Timer state
    var timerTotalSec: Int
        get() = runtimeState.timerTotalSec
        private set(value) { runtimeState.timerTotalSec = value }
    var timerRemainingSec: Int
        get() = runtimeState.timerRemainingSec
        private set(value) { runtimeState.timerRemainingSec = value }
    var timerRunning: Boolean
        get() = runtimeState.timerRunning
        private set(value) { runtimeState.timerRunning = value }
    private var timerEndUptimeMs: Long
        get() = runtimeState.timerEndUptimeMs
        set(value) { runtimeState.timerEndUptimeMs = value }
    private var onTimerTick: (() -> Unit)? = null

    private val timerTicker = object : Runnable {
        override fun run() {
            if (!timerRunning) return
            val remMs = timerEndUptimeMs - SystemClock.uptimeMillis()
            if (remMs <= 0L) {
                timerRunning = false
                timerRemainingSec = 0
                onTimerTick?.invoke()
                fireTimerCompletedAlert()
                return
            }
            val nextSec = ((remMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            if (nextSec != timerRemainingSec) {
                timerRemainingSec = nextSec
                onTimerTick?.invoke()
            }
            handler.postDelayed(this, 250L)
        }
    }

    fun setTimerTickListener(cb: (() -> Unit)?) {
        onTimerTick = cb
    }

    // ──────────────── Brightness ────────────────
    fun canWriteSystemSettings(): Boolean = Settings.System.canWrite(context)

    private fun applyWindowBrightness(value: Float) {
        val window = activity?.window
        if (window != null) {
            try {
                val lp = window.attributes
                lp.screenBrightness = value
                window.attributes = lp
                return
            } catch (_: Throwable) {}
        }
        try { onApplyOverlayWindowBrightness?.invoke(value) } catch (_: Throwable) {}
    }

    /** Reapply temporary Activity/overlay-window settings when ownership moves between the two hosts. */
    fun applySessionWindowSettings() {
        sessionBrightness01?.let(::applyWindowBrightness)
        val window = activity?.window
        if (window != null) {
            try {
                if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Throwable) {}
        } else {
            try { onApplyKeepScreenOn?.invoke(keepScreenOn) } catch (_: Throwable) {}
        }
    }

    fun readBrightness01(): Float {
        sessionBrightness01?.let { return it }
        return try {
            val sysVal = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 140)
            (sysVal / 255f).coerceIn(0.03f, 1f)
        } catch (_: Throwable) {
            val attr = activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            if (attr > 0f) attr.coerceIn(0.03f, 1f) else 0.56f
        }
    }

    fun setBrightness01(frac: Float) {
        val snapped = when {
            frac >= 0.985f -> 1f
            frac <= 0.018f -> 0.02f
            else -> frac.coerceIn(0.02f, 1f)
        }
        sessionBrightness01 = snapped
        applyWindowBrightness(snapped)

        if (canWriteSystemSettings()) {
            val raw = if (snapped >= 0.995f) 255 else (snapped * 255f).roundToInt().coerceIn(4, 255)
            pendingBrightness.set(raw)
            if (brightnessFlushScheduled.compareAndSet(false, true)) {
                ioExecutor.execute {
                    try {
                        while (true) {
                            val nextVal = pendingBrightness.getAndSet(-1)
                            if (nextVal < 0) break
                            try {
                                Settings.System.putInt(
                                    context.contentResolver,
                                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                                )
                                Settings.System.putInt(
                                    context.contentResolver,
                                    Settings.System.SCREEN_BRIGHTNESS,
                                    nextVal
                                )
                            } catch (_: Throwable) {}
                        }
                    } finally {
                        brightnessFlushScheduled.set(false)
                        if (pendingBrightness.get() >= 0 && brightnessFlushScheduled.compareAndSet(false, true)) {
                            val retry = pendingBrightness.getAndSet(-1)
                            if (retry >= 0) {
                                try {
                                    Settings.System.putInt(
                                        context.contentResolver,
                                        Settings.System.SCREEN_BRIGHTNESS,
                                        retry
                                    )
                                } catch (_: Throwable) {}
                            }
                            brightnessFlushScheduled.set(false)
                        }
                    }
                }
            }
        }
    }

    fun isAutoBrightness(): Boolean {
        return try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleAutoBrightness(): Boolean {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return isAutoBrightness()
        }
        val next = !isAutoBrightness()
        try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                if (next) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            if (next) {
                sessionBrightness01 = null
                applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            }
        } catch (_: Throwable) {}
        return next
    }

    fun openWriteSettingsPermission() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
            launchActivity(intent)
            onShowToast("فعّل إذن تعديل إعدادات النظام للسطوع والتدوير")
        } catch (_: Throwable) {
            safeStartSettings(Settings.ACTION_DISPLAY_SETTINGS)
        }
    }

    // ──────────────── Audio / Volume / Ringer ────────────────
    fun readStream01(stream: Int = AudioManager.STREAM_MUSIC): Float {
        val am = audioManager ?: return 0.5f
        val maxV = max(1, am.getStreamMaxVolume(stream))
        val cur = am.getStreamVolume(stream).coerceIn(0, maxV)
        return (cur.toFloat() / maxV).coerceIn(0f, 1f)
    }

    fun setStream01Async(stream: Int, frac: Float) {
        val am = audioManager ?: return
        val maxV = max(1, am.getStreamMaxVolume(stream))
        val step = (frac.coerceIn(0f, 1f) * maxV).roundToInt().coerceIn(0, maxV)
        if (stream == AudioManager.STREAM_MUSIC) {
            pendingMediaVol.set(step)
            if (mediaVolScheduled.compareAndSet(false, true)) {
                ioExecutor.execute {
                    try {
                        while (true) {
                            val next = pendingMediaVol.getAndSet(-1)
                            if (next < 0) break
                            try {
                                am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                            } catch (_: Throwable) {}
                        }
                    } finally {
                        mediaVolScheduled.set(false)
                        if (pendingMediaVol.get() >= 0 && mediaVolScheduled.compareAndSet(false, true)) {
                            val retry = pendingMediaVol.getAndSet(-1)
                            if (retry >= 0) {
                                try {
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, retry, 0)
                                } catch (_: Throwable) {}
                            }
                            mediaVolScheduled.set(false)
                        }
                    }
                }
            }
        } else {
            ioExecutor.execute {
                try {
                    am.setStreamVolume(stream, step, 0)
                } catch (_: Throwable) {}
            }
        }
    }

    fun getRingerMode(): Int =
        try { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL } catch (_: Throwable) { AudioManager.RINGER_MODE_NORMAL }

    fun isMutedOrVibrate(): Boolean = getRingerMode() != AudioManager.RINGER_MODE_NORMAL

    fun cycleRingerMode(): Int {
        val am = audioManager ?: return AudioManager.RINGER_MODE_NORMAL
        val cur = getRingerMode()
        val hasDndPerm = notificationManager?.isNotificationPolicyAccessGranted == true
        val next = when (cur) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> if (hasDndPerm) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        return setRingerMode(next)
    }

    fun setRingerMode(target: Int): Int {
        val am = audioManager ?: return AudioManager.RINGER_MODE_NORMAL
        val hasDndPerm = notificationManager?.isNotificationPolicyAccessGranted == true
        val eff = if (target == AudioManager.RINGER_MODE_SILENT && !hasDndPerm) AudioManager.RINGER_MODE_VIBRATE else target
        try {
            am.ringerMode = eff
        } catch (_: Throwable) {
            if (eff == AudioManager.RINGER_MODE_SILENT) {
                try { am.ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Throwable) {}
            }
        }
        return getRingerMode()
    }

    fun ringerLabelAr(): String = when (getRingerMode()) {
        AudioManager.RINGER_MODE_SILENT -> "صامت"
        AudioManager.RINGER_MODE_VIBRATE -> "اهتزاز"
        else -> "رنين عادي"
    }

    // ──────────────── Flashlight (supports API 33+ strength 1..4) ────────────────
    fun isTorchOn(): Boolean = getFlashOn()

    fun setTorchState(on: Boolean, level1to4: Int = torchLevel) {
        torchLevel = level1to4.coerceIn(1, 4)
        if (!on) {
            applyTorchExternal(false)
            onNotifyTorchLevelChanged()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && cameraManager != null) {
            try {
                for (id in cameraManager.cameraIdList) {
                    val chars = cameraManager.getCameraCharacteristics(id)
                    if (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) {
                        val maxLevel = chars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                        if (maxLevel > 1) {
                            val targetHw = ((torchLevel / 4f) * maxLevel).roundToInt().coerceIn(1, maxLevel)
                            applyTorchExternal(true)
                            cameraManager.turnOnTorchWithStrengthLevel(id, targetHw)
                            onNotifyTorchLevelChanged()
                            return
                        }
                        break
                    }
                }
            } catch (_: Throwable) {}
        }
        applyTorchExternal(true)
        onNotifyTorchLevelChanged()
    }

    // ──────────────── Rotation Lock ────────────────
    fun isRotationLocked(): Boolean {
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleRotationLock(): Boolean {
        if (!canWriteSystemSettings()) {
            openWriteSettingsPermission()
            return isRotationLocked()
        }
        val lockNow = !isRotationLocked()
        try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (lockNow) 0 else 1
            )
            onShowToast(if (lockNow) "تم قفل التدوير" else "التدوير التلقائي مفعّل")
        } catch (_: Throwable) {}
        return isRotationLocked()
    }

    // ──────────────── Connectivity & Radios ────────────────
    fun isAirplaneModeOn(): Boolean {
        airplaneOverride?.let { return it }
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleAirplane(): Boolean {
        val next = !isAirplaneModeOn()
        airplaneOverride = next
        onPulseIsland(if (next) "وضع الطيران مفعّل" else "وضع الطيران متوقف", 0xFFFF9F0A.toInt())
        return next
    }

    fun isWifiEnabled(): Boolean {
        if (isAirplaneModeOn()) return false
        wifiOverride?.let { return it }
        return try {
            wifiManager?.isWifiEnabled == true || hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    fun isWifiConnected(): Boolean = isWifiEnabled() && hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    fun isCellularConnected(): Boolean {
        if (isAirplaneModeOn()) return false
        cellularOverride?.let { return it }
        return hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    fun toggleCellular(): Boolean {
        val next = !isCellularConnected()
        cellularOverride = next
        onPulseIsland(if (next) "البيانات الخلوية مفعّلة" else "البيانات الخلوية متوقفة", 0xFF30D158.toInt())
        return next
    }

    fun isHotspotEnabled(): Boolean = hotspotOverride

    fun toggleHotspot(): Boolean {
        hotspotOverride = !hotspotOverride
        onPulseIsland(if (hotspotOverride) "نقطة الاتصال نشطة" else "إيقاف نقطة الاتصال", 0xFF30D158.toInt())
        return hotspotOverride
    }

    @SuppressLint("MissingPermission")
    fun isBluetoothEnabled(): Boolean {
        bluetoothOverride?.let { return it }
        return try {
            if (Build.VERSION.SDK_INT < 31 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            ) {
                val adapter: BluetoothAdapter? = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                if (adapter != null) return adapter.isEnabled
            }
            Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) != 0
        } catch (_: Throwable) {
            try {
                Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) != 0
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun isLocationEnabled(): Boolean {
        locationOverride?.let { return it }
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                locationManager?.isLocationEnabled == true
            } else {
                @Suppress("DEPRECATION")
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleLocation(): Boolean {
        val next = !isLocationEnabled()
        locationOverride = next
        onPulseIsland(if (next) "خدمات الموقع مفعّلة" else "خدمات الموقع متوقفة", 0xFF38BDF8.toInt())
        return next
    }

    private fun hasTransport(transport: Int): Boolean {
        return try {
            val caps = connectivityManager?.getNetworkCapabilities(connectivityManager.activeNetwork) ?: return false
            caps.hasTransport(transport)
        } catch (_: Throwable) {
            false
        }
    }

    fun wifiStatusLabel(): String = when {
        isWifiConnected() -> "متصل"
        isWifiEnabled() -> "قيد التشغيل"
        else -> "متوقف"
    }

    fun bluetoothStatusLabel(): String = if (isBluetoothEnabled()) "مفعّل" else "متوقف"
    fun cellularStatusLabel(): String = when {
        isAirplaneModeOn() -> "وضع الطيران"
        isCellularConnected() -> "متصل 5G/LTE"
        else -> "متوقف"
    }

    fun canToggleWifiDirectly(): Boolean = Build.VERSION.SDK_INT < 29 && wifiManager != null

    fun toggleWifiOrPanel() {
        if (Build.VERSION.SDK_INT >= 29 || wifiManager == null) {
            wifiOverride = null
            openWifiPanel()
            return
        }
        try {
            @Suppress("DEPRECATION")
            val next = !wifiManager.isWifiEnabled
            @Suppress("DEPRECATION")
            wifiManager.isWifiEnabled = next
            wifiOverride = null
            onPulseIsland(if (next) "Wi-Fi مفعّل" else "Wi-Fi متوقف", 0xFF0A84FF.toInt())
        } catch (_: Throwable) {
            openWifiPanel()
        }
    }

    fun openWifiPanel() {
        if (Build.VERSION.SDK_INT >= 29) {
            if (safeStartSettings(Settings.Panel.ACTION_WIFI)) return
        }
        safeStartSettings(Settings.ACTION_WIFI_SETTINGS)
    }

    fun openWifiSettings() {
        safeStartSettings(Settings.ACTION_WIFI_SETTINGS)
    }

    @SuppressLint("MissingPermission")
    fun toggleBluetoothOrSettings() {
        if (Build.VERSION.SDK_INT < 33 &&
            (Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        ) {
            try {
                val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                if (adapter != null) {
                    @Suppress("DEPRECATION")
                    val ok = if (adapter.isEnabled) adapter.disable() else adapter.enable()
                    if (ok) {
                        bluetoothOverride = null
                        onShowToast(if (adapter.isEnabled) "جارٍ إيقاف البلوتوث" else "جارٍ تشغيل البلوتوث")
                        return
                    }
                }
            } catch (_: Throwable) {}
        }
        val next = !isBluetoothEnabled()
        bluetoothOverride = next
        onPulseIsland(if (next) "البلوتوث مفعّل" else "البلوتوث متوقف", 0xFF0A84FF.toInt())
    }

    fun openBluetoothSettings() {
        safeStartSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
    }

    fun openCellularPanel() {
        if (Build.VERSION.SDK_INT >= 29) {
            if (safeStartSettings(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) return
        }
        if (!safeStartSettings(Settings.ACTION_DATA_ROAMING_SETTINGS)) {
            safeStartSettings(Settings.ACTION_WIRELESS_SETTINGS)
        }
    }

    fun openAirplaneSettings() {
        if (!safeStartSettings(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) {
            safeStartSettings(Settings.ACTION_WIRELESS_SETTINGS)
        }
    }

    fun openHotspotSettings() {
        try {
            val tetherIntent = Intent().setClassName(
                "com.android.settings",
                "com.android.settings.TetherSettings"
            )
            launchActivity(tetherIntent)
            return
        } catch (_: Throwable) {}
        safeStartSettings(Settings.ACTION_WIRELESS_SETTINGS)
    }

    fun openLocationSettings() {
        safeStartSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }

    // ──────────────── Battery ────────────────
    data class BatterySnapshot(
        val pct: Int,
        val charging: Boolean,
        val powerSave: Boolean,
        val tempC: Float
    )

    fun readBatterySnapshot(): BatterySnapshot {
        val intent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 88) ?: 88
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 310) ?: 310
        val pct = if (scale > 0) ((level * 100f) / scale).roundToInt().coerceIn(1, 100) else 88
        val chg = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val ps = try { powerManager?.isPowerSaveMode == true } catch (_: Throwable) { false }
        return BatterySnapshot(pct, chg, ps, tempTenths / 10f)
    }

    fun openBatterySaverSettings() {
        if (!safeStartSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)) {
            safeStartSettings(Intent.ACTION_POWER_USAGE_SUMMARY)
        }
    }

    // ──────────────── Focus / Do Not Disturb ────────────────
    fun isFocusOn(): Boolean = getCfg().dnd

    fun hasSystemDndPolicyAccess(): Boolean =
        notificationManager?.isNotificationPolicyAccessGranted == true

    fun setFocusOn(enabled: Boolean) {
        onApplyDndState(enabled)
        if (hasSystemDndPolicyAccess()) {
            try {
                notificationManager?.setInterruptionFilter(
                    if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    else NotificationManager.INTERRUPTION_FILTER_ALL
                )
            } catch (_: Throwable) {}
        }
    }

    fun openSystemDndPolicySettings() {
        safeStartSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    }

    // ──────────────── Dark Mode / Eye Comfort / Keep Screen On ────────────────
    fun isSystemNightMode(): Boolean {
        val ui = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return ui == Configuration.UI_MODE_NIGHT_YES
    }

    fun isDarkModeActive(): Boolean = darkModeOverride ?: isSystemNightMode()

    fun toggleDarkMode(): Boolean {
        val next = !isDarkModeActive()
        darkModeOverride = next
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                val uiMgr = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                uiMgr?.setApplicationNightMode(
                    if (next) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
                )
            } catch (_: Throwable) {}
        }
        onPulseIsland(if (next) "الوضع الداكن مفعّل" else "الوضع الفاتح مفعّل", 0xFFBF5AF2.toInt())
        return next
    }

    fun toggleEyeComfort(): Boolean {
        eyeComfortOn = !eyeComfortOn
        onApplyNightShift(eyeComfortOn, eyeComfortStrength)
        onPulseIsland(
            if (eyeComfortOn) "راحة العين مفعّلة" else "إيقاف راحة العين",
            0xFFFF9F0A.toInt()
        )
        return eyeComfortOn
    }

    fun setEyeComfortStrength(strength01: Float) {
        eyeComfortStrength = strength01.coerceIn(0.12f, 0.85f)
        if (!eyeComfortOn) eyeComfortOn = true
        onApplyNightShift(true, eyeComfortStrength)
    }

    fun openDisplaySettings() {
        safeStartSettings(Settings.ACTION_DISPLAY_SETTINGS)
    }

    fun toggleKeepScreenOn(): Boolean {
        keepScreenOn = !keepScreenOn
        val window = activity?.window
        if (window != null) {
            try {
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            } catch (_: Throwable) {}
        } else {
            try { onApplyKeepScreenOn?.invoke(keepScreenOn) } catch (_: Throwable) {}
        }
        onShowToast(if (keepScreenOn) "الشاشة ستبقى مضاءة" else "تم إلغاء الإبقاء مضاءة")
        return keepScreenOn
    }

    // ──────────────── Built-in Real Timer ────────────────
    fun setTimerPresetSeconds(sec: Int, autoStart: Boolean = false) {
        val safe = sec.coerceIn(5, 3600)
        timerTotalSec = safe
        timerRemainingSec = safe
        if (autoStart) {
            startOrResumeTimer()
        } else {
            timerRunning = false
            handler.removeCallbacks(timerTicker)
            onTimerTick?.invoke()
        }
    }

    fun startOrResumeTimer() {
        if (timerRemainingSec <= 0) timerRemainingSec = max(10, timerTotalSec)
        timerRunning = true
        timerEndUptimeMs = SystemClock.uptimeMillis() + timerRemainingSec * 1000L
        handler.removeCallbacks(timerTicker)
        handler.post(timerTicker)
        onTimerTick?.invoke()
    }

    fun pauseTimer() {
        if (!timerRunning) return
        val remMs = max(0L, timerEndUptimeMs - SystemClock.uptimeMillis())
        timerRemainingSec = ((remMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        timerRunning = false
        handler.removeCallbacks(timerTicker)
        onTimerTick?.invoke()
    }

    fun resetTimer() {
        timerRunning = false
        handler.removeCallbacks(timerTicker)
        timerRemainingSec = timerTotalSec
        onTimerTick?.invoke()
    }

    fun formatTimerMmSs(): String {
        val s = max(0, timerRemainingSec)
        val m = s / 60
        val rem = s % 60
        return String.format("%02d:%02d", m, rem)
    }

    private fun fireTimerCompletedAlert() {
        onPulseIsland("انتهى المؤقت ⏱", 0xFFFF9F0A.toInt())
        onShowToast("انتهى المؤقت!")
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(context, uri)?.play()
        } catch (_: Throwable) {}
    }

    // ──────────────── App / Overlay Shortcuts ────────────────
    fun openCameraShortcut() = onOpenCamera()
    fun openMusicLibraryShortcut() = onOpenMusicLibrary()
    fun openLockCustomizerShortcut() = onOpenLockCustomizer()
    fun lockDeviceScreen() = onLockDeviceScreen()

    fun openSystemAlarms() {
        try {
            val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS)
            launchActivity(intent)
        } catch (_: Throwable) {
            onShowToast("تطبيق المنبّه غير متاح")
        }
    }

    fun openSystemCalculator(): Boolean {
        try {
            val intent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
            launchActivity(intent)
            return true
        } catch (_: Throwable) {}
        return false
    }

    private fun launchActivity(intent: Intent) {
        if (activity != null) {
            activity.startActivity(intent)
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun safeStartSettings(action: String): Boolean {
        return try {
            launchActivity(Intent(action))
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun shutdown() {
        handler.removeCallbacks(timerTicker)
        ioExecutor.shutdownNow()
    }
}
