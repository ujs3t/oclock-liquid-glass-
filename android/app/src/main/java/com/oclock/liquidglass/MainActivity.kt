package com.oclock.liquidglass

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.media.projection.MediaProjectionManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : androidx.fragment.app.FragmentActivity(), EditorSheetView.EditorCallbacks {

    companion object {
        private const val REQ_WALL = 101
        private const val REQ_SUBJECT = 102
        private const val REQ_AUDIO = 103
        private const val REQ_ART = 104
        private const val REQ_MEDIA_PERM = 202
        const val ACTION_OVERLAY_OPEN_MUSIC_LIBRARY = "com.oclock.liquidglass.action.OPEN_MUSIC_LIBRARY"
        const val ACTION_OVERLAY_OPEN_LOCK_CUSTOMIZER = "com.oclock.liquidglass.action.OPEN_LOCK_CUSTOMIZER"
        const val ACTION_OVERLAY_LOCK_SCREEN = "com.oclock.liquidglass.action.LOCK_SCREEN"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newCachedThreadPool()
    /** Serialize Android system-wallpaper writes so the newest accepted Home choice wins. */
    private val wallpaperSyncExecutor = Executors.newSingleThreadExecutor()

    private lateinit var store: StateStore
    private lateinit var pinVault: PinVault
    private lateinit var homeController: LauncherController
    private lateinit var homeView: LauncherHomeView
    private lateinit var cfg: LockConfig
    private lateinit var perf: PerfMonitor
    private lateinit var glyphRenderer: ClockGlyphRenderer
    private lateinit var adaptive: AdaptiveTheme
    private lateinit var aiDepth: AIDepthManager
    private val backdrop = OverlayRuntimeState.backdrop
    private val homeBackdrop = LiquidGlassShaders.BackdropState()
    private lateinit var homeWallView: ImageView
    private var homeWallRenderToken = 0
    private var wallpaperEditorFromLock = true
    private var pendingWallpaperUri: String? = null
    private var pendingWallpaperPreset: String? = null
    private var wallpaperChoiceToken = 0
    private var wallpaperChoiceSaving = false

    private lateinit var rootFrame: FrameLayout
    private lateinit var phoneShell: FrameLayout
    private lateinit var wallView: ImageView
    private lateinit var clockContainer: FrameLayout
    private lateinit var clockGhostView: ClockGhostView
    private lateinit var clockView: ClockGlassView
    private lateinit var subjectView: ImageView
    private lateinit var depthRevealView: DepthRevealOverlayView
    private lateinit var depthLoadingPill: DepthLoadingPill
    private lateinit var resizeOverlay: ClockResizeOverlayView
    private lateinit var npCard: NowPlayingCardView
    private lateinit var notificationCenter: NotificationCenterView
    private lateinit var bottomRow: FrameLayout
    private lateinit var shLeft: ShortcutCircleButton
    private lateinit var dndPill: DndPillView
    private lateinit var shRight: ShortcutCircleButton
    private lateinit var passcodeOverlay: PasscodeOverlayView
    private lateinit var statusBar: StatusBarView
    private lateinit var homeBar: View
    private lateinit var flashOverlay: FrameLayout
    private lateinit var musicLibraryOverlay: MusicLibraryOverlayView
    private lateinit var editorSheet: EditorSheetView
    private lateinit var harmonyAuraView: WallpaperHarmonyAuraView
    private lateinit var harmonyPillView: WallpaperHarmonyPill
    private lateinit var volumeCapsule: VolumeCapsuleView
    private lateinit var controlCenterOverlay: ControlCenterOverlayView
    private lateinit var notifShadeOverlay: NotificationShadeOverlayView
    private lateinit var overlayPermissionSetupView: OverlayPermissionSetupView
    private lateinit var eyeComfortOverlay: View
    private lateinit var toastView: TextView
    private lateinit var screenCaptureLauncher: ActivityResultLauncher<Intent>

    private lateinit var controlCenterConfig: ControlCenterConfig
    private lateinit var controlBridge: ControlDeviceBridge
    private var controlCenterProgress = 0f
    private var notifShadeProgress = 0f

    private lateinit var media: MediaController
    private lateinit var notifHub: NotificationHub
    private var currentWallBmp: Bitmap? = null
    private var customWallBmp: Bitmap? = null
    private var customSubjectBmp: Bitmap? = null
    private var currentColors: AdaptiveColors? = null
    private var undoSnap: UndoSnapshot? = null

    private var safeTopPx = 0
    private var safeBottomPx = 0
    private var npBaseTranslationY = 0f
    private var clockRestOffset = 0f
    private var notifExpandFrac = 0f
    private var notifCouplingY = 0f
    private var pullY = 0f
    private var pullAnimator: ValueAnimator? = null
    private var isWallOrClockPulling = false
    private var clockHoldPendingRunnable: Runnable? = null
    private var wallHoldPendingRunnable: Runnable? = null
    private var clockEditorStageFrac = 0f
    private var wallEditorStageFrac = 0f
    private var editorStageTargetClock = 0f
    private var editorStageTargetWall = 0f
    private var editorStageVelClock = 0f
    private var editorStageVelWall = 0f
    private var editorStageSpringRunning = false
    private var editorStageLastNs = 0L
    private var springTargetClock = 0f
    private var springTargetClockFit = 1f
    private var springTargetNp = 0f
    private var springTargetNc = 0f
    private var clockFitScale = 1f
    private var passcodeProgress = 0f
    private var isUnlocked = false
    private var unlockedFrac = 0f
    /** Single source of truth for the lock -> home scene; 0 = locked, 1 = home at rest. */
    private var unlockFrame = UnlockMotion.sample(0f)
    private var unlockOriginX = -1f
    private var unlockOriginY = -1f
    /** True while the home cascade is owed; it is played once the spring lands. */
    private var entranceArmed = false
    /** Edge detector so the commit threshold buzzes exactly once per gesture. */
    private var unlockCommitHaptic = false
    private val systemReduceMotion: Boolean
        get() = android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
    private val unlockDriver = UnlockTransitionDriver(
        onFrame = { frame -> applyUnlockFrame(frame) },
        onSettled = { unlocked -> onUnlockSettled(unlocked) },
        reduceMotion = { systemReduceMotion }
    )
    private var blurRenderToken = 0
    private var springVelClock = 0f
    private var springVelClockFit = 0f
    private var springVelNp = 0f
    private var springVelNc = 0f
    private var springRunning = false
    private var hadNotifsInLayout = false
    private var springLastNs = 0L
    private var hasInitialLayout = false
    private var depthFlowGen = 0
    private var isDepthRevealAnimating = false
    private var smartWallToken = 0
    private var smartMorphAnim: ValueAnimator? = null
    private var smartBreathScale = 1f
    private var stageGlideAnim: ValueAnimator? = null
    private var stageCurOffsetY = 0f
    private var stageCurFit = 1f
    private var hasStageSmoothState = false
    private var lastAppliedWallZoom = -1f
    private var lastClockShaderLift = Float.NaN
    private var lastClockShaderZoom = -1f
    private var lastChromeWasVisible = false
    private var lastMusicGlassY = Float.NaN
    private var lastMusicGlassScale = Float.NaN

    private val layoutSpringCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val dt = if (springLastNs == 0L) 0.016f
            else ((frameTimeNanos - springLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            springLastNs = frameTimeNanos

            val omega = 13.5f
            val zeta = 0.86f
            val stiffness = omega * omega
            val damping = 2f * zeta * omega

            val fC = (springTargetClock - clockRestOffset) * stiffness - springVelClock * damping
            springVelClock += fC * dt
            clockRestOffset += springVelClock * dt

            val fF = (springTargetClockFit - clockFitScale) * stiffness - springVelClockFit * damping
            springVelClockFit += fF * dt
            clockFitScale = (clockFitScale + springVelClockFit * dt).coerceIn(0.35f, 1.05f)

            val fN = (springTargetNp - npBaseTranslationY) * stiffness - springVelNp * damping
            springVelNp += fN * dt
            npBaseTranslationY += springVelNp * dt

            val curNc = if (::notificationCenter.isInitialized) notificationCenter.restingOffsetPx else 0f
            val nextNc = if (hadNotifsInLayout) {
                val fM = (springTargetNc - curNc) * stiffness - springVelNc * damping
                springVelNc += fM * dt
                max(0f, curNc + springVelNc * dt)
            } else {
                springVelNc = 0f
                curNc
            }
            if (hadNotifsInLayout && ::notificationCenter.isInitialized) {
                notificationCenter.setAnimatedRestingOffset(nextNc)
            }

            applyDepthAndLayerTransforms()
            if (::resizeOverlay.isInitialized && resizeOverlay.isOpen) resizeOverlay.layoutAroundClock()

            val ncSettled = !hadNotifsInLayout || (abs(springTargetNc - nextNc) < 0.35f && abs(springVelNc) < 2f)
            val settled = abs(springTargetClock - clockRestOffset) < 0.35f && abs(springVelClock) < 2f &&
                    abs(springTargetClockFit - clockFitScale) < 0.003f && abs(springVelClockFit) < 0.02f &&
                    abs(springTargetNp - npBaseTranslationY) < 0.35f && abs(springVelNp) < 2f &&
                    ncSettled

            if (settled) {
                clockRestOffset = springTargetClock
                clockFitScale = springTargetClockFit
                npBaseTranslationY = springTargetNp
                if (hadNotifsInLayout && ::notificationCenter.isInitialized) {
                    notificationCenter.setAnimatedRestingOffset(springTargetNc)
                }
                springVelClock = 0f
                springVelClockFit = 0f
                springVelNp = 0f
                springVelNc = 0f
                springRunning = false
                springLastNs = 0L
                applyDepthAndLayerTransforms()
                if (::resizeOverlay.isInitialized && resizeOverlay.isOpen) resizeOverlay.layoutAroundClock()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }
    private var flashOn: Boolean
        get() = OverlayRuntimeState.flashOn
        set(value) { OverlayRuntimeState.flashOn = value }
    private var flashBurstTimer: Runnable? = null
    private var toastTimer: Runnable? = null
    private var geometryDebounce: Runnable? = null
    private var geometryLiveActive = false
    private var minuteTickRunnable: Runnable? = null

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateDateLabel()
            scheduleClockRender(force = false)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (level >= 0 && scale > 0) {
                val pct = ((level * 100f) / scale).roundToInt().coerceIn(1, 100)
                val chg = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                if (::statusBar.isInitialized) statusBar.updateBattery(pct, chg)
                if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
                    controlCenterOverlay.refreshTileStates()
                }
            }
        }
    }

    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updatePowerSaveStatus()
            if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
                controlCenterOverlay.refreshTileStates()
            }
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || !::volumeCapsule.isInitialized) return
            val stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (stream != AudioManager.STREAM_MUSIC) return
            val ccOpen = ::controlCenterOverlay.isInitialized && (controlCenterOverlay.isOpen || controlCenterOverlay.progress > 0.04f)
            if (ccOpen) {
                controlCenterOverlay.refreshTileStates()
                return
            }
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val cur = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", am.getStreamVolume(AudioManager.STREAM_MUSIC))
            val maxV = max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            volumeCapsule.onExternalVolumeChanged(cur, maxV)
        }
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var appUpdates: AppUpdateManager
    private var openUpdateFromNotification = false
    private var updatePermissionRequest: Runnable? = null
    private lateinit var updateBanner: UpdateGlassBanner
    private lateinit var iosNotifBanner: IosNotificationBannerView

    override fun onUpdateNotificationSettings() {
        AppUpdateNotifications.requestPermissionIfNeeded(this, userRequested = true)
    }

    private fun consumeUpdateNotificationIntent() {
        if (!openUpdateFromNotification || !::appUpdates.isInitialized) return
        openUpdateFromNotification = false
        updateBanner.resetDismissal()
        appUpdates.check(manual = true)
    }

    private fun consumeOverlayActivityAction(action: String?) {
        when (action) {
            ACTION_OVERLAY_OPEN_MUSIC_LIBRARY -> {
                if (::musicLibraryOverlay.isInitialized && !musicLibraryOverlay.isOpen) musicLibraryOverlay.open()
            }
            ACTION_OVERLAY_OPEN_LOCK_CUSTOMIZER -> {
                if (::editorSheet.isInitialized) openWallpaperCustomizer()
            }
            ACTION_OVERLAY_LOCK_SCREEN -> {
                if (::cfg.isInitialized && isUnlocked) setUnlocked(false)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (::homeView.isInitialized && isUnlocked) {
                if (::controlCenterOverlay.isInitialized) controlCenterOverlay.closeImmediate()
                if (::notifShadeOverlay.isInitialized) notifShadeOverlay.closeImmediate()
                if (musicLibraryOverlay.isOpen) musicLibraryOverlay.close()
                if (resizeOverlay.isOpen) resizeOverlay.close()
                if (editorSheet.isOpen) editorSheet.close()
                if (passcodeOverlay.isOpen) passcodeOverlay.closeAnimated()
                homeView.resetHome(); applyDepthAndLayerTransforms()
            }
        }
        if (intent.action == AppUpdateNotifications.ACTION_SHOW_UPDATE) {
            openUpdateFromNotification = true
            intent.action = null
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) consumeUpdateNotificationIntent()
        }
        val overlayAction = intent.action
        if (overlayAction == ACTION_OVERLAY_OPEN_MUSIC_LIBRARY ||
            overlayAction == ACTION_OVERLAY_OPEN_LOCK_CUSTOMIZER ||
            overlayAction == ACTION_OVERLAY_LOCK_SCREEN
        ) {
            intent.action = null
            if (::phoneShell.isInitialized) {
                phoneShell.post { if (!isDestroyed) consumeOverlayActivityAction(overlayAction) }
            }
        }
    }

    private fun requestScreenCapturePermission() {
        if (ScreenCaptureService.isRunning) return
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager ?: run {
            showToast("هذا الجهاز لا يدعم التقاط الشاشة المطلوب للانكسار الحي.")
            return
        }
        try {
            screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
        } catch (_: Throwable) {
            showToast("تعذّر فتح موافقة Android لالتقاط الشاشة.")
        }
    }

    override fun onCheckForAppUpdate() {
        if (::updateBanner.isInitialized) updateBanner.resetDismissal()
        if (::appUpdates.isInitialized) appUpdates.check()
    }

    override fun onClearAppCache() {
        if (::appUpdates.isInitialized) appUpdates.clearCachedUpdate()
        if (::updateBanner.isInitialized) updateBanner.resetDismissal()
        haptic("tick")
        val needWall = ::cfg.isInitialized && cfg.hasCustomWall
        val needSubj = ::cfg.isInitialized && cfg.hasCustomSubject
        val wallId = if (::cfg.isInitialized) cfg.wall else "angel"
        bgExecutor.execute {
            val freed = AppCacheManager.clearAll(
                context = this,
                includeUpdateApk = true,
                includePerfReports = false,
                includeCustomWallRam = true
            )
            val cw = if (needWall) store.loadCustomWall() else null
            val cs = if (needSubj) store.loadCustomSubject() else null
            WallpaperEngine.getWallpaper(wallId, cw)
            mainHandler.post {
                if (isDestroyed) return@post
                if (cw != null) customWallBmp = cw
                if (cs != null) customSubjectBmp = cs
                if (::clockView.isInitialized) clockView.resetCommittedBootKey()
                if (::cfg.isInitialized) applyWallpaperAndTheme(reRenderClock = true)
                if (::homeView.isInitialized) homeView.clearHomeCachesAndRebuild()
                val freedLabel = if (freed >= 1024L) " (${AppCacheManager.formatBytesArabic(freed)})" else ""
                showToast("تم مسح الكاش$freedLabel وإعادة التحميل ✓")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val bootStartNs = SystemClock.elapsedRealtimeNanos()
        super.onCreate(savedInstanceState)
        screenCaptureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                runCatching { ScreenCaptureService.start(this, result.resultCode, data) }
                    .onFailure { showToast("تعذّر بدء التقاط الشاشة؛ راجع إصدار Android أو أعد المحاولة.") }
            }
            if (::overlayPermissionSetupView.isInitialized) {
                overlayPermissionSetupView.refreshPermissions()
                mainHandler.postDelayed({
                    if (!isDestroyed && ::overlayPermissionSetupView.isInitialized) overlayPermissionSetupView.refreshPermissions()
                }, 700L)
            }
        }
        // Automatically purge stale regenerable caches once after any version upgrade
        // (preserves wallpaper, layout, widgets, clock settings, PIN, and perf reports).
        AppCacheManager.purgeOnVersionUpgrade(this)
        volumeControlStream = AudioManager.STREAM_MUSIC

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersiveMode()

        wallpaperEditorFromLock = savedInstanceState?.getBoolean("wallpaper_editor_from_lock", true) ?: true
        pendingWallpaperUri = savedInstanceState?.getString("pending_wallpaper_uri")
        pendingWallpaperPreset = savedInstanceState?.getString("pending_wallpaper_preset")
        store = StateStore(this)
        cfg = OverlayRuntimeState.lockConfig(store)
        pinVault = PinVault(this)
        // v1.9.101: move any 1.9.100 cleartext code into the salted digest, then
        // rewrite the config so the retired key disappears from disk. Idempotent.
        if (pinVault.migrateLegacyIfNeeded(store.rawConfigJson())) store.save(cfg)
        controlCenterConfig = OverlayRuntimeState.controlCenterConfig(store)

        perf = PerfMonitor.shared(this)
        glyphRenderer = ClockGlyphRenderer(this)
        adaptive = AdaptiveTheme()
        aiDepth = AIDepthManager(this)
        notifHub = NotificationHubPool.acquire(this, this)
        controlBridge = ControlDeviceBridge(
            activity = this,
            getCfg = { cfg },
            saveCfg = { store.save(cfg) },
            getFlashOn = { flashOn },
            applyTorchExternal = { on -> setFlashlight(on) },
            onNotifyTorchLevelChanged = {
                if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
                    controlCenterOverlay.refreshTileStates()
                }
            },
            onApplyDndState = { on ->
                cfg.dnd = on
                store.save(cfg)
                applyToggles()
            },
            onApplyNightShift = { on, strength ->
                updateEyeComfortOverlay(on, strength)
            },
            onOpenCamera = { openPhoneCameraApp() },
            onOpenMusicLibrary = {
                if (!editorSheet.isOpen) musicLibraryOverlay.open()
            },
            onOpenLockCustomizer = { openWallpaperCustomizer() },
            onLockDeviceScreen = { setUnlocked(false) },
            onPulseIsland = { _, _ -> },
            onShowToast = { msg -> showToast(msg) },
            runtimeState = OverlayRuntimeState.controlBridgeState
        )

        media = MediaControllerPool.acquire(this, this) { track, art, playing, pos, dur ->
            if (::npCard.isInitialized) {
                npCard.setTrack(track, art)
                npCard.setPlaying(playing)
                npCard.updateTime(pos, dur)
            }
            if (::musicLibraryOverlay.isInitialized && musicLibraryOverlay.isOpen) {
                musicLibraryOverlay.syncPlaybackState()
            }
            if (::controlCenterOverlay.isInitialized) {
                controlCenterOverlay.syncMediaState(track, art, playing, pos, dur)
            }
            if (::homeView.isInitialized) homeView.refreshMedia()
        }
        media.setLibraryListener(this) { tracks ->
            if (::musicLibraryOverlay.isInitialized && musicLibraryOverlay.isOpen) {
                musicLibraryOverlay.syncTracks(tracks)
            }
        }

        buildUi()
        overlayPermissionSetupView = OverlayPermissionSetupView(
            this,
            onServiceStateChanged = { syncLauncherStatusBarVisibility(ViewCompat.getRootWindowInsets(rootFrame)) },
            onRequestScreenCapture = { requestScreenCapturePermission() }
        )
        phoneShell.addView(
            overlayPermissionSetupView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        homeView.onOpenOverlayPermissionSetup = { overlayPermissionSetupView.show() }
        setContentView(rootFrame)
        if (intent?.action == AppUpdateNotifications.ACTION_SHOW_UPDATE) {
            openUpdateFromNotification = true
            intent.action = null
        }

        notifHub.setListener(this, object : NotificationHub.Listener {
            override fun onNotificationsUpdated(items: List<LockNotification>, added: LockNotification?, removedId: String?) {
                if (::notifShadeOverlay.isInitialized) {
                    notifShadeOverlay.setNotifications(items, added, removedId)
                }
                if (!::notificationCenter.isInitialized) return
                val appearingFromEmpty = cfg.notifications && items.isNotEmpty() && !hadNotifsInLayout
                if (appearingFromEmpty) {
                    updateMusicAndNotificationsLayout(animated = true)
                    notificationCenter.setNotifications(items, added, removedId)
                } else {
                    notificationCenter.setNotifications(items, added, removedId)
                    updateMusicAndNotificationsLayout(animated = true)
                }
                if (added != null) {
                    if (added.isSystem && isUnlocked) {
                        // Best-effort: collapse system heads-up so launcher notification stays on top.
                        collapseSystemPanels()
                        applyImmersiveMode()
                        mainHandler.postDelayed({
                            if (!isDestroyed && isUnlocked) {
                                collapseSystemPanels()
                                applyImmersiveMode()
                            }
                        }, 250L)
                    }
                    val icon = notifHub.getAppIcon(added.packageName, (18f * resources.displayMetrics.density).roundToInt())
                    if (::iosNotifBanner.isInitialized && isUnlocked &&
                        (!::notifShadeOverlay.isInitialized || !notifShadeOverlay.isOpen) &&
                        IosNotificationBannerPolicy.isEnabled(this@MainActivity)) {
                        val allowInApp = !added.isSystem || IosNotificationBannerPolicy.shouldPresent(
                            enabled = true,
                            item = added,
                            selfPackage = packageName,
                            muted = notifHub.isAppMuted(added.packageName),
                            isOngoing = !added.isDismissible,
                            importance = android.app.NotificationManager.IMPORTANCE_DEFAULT,
                            nowMs = System.currentTimeMillis(),
                            listenerConnectedAtMs = OClockNotificationListenerService.connectedAtMs
                        )
                        if (allowInApp) {
                            val bannerIcon = notifHub.getAppIcon(
                                added.packageName,
                                (40f * resources.displayMetrics.density).roundToInt()
                            )
                            iosNotifBanner.show(added, bannerIcon)
                        }
                    }
                    // Keep music card stable when notifications arrive (no bounce/scale reaction).
                }
                if (removedId != null && ::iosNotifBanner.isInitialized) {
                    iosNotifBanner.dismissIfMatches(removedId, animated = true)
                }
            }
        })
        val initialItems = notifHub.getItems()
        notificationCenter.setNotifications(initialItems, null, null)
        if (::notifShadeOverlay.isInitialized) {
            notifShadeOverlay.setNotifications(initialItems, null, null)
        }

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { handleBackNavigation() }
        })

        media.emit()
        if (media.hasAudioPermission()) {
            media.scanDeviceMusic()
        }

        registerReceivers()

        perf.setConfigProvider { cfg }
        val dispHz = runCatching {
            if (Build.VERSION.SDK_INT >= 30) display?.refreshRate
            else @Suppress("DEPRECATION") windowManager.defaultDisplay?.refreshRate
        }.getOrNull() ?: 60f
        perf.updateRefreshRate(dispHz)
        perf.setListener { snap ->
            val needEditor = editorSheet.isOpen
            val needHome = ::homeView.isInitialized && (perf.isRecordingSession || homeView.isPerfSheetOpen)
            if (needEditor || needHome) {
                mainHandler.post {
                    if (editorSheet.isOpen) editorSheet.updatePerfUi(snap)
                    if (::homeView.isInitialized) homeView.updatePerfUi(snap)
                }
            }
        }
        perf.start()

        val initCols = adaptive.samplePresetDefaults(cfg)
        applyThemeColors(initCols)
        applyToggles()
        wallView.background = WallpaperEngine.makePlaceholderDrawable(cfg.wall)
        updateDateLabel()
        layoutScreenPositions()

        // Start clock artifact lookup/Stage-1 render immediately before first measure/layout pass
        scheduleClockRender(force = false)

        val cachedPreset = if (!cfg.hasCustomWall && cfg.wall != "custom") WallpaperEngine.peekPreset(cfg.wall) else null
        val cachedCustomWall = if (cfg.hasCustomWall) store.peekCachedCustomWall() else null
        val cachedCustomSubj = if (cfg.hasCustomSubject) store.peekCachedCustomSubject() else null
        val hasSyncWall = if (cfg.hasCustomWall) cachedCustomWall != null else cachedPreset != null
        val hasSyncSubj = !cfg.hasCustomSubject || cachedCustomSubj != null
        val isFirstLaunch = !store.hasSavedConfig()
        if (hasSyncWall && hasSyncSubj) {
            if (cachedCustomWall != null) customWallBmp = cachedCustomWall
            if (cachedCustomSubj != null) customSubjectBmp = cachedCustomSubj
            applyWallpaperAndTheme(reRenderClock = false)
            if (isFirstLaunch && (cfg.smartWallTheme || cfg.clockGlassPreset)) {
                currentWallBmp?.let { bmp ->
                    runSmartWallpaperHarmony(bmp, animated = false, playEffect = false)
                }
            }
        } else {
            // Seed BackdropState with an instant tiny gradient placeholder so wallShader
            // is never null on frame 0 while custom wallpaper/subject decodes off-thread.
            if (cachedCustomWall != null) customWallBmp = cachedCustomWall
            if (cachedCustomSubj != null) customSubjectBmp = cachedCustomSubj
            val seedW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
            val seedH = max(1, phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
            val seedWall = cachedCustomWall ?: cachedPreset ?: WallpaperEngine.makeInstantBackdropPlaceholder(cfg.wall)
            backdrop.updateWallAndSubject(seedWall, cachedCustomSubj, cfg.depth && cachedCustomSubj != null, seedW, seedH, 1f)
            backdrop.updateBlurredBackdrop(seedWall, seedW, seedH, 1f)
            homeBackdrop.updateWallAndSubject(seedWall, null, false, seedW, seedH, 1f)
            homeBackdrop.updateBlurredBackdrop(seedWall, seedW, seedH, 1f)
            applyHomeWallpaper()

            val needWall = cfg.hasCustomWall && cachedCustomWall == null
            val needSubj = cfg.hasCustomSubject && cachedCustomSubj == null
            val wallId = cfg.wall
            bgExecutor.execute {
                val cw = if (needWall) store.loadCustomWall() else cachedCustomWall
                val cs = if (needSubj) store.loadCustomSubject() else cachedCustomSubj
                WallpaperEngine.getWallpaper(wallId, cw)
                mainHandler.post {
                    if (isDestroyed) return@post
                    if (cw != null) customWallBmp = cw
                    if (cs != null) customSubjectBmp = cs
                    applyWallpaperAndTheme(reRenderClock = false)
                    if (isFirstLaunch && (cfg.smartWallTheme || cfg.clockGlassPreset)) {
                        currentWallBmp?.let { bmp ->
                            runSmartWallpaperHarmony(bmp, animated = false, playEffect = false)
                        }
                    }
                }
            }
        }

        if (pendingWallpaperUri != null || pendingWallpaperPreset != null) {
            phoneShell.post {
                if (!isDestroyed) {
                    editorSheet.setLockDepthControlsVisible(wallpaperEditorFromLock)
                    media.setSheetOpen(true)
                    editorSheet.open(EditorSheetView.Mode.WALLPAPER)
                    showPendingWallpaperChoice()
                }
            }
        }
        phoneShell.post {
            updateDateLabel()
            layoutScreenPositions()
            perf.recordWork("boot", (SystemClock.elapsedRealtimeNanos() - bootStartNs) / 1_000_000.0)
        }
        mainHandler.postDelayed({
            if (!isDestroyed) editorSheet.ensureBodiesBuilt()
        }, 280L)
        mainHandler.postDelayed({
            if (!isDestroyed && ::homeView.isInitialized) {
                homeView.prepareUnlockReveal()
                homeView.prewarmSpritesIdle()
            }
        }, 460L)
        val initialOverlayAction = intent?.action
        if (initialOverlayAction == ACTION_OVERLAY_OPEN_MUSIC_LIBRARY ||
            initialOverlayAction == ACTION_OVERLAY_OPEN_LOCK_CUSTOMIZER ||
            initialOverlayAction == ACTION_OVERLAY_LOCK_SCREEN
        ) {
            intent.action = null
            phoneShell.post { if (!isDestroyed) consumeOverlayActivityAction(initialOverlayAction) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("wallpaper_editor_from_lock", wallpaperEditorFromLock)
        outState.putString("pending_wallpaper_uri", pendingWallpaperUri)
        outState.putString("pending_wallpaper_preset", pendingWallpaperPreset)
        super.onSaveInstanceState(outState)
    }

    private fun buildUi() {
        val dens = resources.displayMetrics.density

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
        }

        phoneShell = UnlockSwipeShell(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        rootFrame.addView(phoneShell)

        // 1. Wallpaper Layer (z = 0)
        wallView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(wallView)

        // 2. Clock Layer (z = 2)
        clockContainer = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }
        clockGhostView = ClockGhostView(this, backdrop).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        clockView = ClockGlassView(this, glyphRenderer, backdrop, perf).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        clockView.attachGhostView(clockGhostView)
        clockView.addOnLayoutChangeListener { _, _, top, _, bottom, _, oTop, _, oBottom ->
            if ((bottom - top) != (oBottom - oTop)) {
                clockView.post {
                    updateMusicAndNotificationsLayout(animated = hasInitialLayout)
                }
            }
            if (resizeOverlay.isOpen) {
                resizeOverlay.post { if (resizeOverlay.isOpen) resizeOverlay.layoutAroundClock() }
            }
        }
        clockView.setOnArtifactCommitted { _, isFontSwitch ->
            if (::resizeOverlay.isInitialized) resizeOverlay.reapplyDragPreview()
            if (geometryLiveActive) {
                val (w, h) = computeClockLimitsDp()
                clockView.previewGeometry(cfg, w, h)
            }
            if (resizeOverlay.isOpen) {
                resizeOverlay.post { resizeOverlay.layoutAroundClock() }
            }
            applyClockAlignment()
            if (clockEditorStageFrac > 0.01f && isFontSwitch && hasStageSmoothState) {
                glideEditorStageToLatest()
            } else {
                stageGlideAnim?.cancel()
                if (clockEditorStageFrac > 0.01f) applyDepthAndLayerTransforms()
            }
            updateMusicAndNotificationsLayout(animated = hasInitialLayout)
            refreshAllGlass()
        }
        clockView.setOnArtifactRecoveryNeeded {
            if (!isDestroyed && ::cfg.isInitialized) {
                ensureLockClockHealthy(forceRender = true)
            }
        }
        attachClockLongPressAndPull(clockView)
        clockContainer.addView(clockGhostView)
        clockContainer.addView(clockView)
        phoneShell.addView(clockContainer)

        // 3. Foreground Depth Subject Cutout (z = 3: above clock, below cards)
        subjectView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(subjectView)

        // 3b. iOS Depth Separation Halo & Shimmer Overlay (z = 3.5: directly over clock & cutout)
        depthRevealView = DepthRevealOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(depthRevealView)

        // 3c. Smart Wallpaper Color Harmony Prism Wave (sweeps over clock when auto-styled)
        harmonyAuraView = WallpaperHarmonyAuraView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(harmonyAuraView)

        // 4. Resize Frame Overlay (z = 4)
        resizeOverlay = ClockResizeOverlayView(
            this,
            clockView,
            getLimits = { computeClockLimitsDp() },
            onConfigChanged = { syncUi ->
                if (syncUi && editorSheet.isOpen) editorSheet.syncFromConfig()
                updateMusicAndNotificationsLayout(animated = true)
            },
            onCommit = {
                store.save(cfg)
                updateMusicAndNotificationsLayout(animated = true)
                scheduleClockRender(force = true)
            },
            onReset = {
                cfg.size = 208f
                cfg.sx = 1.0f
                cfg.sy = 1.68f
                cfg.clockY = 0f
                store.save(cfg)
                layoutScreenPositions(animatedLayout = true)
                scheduleClockRender(force = true)
                if (editorSheet.isOpen) editorSheet.syncFromConfig()
            },
            onUndo = {
                undoSnap?.let { s ->
                    cfg.size = s.size
                    cfg.sx = s.sx
                    cfg.sy = s.sy
                    store.save(cfg)
                    updateMusicAndNotificationsLayout(animated = true)
                    scheduleClockRender(force = true)
                    if (editorSheet.isOpen) editorSheet.syncFromConfig()
                }
            },
            onClockTap = { openClockCustomizerFromResize() },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(200, 200, Gravity.TOP or Gravity.LEFT)
        }
        phoneShell.addView(resizeOverlay)

        // 5. Now Playing Glass Card (z = 4)
        npCard = NowPlayingCardView(
            this, backdrop, perf,
            onPrev = {
                haptic("pop")
                media.prev()
                if (::notificationCenter.isInitialized) notificationCenter.nudgeFromMusic()
            },
            onPlayToggle = {
                haptic("pop")
                media.togglePlay()
                if (::notificationCenter.isInitialized) notificationCenter.nudgeFromMusic()
            },
            onNext = {
                haptic("pop")
                media.next()
                if (::notificationCenter.isInitialized) notificationCenter.nudgeFromMusic()
            },
            onScrub = { ratio -> media.seekRatio(ratio) },
            onFavorite = {
                haptic("pop")
                showToast("مفضلة ✓")
            },
            onAirPlay = {
                haptic("pop")
                showToast("مكبر الصوت: الهاتف")
            }
        ).apply {
            onLongPress = {
                if (!editorSheet.isOpen) {
                    if (resizeOverlay.isOpen) resizeOverlay.close()
                    haptic("heavy")
                    musicLibraryOverlay.open()
                }
            }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                leftMargin = (14f * dens).roundToInt()
                rightMargin = (14f * dens).roundToInt()
            }
        }
        phoneShell.addView(npCard)

        // 5b. Liquid Glass Notification Center (z = 4)
        notificationCenter = NotificationCenterView(
            this,
            notifHub,
            backdrop,
            perf,
            getRootShell = { phoneShell },
            onDismissNotification = { item ->
                notifHub.dismiss(item.id)
            },
            onClearAll = {
                notifHub.clearAll()
            },
            onCardTapped = { item ->
                if (!notifHub.openNotification(item)) {
                }
            },
            onRequestAccess = {
                notifHub.openNotificationSettings()
                showToast("فعّل إشعارات OClock زجاج من القائمة")
            },
            onScrollExpandChanged = { frac ->
                val preserveMusicPosition = frac <= 0.001f && notifExpandFrac > 0.001f && notifHub.getItems().isEmpty()
                val previousMusicY = npCard.translationY
                notifExpandFrac = frac.coerceIn(0f, 1f)
                if (notifExpandFrac > 0.02f && ::resizeOverlay.isInitialized && resizeOverlay.isOpen) {
                    resizeOverlay.close()
                }
                applyDepthAndLayerTransforms()
                if (preserveMusicPosition) {
                    // Rebase before the normal layout spring: collapsing an empty expanded
                    // stack must not teleport the player through the departing clear button.
                    npBaseTranslationY += previousMusicY - npCard.translationY
                    applyDepthAndLayerTransforms()
                }
                if (cfg.music) {
                    val interactive = notifExpandFrac < 0.50f
                    npCard.isClickable = interactive
                    npCard.isFocusable = interactive
                }
            },
            onDragMusicCoupling = { dyPx ->
                notifCouplingY = dyPx
                if (abs(dyPx) > 3f * dens && ::resizeOverlay.isInitialized && resizeOverlay.isOpen) {
                    resizeOverlay.close()
                }
                applyDepthAndLayerTransforms()
            },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            onDisplayedCountChanged = {
                updateMusicAndNotificationsLayout(animated = true)
            }
            onLongPressCard = { item, origin ->
                if (::notifShadeOverlay.isInitialized) {
                    notifShadeOverlay.openExpandedStandalone(item, origin)
                }
            }
        }
        phoneShell.addView(notificationCenter)

        // 7. Bottom Shortcuts + DND Pill (z = 5)
        bottomRow = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            isMotionEventSplittingEnabled = false
            setPadding((24f * dens).roundToInt(), 0, (24f * dens).roundToInt(), 0)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (54f * dens).roundToInt(), Gravity.BOTTOM)
        }
        val btnSz = (52f * dens).roundToInt()
        shLeft = ShortcutCircleButton(
            this, "flash", backdrop, perf,
            onTapAction = { setFlashlight(!flashOn) },
            onHoldAction = { setFlashlight(!flashOn) },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(btnSz, btnSz, Gravity.START or Gravity.CENTER_VERTICAL)
        }

        dndPill = DndPillView(this, backdrop, perf).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, (34f * dens).roundToInt(), Gravity.CENTER)
            visibility = if (cfg.dnd) View.VISIBLE else View.GONE
            setOnClickListener {
                cfg.dnd = false
                store.save(cfg)
                applyToggles()
                haptic("tick")
            }
        }

        shRight = ShortcutCircleButton(
            this, "cam", backdrop, perf,
            onTapAction = { openPhoneCameraApp() },
            onHoldAction = { openPhoneCameraApp() },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(btnSz, btnSz, Gravity.END or Gravity.CENTER_VERTICAL)
        }
        bottomRow.addView(shLeft)
        bottomRow.addView(dndPill)
        bottomRow.addView(shRight)
        phoneShell.addView(bottomRow)

        // Crossfade only the independently selected wallpaper; the lock layer and depth
        // remain untouched underneath. It stays below the launcher and system overlays.
        homeWallView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        phoneShell.addView(homeWallView)

        // Real Android home workspace, behind the PIN overlay and system-style chrome.
        homeController = LauncherController(this) { showToast(it) }
        homeView = LauncherHomeView(this, homeController, homeBackdrop, perf, phoneShell,
            customize = { openWallpaperCustomizer() },
            lock = { setUnlocked(false) },
            music = { val track = media.currentTrack(); (if (track.contentUri != null) track.title else "اختر موسيقى من جهازك") to (track.contentUri != null && media.isPlaying()) },
            toggleMusic = {
                if (media.currentTrack().contentUri == null) musicLibraryOverlay.open() else media.togglePlay()
                homeView.refreshGlass()
            }, notify = { showToast(it) },
            previewBanner = { showSampleIosBanner() }).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            onClearAppCache = { this@MainActivity.onClearAppCache() }
            onCheckForAppUpdate = { this@MainActivity.onCheckForAppUpdate() }
        }
        phoneShell.addView(homeView)

        // 7c. iOS 26 Liquid Glass Passcode Overlay (below status bar)
        passcodeOverlay = PasscodeOverlayView(
            context = this,
            backdrop = backdrop,
            perf = perf,
            getRootShell = { phoneShell },
            verifyPin = { code -> pinVault.verify(code) },
            pinLength = { pinVault.pinLength() },
            hasPin = { pinVault.hasPin() },
            onWrongEntry = { onWrongPasscode() },
            onUnlocked = {
                // Sequence the close with the reveal: home starts becoming visible
                // immediately (via setUnlocked), while the PIN overlay keeps
                // owning passcodeProgress until its 520ms exit finishes. Resetting
                // progress here would pop the lock chrome back for one frame.
                saveAttempts(0, 0L)
                passcodeProgress = 1f
                homeView.prepareUnlockReveal()
                setUnlocked(true)
                // v1.9.100: the reported "frozen wallpaper" screen — the home must end up active,
                // interactive and at rest even if a frame was dropped while the keyboard was open.
                if (::homeView.isInitialized) homeView.setActive(true)
                mainHandler.postDelayed({
                    if (isUnlocked && ::homeView.isInitialized) {
                        homeView.setActive(true)
                        unlockDriver.snapTo(1f)
                    }
                }, 620L)
            },
            onNewPinSaved = { newPin ->
                // The KDF runs off the UI thread so saving cannot stall the close animation.
                pinVault.setPinAsync(newPin) {
                    cfg.passcodeEnabled = true
                    store.save(cfg)
                    if (editorSheet.isOpen) editorSheet.syncFromConfig()
                    showToast("تم تحديث رمز PIN ✓")
                }
            },
            onProgressChanged = { p ->
                passcodeProgress = p
                applyDepthAndLayerTransforms()
            },
            onClosed = {
                // The verified PIN exit has finished: hand the last bit of home
                // alpha over without the lock chrome ever reappearing.
                passcodeProgress = 0f
                applyDepthAndLayerTransforms()
            },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        phoneShell.addView(passcodeOverlay)

        statusBar = StatusBarView(this).apply {
            setForceWhiteInk(true)
            // Match Android's compact status-bar band; the parent can begin below the native
            // inset on OEM builds, so positionLauncherStatusBarAtScreenTop() corrects it in screen space.
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (24f * dens).roundToInt(), Gravity.TOP)
            setOnControlCenterTrigger { openControlCenter() }
            setOnNotificationShadeTrigger { openNotificationShade() }
            setOnNetworkTrigger { openControlCenter() }
            setOnBatteryTrigger { openControlCenter() }
        }
        phoneShell.addView(statusBar)
        phoneShell.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionLauncherStatusBarAtScreenTop() }

        homeBar = View(this).apply {
            layoutParams = FrameLayout.LayoutParams((134f * dens).roundToInt(), (5f * dens).roundToInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 99f
            }
            alpha = 0.65f
        }
        phoneShell.addView(homeBar)


        // 9. Fullscreen Flashlight Overlay (z = 8)
        flashOverlay = object : FrameLayout(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val r = max(width, height).toFloat()
                p.shader = RadialGradient(
                    width * 0.5f, height * 0.82f, r,
                    intArrayOf(0xFFFFFEF4.toInt(), Color.WHITE),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            }
        }.apply {
            setWillNotDraw(false)
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            val offBtn = TextView(context).apply {
                text = "إطفاء المصباح"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setPadding((22f * dens).roundToInt(), (11f * dens).roundToInt(), (22f * dens).roundToInt(), (11f * dens).roundToInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(36, 0, 0, 0))
                    cornerRadius = 999f
                }
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = (56f * dens).roundToInt()
                }
                setOnClickListener { setFlashlight(false) }
            }
            addView(offBtn)
        }
        phoneShell.addView(flashOverlay)

        // 10. Editor Bottom Sheet (z = 10)
        editorSheet = EditorSheetView(
            context = this,
            cfg = cfg,
            perf = perf,
            backdrop = backdrop,
            getRootShell = { phoneShell },
            getFontTypeface = { fontId -> glyphRenderer.getTypeface(fontId) },
            callbacks = this
        ).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(editorSheet)

        // 11b. Dark Liquid Glass Music Library Overlay (z = 10.5)
        musicLibraryOverlay = MusicLibraryOverlayView(
            this,
            media,
            backdrop,
            perf,
            getRootShell = { phoneShell },
            onRequestPermission = {
                ActivityCompat.requestPermissions(this, media.requiredPermissions(), REQ_MEDIA_PERM)
            },
            onOpenAppSettings = {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)
                        )
                    )
                } catch (_: Throwable) {}
            },
            onPickManualAudio = { launchPhotoPicker(REQ_AUDIO) },
            onHaptic = { k -> haptic(k) },
            onNotify = { _, _ -> },
            onClosed = {}
        ).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        phoneShell.addView(musicLibraryOverlay)

        // 12. Floating Toast Capsule + Depth Loading Pill + Smart Palette Pill (z = 11)
        depthLoadingPill = DepthLoadingPill(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        }
        phoneShell.addView(depthLoadingPill)

        harmonyPillView = WallpaperHarmonyPill(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        phoneShell.addView(harmonyPillView)

        controlCenterOverlay = ControlCenterOverlayView(
            context = this,
            backdrop = backdrop,
            perf = perf,
            bridge = controlBridge,
            media = media,
            ccConfig = controlCenterConfig,
            onSaveConfig = { store.saveControlCenterConfig(controlCenterConfig) },
            onProgressChanged = { p ->
                controlCenterProgress = p
                if (p > 0.04f && ::volumeCapsule.isInitialized && volumeCapsule.isShowing) {
                    volumeCapsule.hideSmooth()
                }
                applyDepthAndLayerTransforms()
            },
            onClosed = {
                controlCenterProgress = 0f
                applyDepthAndLayerTransforms()
            },
            onHaptic = { k -> haptic(k) }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        phoneShell.addView(controlCenterOverlay)

        notifShadeOverlay = NotificationShadeOverlayView(
            context = this,
            backdrop = backdrop,
            perf = perf,
            hub = notifHub
        ).apply {
            onProgressChanged = { p ->
                notifShadeProgress = p
                if (p > 0.04f && ::volumeCapsule.isInitialized && volumeCapsule.isShowing) {
                    volumeCapsule.hideSmooth()
                }
                applyDepthAndLayerTransforms()
            }
            onClosed = {
                notifShadeProgress = 0f
                applyDepthAndLayerTransforms()
            }
            onDismissNotification = { id -> notifHub.dismiss(id) }
            onClearAll = { notifHub.clearAll() }
            onMuteApp = { item ->
                notifHub.muteApp(item.packageName)
            }
            onUnmuteAllApps = {
                notifHub.unmuteAllApps()
            }
            onCardTapped = { item ->
                if (notifHub.openNotification(item)) {
                    closeAnimated()
                }
            }
            onRequestAccess = { notifHub.openNotificationSettings() }
            onHaptic = { k -> haptic(k) }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        phoneShell.addView(notifShadeOverlay)

        volumeCapsule = VolumeCapsuleView(
            context = this,
            onHaptic = { k -> haptic(k) }
        ).apply {
            val initH = desiredHeightPx()
            val initScreenH = resources.displayMetrics.heightPixels
            layoutParams = FrameLayout.LayoutParams(desiredWidthPx(), initH, Gravity.TOP or Gravity.END).apply {
                topMargin = (initScreenH * 0.45f - initH * 0.5f).roundToInt().coerceAtLeast((84f * dens).roundToInt())
            }
        }
        phoneShell.addView(volumeCapsule)

        toastView = object : androidx.appcompat.widget.AppCompatTextView(this) {
            private val glowRect = RectF()
            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                if (width > 2 && height > 2) {
                    glowRect.set(0f, 0f, width.toFloat(), height.toFloat())
                    HomeInnerLight.bitmap(width, height, height * 0.5f, dens)?.let {
                        canvas.drawBitmap(it, null, glowRect, null)
                    }
                }
            }
        }.apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            visibility = View.GONE
            alpha = 0f
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding((16f * dens).roundToInt(), (8f * dens).roundToInt(), (16f * dens).roundToInt(), (8f * dens).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(182, 18, 20, 26))
                cornerRadius = 999f
            }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        phoneShell.addView(toastView)

        eyeComfortOverlay = View(this).apply {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
            setBackgroundColor(Color.argb(40, 255, 160, 42))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        phoneShell.addView(eyeComfortOverlay)
        updateBanner = UpdateGlassBanner(this, backdrop, perf, phoneShell).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                leftMargin = (16f * dens).roundToInt()
                rightMargin = (16f * dens).roundToInt()
                topMargin = safeTopPx + (62f * dens).roundToInt()
            }
        }
        phoneShell.addView(updateBanner)
        iosNotifBanner = IosNotificationBannerView(
            context = this,
            backdrop = backdrop,
            shell = phoneShell,
            snapshotProvider = {
                if (::homeView.isInitialized && isUnlocked) homeView.captureBannerBlurBackdrop() else null
            },
            liveSnapshotProvider = {
                if (::homeView.isInitialized && isUnlocked) homeView.captureBannerLiveBackdrop() else null
            },
            onOpen = { item ->
                if (item.isSystem) {
                    OClockNotificationListenerService.sendContentIntent(this, item.id, item.packageName)
                } else {
                    showToast("معاينة إشعار ${item.appName}")
                }
            },
            onDismissed = { item, cleared ->
                if (cleared && item.isSystem && item.isDismissible) {
                    notifHub.dismiss(item.id)
                }
            },
            onFullyHidden = {
                if (::homeView.isInitialized) homeView.releaseBannerBlurBuffers()
                (phoneShell as? UnlockSwipeShell)?.releaseBannerSceneNode()
            },
            perf = perf
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            applyTopInset(safeTopPx)
        }
        homeView.onBannerBackdropDirty = { settled ->
            if (::iosNotifBanner.isInitialized && isUnlocked && (iosNotifBanner.isBannerVisible || iosNotifBanner.visibility == View.VISIBLE)) {
                (phoneShell as? UnlockSwipeShell)?.markBannerSceneDirty(bandAffected = true)
                if (Build.VERSION.SDK_INT >= 33 && !settled) {
                    iosNotifBanner.noteLiveSceneDirty()
                } else {
                    iosNotifBanner.notifyBackdropChanged(forceImmediate = settled)
                }
            }
        }
        phoneShell.addView(iosNotifBanner)
        appUpdates = AppUpdateManager(this, onDownloadProgress = { updateBanner.setDownloadProgress(it) }) { message, action, callback ->
            updateBanner.show(message, action, callback)
        }

        attachWallpaperPullAndDoubleTap()
        attachInsetsListener()
        phoneShell.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            val newW = r - l
            val newH = b - t
            val oldW = or - ol
            val oldH = ob - ot
            if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
                phoneShell.post {
                    if (isDestroyed) return@post
                    val bmp = currentWallBmp
                    if (bmp != null) {
                        val subj = if (cfg.depth) customSubjectBmp else null
                        backdrop.updateWallAndSubject(bmp, subj, cfg.depth, max(1, phoneShell.width), max(1, phoneShell.height), wallView.scaleX)
                        applyHomeWallpaper()
                        refreshAllGlass()
                    }
                    scheduleClockRender(force = false)
                    if (resizeOverlay.isOpen) resizeOverlay.layoutAroundClock()
                }
            }
        }
    }

    private fun attachInsetsListener() {
        val dens = resources.displayMetrics.density
        rootFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applySystemGestureExclusion()
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            // Ignore statusBars() top inset: immersive launcher draws its own status bar at the top.
            // Use displayCutout only so content clears punch-hole/notch; keep nav-bar bottom inset.
            val newTop = max(cutout.top, (4f * dens).roundToInt())
            val newBottom = max(nav.bottom, (14f * dens).roundToInt())
            val sysChanged = !hasInitialLayout || newTop != safeTopPx || newBottom != safeBottomPx
            safeTopPx = newTop
            safeBottomPx = newBottom
            syncLauncherStatusBarVisibility(insets)
            if (sysChanged) {
                layoutScreenPositions()
            }
            if (::musicLibraryOverlay.isInitialized) {
                musicLibraryOverlay.setImeBottomPx(imeBottom)
            }
            // Always re-hide: MIUI/Xiaomi may keep system bars visible even in immersive mode.
            WindowInsetsControllerCompat(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            collapseSystemPanels()
            insets
        }
        ViewCompat.setWindowInsetsAnimationCallback(
            rootFrame,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    if (::musicLibraryOverlay.isInitialized && musicLibraryOverlay.isOpen) {
                        val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                        musicLibraryOverlay.setImeBottomPx(imeBottom)
                    }
                    return insets
                }
            }
        )
    }

    /** Never stack OClock's imitation icons on top of OEM bars when immersive mode is rejected. */
    private fun syncLauncherStatusBarVisibility(insets: WindowInsetsCompat?) {
        if (!::statusBar.isInitialized) return
        val nativeBarVisible = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
        statusBar.visibility = if (SystemOverlayService.isRunning || nativeBarVisible) View.GONE else View.VISIBLE
    }

    private fun positionLauncherStatusBarAtScreenTop() {
        if (!::statusBar.isInitialized || !::phoneShell.isInitialized) return
        phoneShell.post {
            if (isDestroyed || !::statusBar.isInitialized) return@post
            val parentLocation = IntArray(2)
            phoneShell.getLocationOnScreen(parentLocation)
            val params = statusBar.layoutParams as? FrameLayout.LayoutParams ?: return@post
            val desiredTop = -parentLocation[1] + (2f * resources.displayMetrics.density).roundToInt()
            if (params.topMargin != desiredTop) {
                params.topMargin = desiredTop
                statusBar.layoutParams = params
            }
        }
    }

    private fun layoutScreenPositions(animatedLayout: Boolean = false) {
        val dens = resources.displayMetrics.density
        val isShortLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                (resources.displayMetrics.heightPixels / dens) < 560f

        // Wide tablet frame (mirrors @media (min-width: 560px) desktop/tablet shell)
        val screenWDp = resources.displayMetrics.widthPixels / dens
        val screenHDp = resources.displayMetrics.heightPixels / dens
        val shellLp = phoneShell.layoutParams as FrameLayout.LayoutParams
        if (screenWDp >= 560f && screenHDp >= 600f && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            shellLp.width = (430f * dens).roundToInt()
            shellLp.height = FrameLayout.LayoutParams.MATCH_PARENT
            phoneShell.clipToOutline = true
            phoneShell.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 44f * dens)
                }
            }
        } else {
            shellLp.width = FrameLayout.LayoutParams.MATCH_PARENT
            shellLp.height = FrameLayout.LayoutParams.MATCH_PARENT
            phoneShell.clipToOutline = false
        }
        phoneShell.layoutParams = shellLp

        if (::updateBanner.isInitialized) {
            (updateBanner.layoutParams as FrameLayout.LayoutParams).topMargin = safeTopPx + (62f * dens).roundToInt()
        }
        if (::iosNotifBanner.isInitialized) {
            iosNotifBanner.applyTopInset(safeTopPx)
        }
        // safeTopPx is reserved for lock-screen content. Correct the status-bar position in
        // screen coordinates because some OEMs inset the Activity content even in immersive mode.
        positionLauncherStatusBarAtScreenTop()

        (clockContainer.layoutParams as FrameLayout.LayoutParams).topMargin =
            safeTopPx + ((if (isShortLandscape) 20f else 28f) + cfg.clockY).let { (it * dens).roundToInt() }

        applyClockAlignment()

        val npLp = npCard.layoutParams as FrameLayout.LayoutParams
        if (isShortLandscape) {
            npLp.width = min((330f * dens).roundToInt(), (resources.displayMetrics.widthPixels * 0.46f).roundToInt())
            npLp.gravity = Gravity.BOTTOM or Gravity.LEFT
            npLp.bottomMargin = safeBottomPx + (20f * dens).roundToInt()
        } else {
            val availW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
            npLp.width = min((416f * dens).roundToInt(), max(220, availW - (16f * dens).roundToInt()))
            npLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            npLp.bottomMargin = safeBottomPx + (94f * dens).roundToInt()
        }
        npCard.layoutParams = npLp

        (bottomRow.layoutParams as FrameLayout.LayoutParams).bottomMargin = safeBottomPx + (26f * dens).roundToInt()
        homeView.applyInsets(safeTopPx, safeBottomPx)
        (homeBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = safeBottomPx + (7f * dens).roundToInt()
        (depthLoadingPill.layoutParams as FrameLayout.LayoutParams).bottomMargin = safeBottomPx + (102f * dens).roundToInt()
        (harmonyPillView.layoutParams as FrameLayout.LayoutParams).topMargin = safeTopPx + (42f * dens).roundToInt()
        val capShellH = phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val capH = volumeCapsule.desiredHeightPx()
        val capCenterY = if (isShortLandscape) {
            capShellH * 0.5f
        } else {
            val minCy = safeTopPx + capH * 0.5f + (56f * dens)
            val maxCy = capShellH - safeBottomPx - capH * 0.5f - (84f * dens)
            (capShellH * 0.45f).coerceIn(minCy, max(minCy, maxCy))
        }
        (volumeCapsule.layoutParams as FrameLayout.LayoutParams).topMargin = (capCenterY - capH * 0.5f).roundToInt()
        (toastView.layoutParams as FrameLayout.LayoutParams).topMargin = safeTopPx + (52f * dens).roundToInt()
        passcodeOverlay.applySafeInsets(safeTopPx, safeBottomPx)
        controlCenterOverlay.applySafeInsets(safeTopPx, safeBottomPx)
        notifShadeOverlay.applySafeInsets(safeTopPx, safeBottomPx)
        musicLibraryOverlay.applySafeInsets(safeTopPx, safeBottomPx)
        editorSheet.applySafeInsets(safeBottomPx)
        updateMusicAndNotificationsLayout(animated = animatedLayout && hasInitialLayout)
        hasInitialLayout = true
        phoneShell.requestLayout()
    }

    private fun updateMusicAndNotificationsLayout(animated: Boolean) {
        if (!::notificationCenter.isInitialized || !::npCard.isInitialized) return
        val dens = resources.displayMetrics.density
        val isShortLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                (resources.displayMetrics.heightPixels / dens) < 560f
        val shellW = phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val shellH = phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

        val items = notifHub.getItems()
        if (cfg.notifications && items.isEmpty() && notificationCenter.isAwaitingEmptyExit) {
            // The hub is empty before the X/header exit is visually finished. Hold the
            // current slot; onDisplayedCountChanged resumes layout after it is truly gone.
            springRunning = false
            Choreographer.getInstance().removeFrameCallback(layoutSpringCallback)
            springVelClock = 0f
            springVelClockFit = 0f
            springVelNp = 0f
            springVelNc = 0f
            return
        }
        val showNotifs = cfg.notifications && items.isNotEmpty()
        val isAppearingFromEmpty = showNotifs && !hadNotifsInLayout
        val visibleNotifCount = if (showNotifs) {
            max(1, notificationCenter.displayedCount().takeIf { it > 0 } ?: items.size)
        } else 0
        val ncLp = notificationCenter.layoutParams as FrameLayout.LayoutParams

        if (isShortLandscape) {
            hadNotifsInLayout = showNotifs
            springRunning = false
            Choreographer.getInstance().removeFrameCallback(layoutSpringCallback)
            clockRestOffset = 0f
            clockFitScale = 1f
            npBaseTranslationY = 0f
            springTargetClock = 0f
            springTargetClockFit = 1f
            springTargetNp = 0f
            springTargetNc = 0f
            springVelClock = 0f
            springVelClockFit = 0f
            springVelNp = 0f
            springVelNc = 0f
            notifExpandFrac = 0f
            ncLp.width = min((340f * dens).roundToInt(), (shellW * 0.46f).roundToInt())
            ncLp.height = max((110f * dens).roundToInt(), shellH - safeTopPx - safeBottomPx - (48f * dens).roundToInt())
            ncLp.gravity = Gravity.TOP or Gravity.RIGHT
            ncLp.topMargin = safeTopPx + (32f * dens).roundToInt()
            ncLp.rightMargin = (14f * dens).roundToInt()
            ncLp.leftMargin = 0
            ncLp.bottomMargin = 0
            notificationCenter.layoutParams = ncLp
            notificationCenter.configureLayoutBounds(
                expandedTopPx = ncLp.topMargin,
                restingTopPx = ncLp.topMargin,
                fullHeightPx = ncLp.height,
                landscapeCompact = true
            )
            applyDepthAndLayerTransforms()
            return
        }

        val cardW = min((400f * dens).roundToInt(), max(220, shellW - (28f * dens).roundToInt()))
        val shortcutsReserve = safeBottomPx + (84f * dens).roundToInt()
        val shortcutsTop = shellH - shortcutsReserve
        val minExpandedTop = safeTopPx + (54f * dens).roundToInt()
        val maxExpandedTop = max(minExpandedTop, shortcutsTop - (280f * dens).roundToInt())
        val expandedTop = (shellH * 0.35f).roundToInt().coerceIn(minExpandedTop, maxExpandedTop)
        val npBaseBottom = safeBottomPx + (94f * dens).roundToInt()
        val npH = npCard.height.takeIf { it > 0 } ?: (110f * dens).roundToInt()
        val clockGap = (10f * dens).roundToInt()
        val cardGap = (8f * dens).roundToInt()

        val art = clockView.activeArtifact
        val clockNaturalTop = safeTopPx + ((28f + cfg.clockY) * dens).roundToInt()
        val rawViewH = if (clockView.height > 0) clockView.height.toFloat() else (art?.hDp ?: 210f) * dens
        val cScaleY = max(0.35f, clockView.scaleY)
        val inkTopInView = ((art?.inkTopDp ?: 18f) * dens) * cScaleY
        val inkBotInView = ((art?.inkBottomDp ?: max(48f, rawViewH / dens - 18f)) * dens) * cScaleY
        val clockNaturalInkTop = clockNaturalTop + inkTopInView
        val clockNaturalInkBot = clockNaturalTop + inkBotInView
        val curInkH = max(1f, inkBotInView - inkTopInView)
        // Keep the status bar band clear; the clock owns everything below it.
        val minClockInkTop = safeTopPx + (30f * dens)
        val maxUpLift = max(0f, clockNaturalInkTop - minClockInkTop)

        var targetClockRest = 0f
        var targetClockFit = 1f
        var targetNpTy = 0f
        var targetNcResting = notificationCenter.restingOffsetPx

        if (!showNotifs) {
            notifExpandFrac = 0f
            npCard.isClickable = true
            npCard.isFocusable = true
            // Keep existing restingOffsetPx steady while NotificationCenter fades out & hides cleanly
            targetNcResting = notificationCenter.restingOffsetPx
            if (cfg.music) {
                val npNaturalTop = shellH - npBaseBottom - npH
                val overlap = clockNaturalInkBot - (npNaturalTop - clockGap)
                if (overlap > 0f) {
                    targetClockRest = -min(overlap, maxUpLift)
                }
                val effClockBot = clockNaturalInkBot + targetClockRest
                if (effClockBot > npNaturalTop - clockGap) {
                    val availInkH = max(72f * dens, (npNaturalTop - clockGap) - (clockNaturalInkTop + targetClockRest))
                    targetClockFit = (availInkH / curInkH).coerceIn(0.45f, 1f)
                }
            }
        } else {
            // Every lock-screen card now has one fixed uniform height, so the collapsed deck
            // (header + list padding + one full card + follower peek strip) is a known height.
            // Reserve all of it above the flashlight/camera shortcuts so no notification, long or
            // short, can ever be drawn over the two bottom buttons.
            val stackHeight = NotificationBodyText.lockScreenStackHeightPx(resources, visibleNotifCount)
            val stackClearance = (NotificationBodyText.LOCK_SCREEN_STACK_CLEARANCE_DP * dens).roundToInt()
            val idealRestingTop = max(expandedTop, shortcutsTop - stackClearance - stackHeight)
            val maxRestingTop = idealRestingTop

            val restingTop: Int
            if (cfg.music) {
                val idealNpBottom = (shellH - idealRestingTop) + cardGap
                val minNpBottom = max(npBaseBottom, (shellH - maxRestingTop) + cardGap)
                val idealNpTop = shellH - idealNpBottom - npH
                val neededLift = clockNaturalInkBot - (idealNpTop - clockGap)
                targetClockRest = -min(max(0f, neededLift), maxUpLift)
                val effectiveClockBot = clockNaturalInkBot + targetClockRest

                val targetNpBottom = min(idealNpBottom, max(minNpBottom, (shellH - effectiveClockBot - npH - clockGap).roundToInt()))
                targetNpTy = -(targetNpBottom - npBaseBottom).toFloat()

                // Strictly keep notifications below music player bottom + gap (never overlap music card!)
                restingTop = max(expandedTop, (shellH - targetNpBottom) + cardGap)
                val targetNpTop = shellH - targetNpBottom - npH
                if (effectiveClockBot > targetNpTop - clockGap) {
                    val availInkH = max(72f * dens, (targetNpTop - clockGap) - (clockNaturalInkTop + targetClockRest))
                    targetClockFit = (availInkH / curInkH).coerceIn(0.45f, 1f)
                }
            } else {
                val neededLift = clockNaturalInkBot - (idealRestingTop - clockGap)
                targetClockRest = -min(max(0f, neededLift), maxUpLift)
                val effectiveClockBot = clockNaturalInkBot + targetClockRest
                targetNpTy = 0f

                restingTop = max(effectiveClockBot.roundToInt() + clockGap, idealRestingTop)
                    .coerceIn(expandedTop, maxRestingTop)
                if (effectiveClockBot > restingTop - clockGap) {
                    val availInkH = max(72f * dens, (restingTop - clockGap) - (clockNaturalInkTop + targetClockRest))
                    targetClockFit = (availInkH / curInkH).coerceIn(0.45f, 1f)
                }
            }

            val fullH = max((140f * dens).roundToInt(), shortcutsTop - expandedTop)
            val needLayout = ncLp.width != cardW || ncLp.height != fullH ||
                    ncLp.topMargin != expandedTop || ncLp.rightMargin != 0 ||
                    ncLp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            if (needLayout) {
                ncLp.width = cardW
                ncLp.height = fullH
                ncLp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ncLp.leftMargin = 0
                ncLp.rightMargin = 0
                ncLp.bottomMargin = 0
                ncLp.topMargin = expandedTop
                notificationCenter.layoutParams = ncLp
            }
            targetNcResting = max(0f, (restingTop - expandedTop).toFloat())
            notificationCenter.configureLayoutBounds(
                expandedTopPx = expandedTop,
                restingTopPx = restingTop,
                fullHeightPx = fullH,
                landscapeCompact = false,
                preserveCurrentOffset = animated && !isAppearingFromEmpty
            )
        }

        hadNotifsInLayout = showNotifs
        springTargetClock = targetClockRest
        springTargetClockFit = targetClockFit
        springTargetNp = targetNpTy
        springTargetNc = targetNcResting

        val curNc = notificationCenter.restingOffsetPx
        val needsAnim = animated && (
            abs(springTargetNp - npBaseTranslationY) > 0.5f ||
            abs(springTargetClock - clockRestOffset) > 0.5f ||
            abs(springTargetClockFit - clockFitScale) > 0.004f ||
            (showNotifs && !isAppearingFromEmpty && abs(springTargetNc - curNc) > 0.5f)
        )

        if (needsAnim) {
            if (!springRunning) {
                springRunning = true
                springLastNs = 0L
                Choreographer.getInstance().postFrameCallback(layoutSpringCallback)
            }
        } else {
            springRunning = false
            Choreographer.getInstance().removeFrameCallback(layoutSpringCallback)
            clockRestOffset = springTargetClock
            clockFitScale = springTargetClockFit
            npBaseTranslationY = springTargetNp
            if (showNotifs) notificationCenter.setAnimatedRestingOffset(springTargetNc)
            springVelClock = 0f
            springVelClockFit = 0f
            springVelNp = 0f
            springVelNc = 0f
            applyDepthAndLayerTransforms()
        }
    }

    private fun ptrRawX(ev: MotionEvent, idx: Int): Float = ev.getX(idx) + (ev.rawX - ev.x)
    private fun ptrRawY(ev: MotionEvent, idx: Int): Float = ev.getY(idx) + (ev.rawY - ev.y)

    private fun cancelActivePullForPasscode() {
        clockHoldPendingRunnable?.let { mainHandler.removeCallbacks(it) }
        clockHoldPendingRunnable = null
        wallHoldPendingRunnable?.let { mainHandler.removeCallbacks(it) }
        wallHoldPendingRunnable = null
        pullAnimator?.cancel()
        pullAnimator = null
        isWallOrClockPulling = false
        if (pullY > 0.01f) {
            pullY = 0f
        }
    }

    private fun openClockCustomizerFromResize() {
        if (editorSheet.isOpen && editorSheet.currentMode == EditorSheetView.Mode.CLOCK) return
        if (resizeOverlay.isOpen) resizeOverlay.close()
        if (::notificationCenter.isInitialized && notificationCenter.expandFrac > 0.05f) {
            notificationCenter.collapseScrollIfExpanded()
        }
        wallpaperEditorFromLock = !isUnlocked
        editorSheet.setLockDepthControlsVisible(wallpaperEditorFromLock)
        media.setSheetOpen(true)
        editorSheet.open(EditorSheetView.Mode.CLOCK)
    }

    private fun openWallpaperCustomizer() {
        if (editorSheet.isOpen && editorSheet.currentMode == EditorSheetView.Mode.WALLPAPER) return
        if (resizeOverlay.isOpen) resizeOverlay.close()
        if (::notificationCenter.isInitialized && notificationCenter.expandFrac > 0.05f) {
            notificationCenter.collapseScrollIfExpanded()
        }
        haptic("heavy")
        wallpaperEditorFromLock = !isUnlocked
        editorSheet.setLockDepthControlsVisible(wallpaperEditorFromLock)
        media.setSheetOpen(true)
        editorSheet.open(EditorSheetView.Mode.WALLPAPER)
    }

    private val editorStageSpringCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!editorStageSpringRunning) return
            val dt = if (editorStageLastNs == 0L) 0.016f
            else ((frameTimeNanos - editorStageLastNs) / 1_000_000_000f).coerceIn(0.004f, 0.032f)
            editorStageLastNs = frameTimeNanos

            val omega = 21.5f
            val zeta = 0.88f
            val stiffness = omega * omega
            val damping = 2f * zeta * omega

            val aClock = stiffness * (editorStageTargetClock - clockEditorStageFrac) - damping * editorStageVelClock
            editorStageVelClock += aClock * dt
            clockEditorStageFrac = (clockEditorStageFrac + editorStageVelClock * dt).coerceIn(0f, 1.05f)

            val aWall = stiffness * (editorStageTargetWall - wallEditorStageFrac) - damping * editorStageVelWall
            editorStageVelWall += aWall * dt
            wallEditorStageFrac = (wallEditorStageFrac + editorStageVelWall * dt).coerceIn(0f, 1.05f)

            applyDepthAndLayerTransforms()

            val settled =
                abs(editorStageTargetClock - clockEditorStageFrac) < 0.002f &&
                abs(editorStageVelClock) < 0.01f &&
                abs(editorStageTargetWall - wallEditorStageFrac) < 0.002f &&
                abs(editorStageVelWall) < 0.01f

            if (settled) {
                clockEditorStageFrac = editorStageTargetClock
                wallEditorStageFrac = editorStageTargetWall
                editorStageVelClock = 0f
                editorStageVelWall = 0f
                editorStageSpringRunning = false
                applyDepthAndLayerTransforms()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private fun animateEditorStage(clockTarget: Float, wallTarget: Float) {
        editorStageTargetClock = clockTarget
        editorStageTargetWall = wallTarget
        if (abs(clockEditorStageFrac - clockTarget) < 0.003f &&
            abs(wallEditorStageFrac - wallTarget) < 0.003f &&
            abs(editorStageVelClock) < 0.01f && abs(editorStageVelWall) < 0.01f
        ) {
            editorStageSpringRunning = false
            Choreographer.getInstance().removeFrameCallback(editorStageSpringCallback)
            clockEditorStageFrac = clockTarget
            wallEditorStageFrac = wallTarget
            editorStageVelClock = 0f
            editorStageVelWall = 0f
            applyDepthAndLayerTransforms()
            return
        }
        if (!editorStageSpringRunning) {
            editorStageSpringRunning = true
            editorStageLastNs = 0L
            Choreographer.getInstance().postFrameCallback(editorStageSpringCallback)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachClockLongPressAndPull(target: View) {
        val dens = resources.displayMetrics.density
        val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        val wobble = 14f * dens
        var activePtrId = MotionEvent.INVALID_POINTER_ID
        var downX = 0f
        var downY = 0f
        var holdFired = false
        var pulling = false
        var downInResize = false
        val holdRunnable = Runnable {
            if (!holdFired && !pulling && !editorSheet.isOpen && !resizeOverlay.isOpen &&
                !passcodeOverlay.isOpen && passcodeProgress <= 0.01f &&
                !controlCenterOverlay.isOpen && controlCenterProgress <= 0.01f &&
                !notifShadeOverlay.isOpen && notifShadeProgress <= 0.01f
            ) {
                holdFired = true
                undoSnap = cfg.snapshotForUndo()
                resizeOverlay.open()
            }
        }
        clockHoldPendingRunnable = holdRunnable

        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isUnlocked || passcodeOverlay.isOpen || passcodeProgress > 0.01f ||
                        controlCenterOverlay.isOpen || controlCenterProgress > 0.01f ||
                        notifShadeOverlay.isOpen || notifShadeProgress > 0.01f ||
                        editorSheet.isOpen
                    ) {
                        return@setOnTouchListener false
                    }
                    pullAnimator?.cancel()
                    activePtrId = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    holdFired = false
                    pulling = false
                    downInResize = resizeOverlay.isOpen
                    mainHandler.removeCallbacks(holdRunnable)
                    if (!downInResize) {
                        mainHandler.postDelayed(holdRunnable, 360L)
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (downInResize) return@setOnTouchListener true
                    if (passcodeOverlay.isOpen || passcodeProgress > 0.02f) {
                        mainHandler.removeCallbacks(holdRunnable)
                        if (pulling) {
                            pulling = false
                            isWallOrClockPulling = false
                            pullY = 0f
                            applyDepthAndLayerTransforms()
                        }
                        activePtrId = MotionEvent.INVALID_POINTER_ID
                        return@setOnTouchListener false
                    }
                    val idx = ev.findPointerIndex(activePtrId)
                    if (idx < 0) return@setOnTouchListener false
                    val dx = ptrRawX(ev, idx) - downX
                    val dy = ptrRawY(ev, idx) - downY
                    if (!holdFired && hypot(dx, dy) > wobble) {
                        mainHandler.removeCallbacks(holdRunnable)
                    }
                    if (!holdFired && !pulling && dy > slop && abs(dy) > abs(dx)) {
                        pulling = true
                        isWallOrClockPulling = true
                        mainHandler.removeCallbacks(holdRunnable)
                    }
                    if (pulling) {
                        val posDy = max(0f, dy / dens)
                        val yDp = 150f * (1f - exp(-posDy / 500f))
                        applyPullOffset(yDp * dens)
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (ev.getPointerId(ev.actionIndex) == activePtrId) {
                        mainHandler.removeCallbacks(holdRunnable)
                        activePtrId = MotionEvent.INVALID_POINTER_ID
                        downInResize = false
                        if (pulling) {
                            pulling = false
                            isWallOrClockPulling = false
                            releasePullSpring()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    val idx = ev.findPointerIndex(activePtrId).let { if (it >= 0) it else 0 }
                    val upX = ptrRawX(ev, idx)
                    val upY = ptrRawY(ev, idx)
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    val wasResizeTap = downInResize && resizeOverlay.isOpen && hypot(upX - downX, upY - downY) < slop * 1.4f
                    downInResize = false
                    if (pulling) {
                        pulling = false
                        isWallOrClockPulling = false
                        releasePullSpring()
                    } else if (wasResizeTap) {
                        haptic("pop")
                        openClockCustomizerFromResize()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    downInResize = false
                    if (pulling) {
                        pulling = false
                        isWallOrClockPulling = false
                        releasePullSpring()
                    }
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachWallpaperPullAndDoubleTap() {
        val dens = resources.displayMetrics.density
        val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        val wobble = 14f * dens
        var activePtrId = MotionEvent.INVALID_POINTER_ID
        var dragging = false
        var startY = 0f
        var startX = 0f
        var wallHoldFired = false
        var wasResizeOpenOnDown = false

        val wallHoldRunnable = Runnable {
            if (!wallHoldFired && !dragging && !editorSheet.isOpen &&
                !musicLibraryOverlay.isOpen && !passcodeOverlay.isOpen && passcodeProgress <= 0.01f &&
                !controlCenterOverlay.isOpen && controlCenterProgress <= 0.01f &&
                !notifShadeOverlay.isOpen && notifShadeProgress <= 0.01f
            ) {
                wallHoldFired = true
                openWallpaperCustomizer()
            }
        }
        wallHoldPendingRunnable = wallHoldRunnable

        wallView.setOnTouchListener { _, ev ->
            if (editorSheet.isOpen ||
                passcodeOverlay.isOpen || passcodeProgress > 0.01f
            ) {
                mainHandler.removeCallbacks(wallHoldRunnable)
                activePtrId = MotionEvent.INVALID_POINTER_ID
                if (dragging) {
                    dragging = false
                    isWallOrClockPulling = false
                    pullY = 0f
                    applyDepthAndLayerTransforms()
                }
                return@setOnTouchListener false
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pullAnimator?.cancel()
                    activePtrId = ev.getPointerId(0)
                    startX = ev.rawX
                    startY = ev.rawY
                    dragging = false
                    wallHoldFired = false
                    wasResizeOpenOnDown = resizeOverlay.isOpen
                    mainHandler.removeCallbacks(wallHoldRunnable)
                    mainHandler.postDelayed(wallHoldRunnable, 560L)
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    mainHandler.removeCallbacks(wallHoldRunnable)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePtrId)
                    if (idx < 0) return@setOnTouchListener false
                    val dy = ptrRawY(ev, idx) - startY
                    val dx = ptrRawX(ev, idx) - startX
                    if (!wallHoldFired && hypot(dx, dy) > wobble) {
                        mainHandler.removeCallbacks(wallHoldRunnable)
                    }
                    if (!wallHoldFired && !dragging && dy > slop && abs(dy) > abs(dx)) {
                        dragging = true
                        isWallOrClockPulling = true
                        mainHandler.removeCallbacks(wallHoldRunnable)
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                    }
                    if (dragging) {
                        val posDy = max(0f, dy / dens)
                        val yDp = 150f * (1f - exp(-posDy / 500f))
                        applyPullOffset(yDp * dens)
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (ev.getPointerId(ev.actionIndex) == activePtrId) {
                        mainHandler.removeCallbacks(wallHoldRunnable)
                        activePtrId = MotionEvent.INVALID_POINTER_ID
                        if (dragging) {
                            dragging = false
                            isWallOrClockPulling = false
                            releasePullSpring()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(wallHoldRunnable)
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    if (dragging) {
                        dragging = false
                        isWallOrClockPulling = false
                        releasePullSpring()
                    } else if (!wallHoldFired) {
                        if (wasResizeOpenOnDown || resizeOverlay.isOpen) {
                            resizeOverlay.close()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(wallHoldRunnable)
                    activePtrId = MotionEvent.INVALID_POINTER_ID
                    if (dragging) {
                        dragging = false
                        isWallOrClockPulling = false
                        releasePullSpring()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun applyPullOffset(yPx: Float) {
        pullY = yPx
        applyDepthAndLayerTransforms()
    }

    private fun applyDepthAndLayerTransforms() {
        val dens = resources.displayMetrics.density
        val passFadeT = (passcodeProgress / 0.30f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        val pullEff = pullY * (1f - passFadeT)
        val yDp = pullEff / dens
        val exp = notifExpandFrac.coerceIn(0f, 1f)
        // liftLead >= exp at all t in (0,1), guaranteeing npCard & clock ALWAYS clear NotificationCenter upward with zero overlap!
        val liftLead = 1f - (1f - exp) * (1f - exp)
        val fastFade = (exp / 0.40f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        val clockFade = (exp / 0.52f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        val ncTravel = if (::notificationCenter.isInitialized) notificationCenter.restingOffsetPx else 0f
        val clockLiftTravel = max(290f * dens, ncTravel + 64f * dens)
        val npLiftTravel = ncTravel + 52f * dens

        val anyEditStage = max(clockEditorStageFrac, wallEditorStageFrac).coerceIn(0f, 1f)
        val editFadeOut = (1f - (anyEditStage / 0.45f).coerceIn(0f, 1f)).let { it * it * (3f - 2f * it) }
        val overlayProgress = max(controlCenterProgress, notifShadeProgress)
        val ccFadeT = (overlayProgress / 0.55f).coerceIn(0f, 1f)
        val baseLockAlpha = (1f - passFadeT) * (1f - unlockedFrac) * (1f - ccFadeT)
        val lockOverlayAlpha = (baseLockAlpha * editFadeOut).coerceIn(0f, 1f)
        val clockStageAlpha = ((1f - clockFade) * max(baseLockAlpha, anyEditStage) * (1f - passFadeT) * (1f - ccFadeT)).coerceIn(0f, 1f)
        val lockScaleMult = 1f - 0.055f * passcodeProgress - 0.04f * unlockedFrac - 0.045f * overlayProgress
        val fullyUnlocked = (unlockedFrac >= 0.995f) && anyEditStage < 0.01f
        val hideLockChrome = if (fullyUnlocked || passFadeT >= 0.995f || ccFadeT >= 0.995f) View.INVISIBLE else View.VISIBLE

        if (::resizeOverlay.isInitialized && resizeOverlay.isOpen &&
            (notifExpandFrac > 0.02f || passcodeProgress > 0.02f || isUnlocked)
        ) {
            resizeOverlay.close()
        }

        // Keep wallpaper & foreground depth subject 100% locked together during notification scroll so depth cutout stays intact!
        val wallZoom = (1f + yDp * 0.00028f + passcodeProgress * 0.015f + unlockFrame.wallZoomDelta) * (1f - 0.018f * wallEditorStageFrac)
        if (!isDepthRevealAnimating && abs(wallZoom - lastAppliedWallZoom) > 0.00005f) {
            lastAppliedWallZoom = wallZoom
            wallView.scaleX = wallZoom
            wallView.scaleY = wallZoom
            subjectView.scaleX = wallZoom
            subjectView.scaleY = wallZoom
            subjectView.translationY = 0f
        }

        // Foreground cutouts are lock-only, including a bundled character. Fade
        // with the same interruptible unlock frame and restore on relock.
        val lockDepthAlpha = LockDepthVisibility.alphaForHomeReveal(unlockFrame.homeAlpha)
        depthRevealView.alpha = lockDepthAlpha
        if (!isDepthRevealAnimating) subjectView.alpha = lockDepthAlpha

        val artClock = clockView.activeArtifact
        val inkTopPx = ((artClock?.inkTopDp ?: 18f) * dens) * max(0.35f, clockView.scaleY)
        var stageOffsetY = 0f
        var stageFit = 1f
        if (clockEditorStageFrac > 0.001f) {
            if (stageGlideAnim?.isRunning == true && hasStageSmoothState) {
                stageOffsetY = stageCurOffsetY
                stageFit = stageCurFit
            } else {
                val (targetY, targetFit) = computeEditorStageTarget()
                stageOffsetY = targetY
                stageFit = targetFit
                stageCurOffsetY = targetY
                stageCurFit = targetFit
                hasStageSmoothState = true
            }
        } else {
            stageGlideAnim?.cancel()
            hasStageSmoothState = false
        }

        val effClockRest = clockRestOffset * (1f - clockEditorStageFrac) + stageOffsetY * clockEditorStageFrac
        val effFitScale = clockFitScale * (1f - clockEditorStageFrac) + stageFit * clockEditorStageFrac
        val clockLift = effClockRest + pullEff - clockLiftTravel * liftLead
        val nextClockVis = if (clockStageAlpha > 0.01f && passFadeT < 0.995f) View.VISIBLE else View.INVISIBLE
        if (clockContainer.visibility != nextClockVis) clockContainer.visibility = nextClockVis
        clockContainer.cameraDistance = 12000f * dens
        clockContainer.pivotX = clockContainer.width * 0.5f
        clockContainer.pivotY = inkTopPx + (clockContainer.height * 0.5f - inkTopPx) * liftLead
        val unlockClockLift = unlockFrame.lockLiftDp * dens
        clockContainer.translationY = clockLift + unlockClockLift
        clockContainer.rotationX = liftLead * 10f
        val cScale = (1f - 0.11f * liftLead) * effFitScale * lockScaleMult * smartBreathScale * unlockFrame.lockScale
        if (!isDepthRevealAnimating) {
            clockContainer.scaleX = cScale
            clockContainer.scaleY = cScale
            clockContainer.alpha = clockStageAlpha * unlockFrame.lockAlpha
        }
        clockView.pullOffsetYPx = clockLift + unlockClockLift

        npCard.cameraDistance = 12000f * dens
        npCard.translationY = npBaseTranslationY + pullEff * 0.6f + notifCouplingY - npLiftTravel * liftLead
        npCard.rotationX = liftLead * 9f
        val mScale = (1f - 0.11f * liftLead) * lockScaleMult
        npCard.scaleX = mScale
        npCard.scaleY = mScale
        npCard.alpha = ((1f - fastFade) * lockOverlayAlpha * unlockFrame.chromeAlpha).coerceIn(0f, 1f)
        if (npCard.visibility != View.GONE) {
            npCard.visibility = if (hideLockChrome == View.INVISIBLE || !cfg.music || lockOverlayAlpha <= 0.01f) View.INVISIBLE else View.VISIBLE
        }
        npCard.isClickable = cfg.music && exp < 0.12f && !isUnlocked && passcodeProgress < 0.1f && anyEditStage < 0.1f
        npCard.isFocusable = npCard.isClickable

        if (::notificationCenter.isInitialized) {
            notificationCenter.translationY = pullEff * 0.52f
            notificationCenter.scaleX = lockScaleMult
            notificationCenter.scaleY = lockScaleMult
            notificationCenter.alpha = (lockOverlayAlpha * unlockFrame.chromeAlpha).coerceIn(0f, 1f)
            if (notificationCenter.visibility != View.GONE) {
                notificationCenter.visibility = if (hideLockChrome == View.INVISIBLE || lockOverlayAlpha <= 0.01f) View.INVISIBLE else View.VISIBLE
            }
        }
        bottomRow.visibility = if (hideLockChrome == View.INVISIBLE || lockOverlayAlpha <= 0.01f) View.INVISIBLE else View.VISIBLE
        bottomRow.translationY = pullEff * 0.4f
        bottomRow.scaleX = lockScaleMult
        bottomRow.scaleY = lockScaleMult
        bottomRow.alpha = (lockOverlayAlpha * unlockFrame.chromeAlpha).coerceIn(0f, 1f)

        if (::homeView.isInitialized) {
            val frame = unlockFrame
            val homeAlpha = if (isUnlocked) {
                (frame.homeAlpha * (1f - passcodeProgress) * (1f - anyEditStage) * (1f - ccFadeT)).coerceIn(0f, 1f)
            } else {
                // Lock/relock must never leak the fading home through the lock
                // chrome while the passcode progress is being reset.
                (frame.homeAlpha * (1f - anyEditStage) * (1f - ccFadeT)).coerceIn(0f, 1f)
            }
            // INVISIBLE (not GONE) keeps the launcher laid out and its glass
            // shaders warm while the lock screen is showing. The old GONE path
            // forced first layout + first shader draw into the unlock animation,
            // which produced the visible glass glitch.
            val nextHomeVis = if (homeAlpha > 0.005f) View.VISIBLE else View.INVISIBLE
            if (homeView.visibility != nextHomeVis) homeView.visibility = nextHomeVis
            homeView.alpha = homeAlpha
            val wallAlpha = if (cfg.homeWallpaperShared) 0f else
                (frame.homeAlpha * (1f - anyEditStage)).coerceIn(0f, 1f)
            homeWallView.alpha = wallAlpha
            homeWallView.visibility = if (wallAlpha > 0.005f && homeWallView.drawable != null) View.VISIBLE else View.INVISIBLE
            if (homeView.width > 0 && homeView.height > 0) {
                val hpx = homeView.width * 0.5f
                val hpy = homeView.height * 0.5f
                if (homeView.pivotX != hpx) homeView.pivotX = hpx
                if (homeView.pivotY != hpy) homeView.pivotY = hpy
            }
            // The home screen is a rounded card that expands into the full display,
            // the same optical language as opening an app on iOS.
            homeView.scaleX = frame.homeScale
            homeView.scaleY = frame.homeScale
            homeView.translationY = frame.homeLiftDp * dens
            homeView.setRevealRadius(frame.homeRadiusDp * dens)
            homeView.setSceneDim(frame.dim)
            homeView.setUnlockReveal(frame.iconCascade, frame.dockCascade, unlockOriginX, unlockOriginY)
        }
        // Keep the in-app status bar visible on lock and home screens (real system bars are hidden by immersive mode).
        statusBar.alpha = (1f - ccFadeT).coerceIn(0f, 1f)
        val nextStatusVis = if (SystemOverlayService.isRunning) View.GONE else if (ccFadeT > 0.995f) View.INVISIBLE else View.VISIBLE
        if (statusBar.visibility != nextStatusVis) statusBar.visibility = nextStatusVis
        homeBar.alpha=1f-unlockedFrac

        backdrop.updateZoomOnly(phoneShell.width, phoneShell.height, wallZoom)
        homeBackdrop.updateZoomOnly(phoneShell.width, phoneShell.height, if (cfg.homeWallpaperShared) wallZoom else 1f)
        if (clockContainer.alpha > 0.02f &&
            (pullEff > 0.5f || exp > 0.005f || lastClockShaderLift.isNaN() ||
                abs(clockLift - lastClockShaderLift) >= 0.5f || abs(wallZoom - lastClockShaderZoom) >= 0.004f)
        ) {
            lastClockShaderLift = clockLift
            lastClockShaderZoom = wallZoom
            clockView.invalidate()
        }
        val chromeRestored = anyEditStage <= 0.02f && lockOverlayAlpha > 0.02f
        val musicGeometryChanged = lastMusicGlassY.isNaN() || abs(npCard.y - lastMusicGlassY) > 0.1f ||
            lastMusicGlassScale.isNaN() || abs(npCard.scaleY - lastMusicGlassScale) > 0.0005f
        lastMusicGlassY = npCard.y
        lastMusicGlassScale = npCard.scaleY
        val needChromeShaderRefresh = springRunning || musicGeometryChanged || pullEff > 0.5f || exp > 0.005f || (chromeRestored && !lastChromeWasVisible)
        lastChromeWasVisible = chromeRestored
        if (needChromeShaderRefresh) {
            if (npCard.alpha > 0.02f) npCard.invalidate()
            if (::notificationCenter.isInitialized && notificationCenter.alpha > 0.02f) notificationCenter.invalidateCards()
            if (bottomRow.alpha > 0.02f) {
                dndPill.invalidate()
                shLeft.invalidate()
                shRight.invalidate()
            }
        }
    }

    private fun releasePullSpring() {
        val start = pullY
        if (start <= 0.5f) {
            applyPullOffset(0f)
            return
        }
        pullAnimator?.cancel()
        pullAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            addUpdateListener { a ->
                val k = a.animatedValue as Float
                val env = exp(-7f * k) * cos(10f * k)
                val v = if (k >= 0.99f) 0f else start * env
                applyPullOffset(v)
            }
            start()
        }
    }

    private fun applyWallpaperAndTheme(reRenderClock: Boolean) {
        val bmp = WallpaperEngine.getWallpaper(cfg.wall, customWallBmp)
        currentWallBmp = bmp
        wallView.setImageBitmap(bmp)

        val subj = if (cfg.depth) customSubjectBmp else null
        if (subj != null) {
            subjectView.setImageBitmap(subj)
            subjectView.visibility = View.VISIBLE
        } else {
            subjectView.visibility = View.GONE
        }

        val wallKey = if (cfg.wall == "custom") "custom:${bmp.generationId}" else cfg.wall
        val cols = adaptive.sample(wallKey, bmp, cfg)
        currentColors = cols

        val shellW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
        val shellH = max(1, phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
        backdrop.updateWallAndSubject(
            bmp, subj, cfg.depth,
            shellW, shellH,
            wallView.scaleX
        )

        applyHomeWallpaper()

        val token = ++blurRenderToken
        val depthOn = cfg.depth
        val cachedBlurred = LiquidGlassShaders.peekSoftBlurredBackdrop(bmp, subj, depthOn, shellW, shellH)
        if (cachedBlurred != null) {
            backdrop.updateBlurredBackdrop(cachedBlurred, shellW, shellH, wallView.scaleX)
        } else {
            bgExecutor.execute {
                val blurred = LiquidGlassShaders.createSoftBlurredBackdrop(bmp, subj, depthOn, shellW, shellH)
                mainHandler.post {
                    if (token == blurRenderToken && !isDestroyed) {
                        val curW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
                        val curH = max(1, phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
                        backdrop.updateBlurredBackdrop(blurred, curW, curH, wallView.scaleX)
                        if (::homeView.isInitialized) homeView.refreshGlass()
                        clockView.invalidate()
                        shLeft.invalidate()
                        shRight.invalidate()
                        if (::passcodeOverlay.isInitialized && passcodeOverlay.isOpen) {
                            passcodeOverlay.invalidate()
                            passcodeOverlay.invalidateAllKeys()
                        }
                        if (::musicLibraryOverlay.isInitialized && musicLibraryOverlay.isOpen) {
                            musicLibraryOverlay.refreshGlass()
                        }
                        if (::editorSheet.isInitialized && editorSheet.isOpen) {
                            editorSheet.refreshGlass()
                        }
                        if (::volumeCapsule.isInitialized && volumeCapsule.isShowing) {
                            volumeCapsule.invalidate()
                        }
                        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.progress > 0.01f) {
                            controlCenterOverlay.refreshGlass()
                        }
                        if (::notifShadeOverlay.isInitialized && notifShadeOverlay.progress > 0.01f) {
                            notifShadeOverlay.refreshGlass()
                        }
                    }
                }
            }
        }

        if (::controlCenterOverlay.isInitialized) {
            controlCenterOverlay.applyWallpaperPalette(bmp)
        }
        if (::notifShadeOverlay.isInitialized) {
            notifShadeOverlay.applyWallpaperPalette(bmp)
        }
        applyThemeColors(cols)

        applyToggles()
        refreshAllGlass()
        if (reRenderClock) scheduleClockRender(force = true)
    }

    /** Keep Home's glass sampling independent of lock-screen glass and depth. */
    private fun applyHomeWallpaper() {
        if (!::homeWallView.isInitialized) return
        val token = ++homeWallRenderToken
        val shared = cfg.homeWallpaperShared
        val wallId = cfg.homeWall
        val lockBmp = currentWallBmp ?: backdrop.wallBitmap ?: return
        val shellW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
        val shellH = max(1, phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
        fun install(bmp: Bitmap, subject: Bitmap?, zoom: Float) {
            homeBackdrop.updateWallAndSubject(bmp, subject, subject != null, shellW, shellH, zoom)
            if (!shared) homeWallView.setImageBitmap(bmp) else homeWallView.setImageDrawable(null)
            val cached = LiquidGlassShaders.peekSoftBlurredBackdrop(bmp, subject, subject != null, shellW, shellH)
            if (cached != null) homeBackdrop.updateBlurredBackdrop(cached, shellW, shellH, zoom)
            else bgExecutor.execute {
                val blurred = LiquidGlassShaders.createSoftBlurredBackdrop(bmp, subject, subject != null, shellW, shellH)
                mainHandler.post {
                    if (!isDestroyed && token == homeWallRenderToken) {
                        homeBackdrop.updateBlurredBackdrop(blurred, max(1, phoneShell.width), max(1, phoneShell.height), if (shared) wallView.scaleX else 1f)
                        homeView.refreshGlass()
                    }
                }
            }
            applyDepthAndLayerTransforms()
            homeView.refreshGlass()
        }
        if (shared) {
            install(lockBmp, null, wallView.scaleX)
        } else {
            // Decoding custom files and generating uncached presets never block the UI.
            bgExecutor.execute {
                val custom = if (wallId == "custom") store.loadCustomHomeWall() else null
                val bmp = WallpaperEngine.getWallpaper(wallId, custom)
                mainHandler.post {
                    if (!isDestroyed && token == homeWallRenderToken && !cfg.homeWallpaperShared && cfg.homeWall == wallId) {
                        install(bmp, null, 1f)
                    }
                }
            }
        }
    }

    private fun applyThemeColors(cols: AdaptiveColors) {
        currentColors = cols
        WallpaperInk.setTheme(cols)
        WindowInsetsControllerCompat(window,window.decorView).apply {
            isAppearanceLightStatusBars=false
            isAppearanceLightNavigationBars=cols.uiInk==Color.BLACK
        }
        if (::homeView.isInitialized) homeView.applyInk(cols.uiInk)
        clockView.colors = cols
        clockView.config = cfg
        (homeBar.background as? GradientDrawable)?.setColor(cols.uiInk)
        statusBar.applyTheme(Color.WHITE, cfg.dnd)
        npCard.applyTheme(cols.uiInk, cols.uiDim, cols.glassBg)
        if (::notificationCenter.isInitialized) notificationCenter.applyTheme(cols.uiInk, cols.uiDim, cols.glassBg)
        if (::notifShadeOverlay.isInitialized) notifShadeOverlay.applyTheme(cols.uiInk, cols.uiDim, cols.glassBg)
        if (::iosNotifBanner.isInitialized) iosNotifBanner.applyLockScreenTheme(cols.uiInk, cols.uiDim, cols.glassBg)
        if (::passcodeOverlay.isInitialized) passcodeOverlay.applyTheme(cols.uiInk)
        if (::volumeCapsule.isInitialized) volumeCapsule.applyTheme(cols.isLight, cols.uiInk)
        dndPill.applyTheme(cols.uiInk, cols.glassBg)
        shLeft.uiInk = cols.uiInk; shLeft.glassBg = cols.glassBg; shLeft.invalidate()
        shRight.uiInk = cols.uiInk; shRight.glassBg = cols.glassBg; shRight.invalidate()
        // Style fixed wallpaper-wide ink only when applying the theme, never on draw/scroll.
        listOf<View>(statusBar, npCard, dndPill).forEach { WallpaperInk.applyTextTree(it) }
        // WallpaperInk may adapt other surfaces, but status-bar glyphs must stay white on the dark band.
        statusBar.applyTheme(Color.WHITE, cfg.dnd)
        if (::notificationCenter.isInitialized) WallpaperInk.applyTextTree(notificationCenter)
        if (::notifShadeOverlay.isInitialized) WallpaperInk.applyTextTree(notifShadeOverlay)
    }

    private fun runSmartWallpaperHarmony(
        bmp: Bitmap,
        animated: Boolean = true,
        playEffect: Boolean = true,
        prevColorsOverride: AdaptiveColors? = null,
        prevConfigOverride: LockConfig? = null
    ) {
        val myToken = ++smartWallToken
        val wallKey = if (cfg.wall == "custom") "custom:${bmp.generationId}" else cfg.wall
        val startCols = prevColorsOverride ?: currentColors ?: adaptive.sample(wallKey, bmp, cfg)
        val startCfg = prevConfigOverride ?: cfg.copy()
        val analysisCfg = cfg.copy()
        val targetGlassPreset = cfg.clockGlassPreset

        bgExecutor.execute {
            val style = WallpaperThemeAI.analyze(bmp, analysisCfg, glassPreset = targetGlassPreset)
            mainHandler.post {
                if (myToken != smartWallToken || isDestroyed) return@post

                cfg.color = style.colorHex
                cfg.clockOpacity = style.clockOpacity
                cfg.innerColor = style.innerColorHex
                cfg.innerOpacity = style.innerOpacity
                cfg.innerThickness = style.innerThickness
                cfg.innerAngle = style.innerAngle
                cfg.innerFade = style.innerFade
                cfg.clockGlass = style.clockGlass
                cfg.clockRefraction = style.clockRefraction
                cfg.clockBevel = style.clockBevel
                store.save(cfg)

                val targetCols = adaptive.sample(wallKey, bmp, cfg)
                if (::editorSheet.isInitialized) editorSheet.syncFromConfig()

                smartMorphAnim?.cancel()
                smartBreathScale = 1f

                if (playEffect) {
                    val topY = clockContainer.y
                    val botY = topY + max(clockContainer.height.toFloat(), 160f * resources.displayMetrics.density)
                    harmonyAuraView.playSweep(style.paletteDots, topY, botY)
                    val badge = if (targetGlassPreset) {
                        "زجاج ${style.clockGlass}% · انكسار ${style.clockRefraction}%"
                    } else {
                        "شفافية ${style.clockOpacity}% · ظل ${style.innerAngle.roundToInt()}°"
                    }
                    harmonyPillView.showPalette(style.paletteDots, style.profileLabel, badge)
                }

                if (!animated) {
                    clockView.liveGlassModeOverride = null
                    applyThemeColors(targetCols)
                    clockView.invalidate()
                    return@post
                }

                // Keep starting look on screen for frame 0 so the transition morphs seamlessly
                val fromInnerInt = AppConstants.parseHexColor(startCfg.innerColor, Color.WHITE)
                val toInnerInt = style.innerColorInt
                val fromGlassMode = if (startCfg.clockGlassPreset) 1f else 0f
                val toGlassMode = if (cfg.clockGlassPreset) 1f else 0f
                val interpCfg = cfg.copy()
                clockView.liveGlassModeOverride = fromGlassMode
                clockView.colors = startCols
                clockView.config = startCfg.copy()
                clockView.invalidate()

                smartMorphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 440L
                    interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
                    var cancelled = false
                    addUpdateListener { a ->
                        if (myToken != smartWallToken || isDestroyed) return@addUpdateListener
                        val t = (a.animatedValue as Float).coerceIn(0f, 1f)
                        val curCols = WallpaperThemeAI.lerpAdaptiveColors(startCols, targetCols, t)
                        interpCfg.clockOpacity = (startCfg.clockOpacity + (cfg.clockOpacity - startCfg.clockOpacity) * t).roundToInt()
                        interpCfg.innerOpacity = (startCfg.innerOpacity + (cfg.innerOpacity - startCfg.innerOpacity) * t).roundToInt()
                        interpCfg.innerThickness = startCfg.innerThickness + (cfg.innerThickness - startCfg.innerThickness) * t
                        interpCfg.innerAngle = WallpaperThemeAI.lerpAngleDeg(startCfg.innerAngle, cfg.innerAngle, t)
                        interpCfg.innerFade = (startCfg.innerFade + (cfg.innerFade - startCfg.innerFade) * t).roundToInt()
                        interpCfg.clockGlass = (startCfg.clockGlass + (cfg.clockGlass - startCfg.clockGlass) * t).roundToInt()
                        interpCfg.clockRefraction = (startCfg.clockRefraction + (cfg.clockRefraction - startCfg.clockRefraction) * t).roundToInt()
                        interpCfg.clockBevel = (startCfg.clockBevel + (cfg.clockBevel - startCfg.clockBevel) * t).roundToInt()
                        interpCfg.innerColor = AppConstants.toHex(WallpaperThemeAI.lerpArgb(fromInnerInt, toInnerInt, t))

                        smartBreathScale = if (playEffect) 1f + 0.018f * kotlin.math.sin(t * kotlin.math.PI).toFloat() else 1f
                        clockView.liveGlassModeOverride = fromGlassMode + (toGlassMode - fromGlassMode) * t
                        clockView.colors = curCols
                        clockView.config = interpCfg
                        applyDepthAndLayerTransforms()
                        clockView.invalidate()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationCancel(animation: android.animation.Animator) {
                            cancelled = true
                            clockView.liveGlassModeOverride = null
                        }
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (cancelled || myToken != smartWallToken || isDestroyed) return
                            smartBreathScale = 1f
                            clockView.liveGlassModeOverride = null
                            applyThemeColors(targetCols)
                            applyDepthAndLayerTransforms()
                            clockView.invalidate()
                        }
                    })
                    start()
                }
            }
        }
    }

    private fun applyToggles() {
        npCard.visibility = if (cfg.music) View.VISIBLE else View.GONE
        if (::notificationCenter.isInitialized) {
            if (!cfg.notifications) {
                notifExpandFrac = 0f
                notificationCenter.collapseScrollIfExpanded()
                notificationCenter.visibility = View.GONE
                npCard.isClickable = true
                npCard.isFocusable = true
                updateMusicAndNotificationsLayout(animated = true)
            } else {
                val shouldPreparePos = notifHub.getItems().isNotEmpty() && !hadNotifsInLayout
                if (shouldPreparePos) updateMusicAndNotificationsLayout(animated = true)
                notificationCenter.setNotifications(notifHub.getItems(), null, null)
                if (!shouldPreparePos) updateMusicAndNotificationsLayout(animated = true)
            }
        }
        dndPill.visibility = if (cfg.dnd) View.VISIBLE else View.GONE
        subjectView.visibility = if (cfg.depth && customSubjectBmp != null) View.VISIBLE else View.GONE
        statusBar.applyTheme(Color.WHITE, cfg.dnd)
    }

    private fun computeEditorStageTarget(): Pair<Float, Float> {
        val dens = resources.displayMetrics.density
        val artClock = clockView.activeArtifact
        val inkTopPx = ((artClock?.inkTopDp ?: 18f) * dens) * max(0.35f, clockView.scaleY)
        val shellHPx = (phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val sheetHPx = if (::editorSheet.isInitialized) editorSheet.currentSheetHeightPx().toFloat() else shellHPx * 0.44f
        val stageTop = safeTopPx + 30f * dens
        val stageBot = max(stageTop + 110f * dens, shellHPx - sheetHPx - safeBottomPx - 18f * dens)
        val stageH = max(90f * dens, stageBot - stageTop)

        val rawViewH = (artClock?.hDp ?: 210f) * dens
        val inkBotInCont = ((artClock?.inkBottomDp ?: max(48f, rawViewH / dens - 18f)) * dens) * max(0.35f, clockView.scaleY)
        val inkH = max(40f * dens, inkBotInCont - inkTopPx)
        val rawViewW = (artClock?.wDp ?: 260f) * dens
        val inkW = max(60f * dens, (((artClock?.inkRightDp ?: (rawViewW / dens - 18f)) - (artClock?.inkLeftDp ?: 18f)) * dens) * max(0.35f, clockView.scaleX))
        val maxStageW = max(140f * dens, (phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - 32f * dens)

        val fit = min(1f, min((stageH * 0.92f) / inkH, maxStageW / inkW)).coerceIn(0.45f, 1f)
        val clockNaturalTop = safeTopPx + ((28f + cfg.clockY) * dens)
        val natInkTop = clockNaturalTop + inkTopPx
        val scaledInkH = inkH * fit
        val clampedInkTop = natInkTop.coerceIn(stageTop, max(stageTop, stageBot - scaledInkH))
        return (clampedInkTop - natInkTop) to fit
    }

    private fun glideEditorStageToLatest() {
        val (targetY, targetFit) = computeEditorStageTarget()
        val startY = stageCurOffsetY
        val startFit = stageCurFit
        if (abs(targetY - startY) < 1f && abs(targetFit - startFit) < 0.004f) {
            stageGlideAnim?.cancel()
            stageCurOffsetY = targetY
            stageCurFit = targetFit
            applyDepthAndLayerTransforms()
            return
        }
        stageGlideAnim?.cancel()
        stageGlideAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener { a ->
                val t = (a.animatedValue as Float).coerceIn(0f, 1f)
                stageCurOffsetY = startY + (targetY - startY) * t
                stageCurFit = startFit + (targetFit - startFit) * t
                applyDepthAndLayerTransforms()
                clockView.invalidate()
                if (clockGhostView.visibility == View.VISIBLE) clockGhostView.invalidate()
            }
            start()
        }
    }

    private fun refreshAllGlass() {
        clockView.invalidate()
        if (::homeView.isInitialized) homeView.refreshGlass()
        if (::updateBanner.isInitialized && updateBanner.visibility == View.VISIBLE) updateBanner.invalidate()
        if (::iosNotifBanner.isInitialized && iosNotifBanner.visibility == View.VISIBLE) iosNotifBanner.refreshGlass()
        if (::clockGhostView.isInitialized && clockGhostView.visibility == View.VISIBLE) {
            clockGhostView.invalidate()
        }
        npCard.invalidate()
        if (::notificationCenter.isInitialized) notificationCenter.invalidateCards()
        dndPill.invalidate()
        shLeft.invalidate()
        shRight.invalidate()
        if (::editorSheet.isInitialized && editorSheet.isOpen) editorSheet.refreshGlass()
        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.progress > 0.01f) {
            controlCenterOverlay.refreshGlass()
        }
        if (::notifShadeOverlay.isInitialized && notifShadeOverlay.progress > 0.01f) {
            notifShadeOverlay.refreshGlass()
        }
    }

    private fun estimatedShellWidthDp(): Float {
        val dens = resources.displayMetrics.density
        val measured = phoneShell.width
        if (measured > 0) return measured / dens
        val screenWDp = resources.displayMetrics.widthPixels / dens
        val screenHDp = resources.displayMetrics.heightPixels / dens
        return if (screenWDp >= 560f && screenHDp >= 600f &&
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        ) 430f else screenWDp
    }

    private fun computeClockLimitsDp(): Pair<Float, Float> {
        val dens = resources.displayMetrics.density
        val hostW = estimatedShellWidthDp().coerceAtLeast(320f)
        val hostH = (phoneShell.height.takeIf { it > 0 }?.div(dens) ?: (resources.displayMetrics.heightPixels / dens)).coerceAtLeast(480f)
        val shellHPx = (phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val minInkTopPx = safeTopPx + 30f * dens
        val clockGapPx = 10f * dens
        val cardGapPx = 8f * dens
        val items = if (::notificationCenter.isInitialized) notifHub.getItems() else emptyList()
        val showNotifs = ::notificationCenter.isInitialized && cfg.notifications && items.isNotEmpty()
        // Reserve the full fixed-height lock-screen deck so the clock never collides with it.
        val notifNeedPx = if (showNotifs) NotificationBodyText.lockScreenStackHeightPx(resources, items.size).toFloat() else 0f
        val shortcutsTopPx = shellHPx - (safeBottomPx + 84f * dens)
        val npActualHPx = (npCard.height.takeIf { it > 0 } ?: (110f * dens).roundToInt()).toFloat()
        val npBaseBotPx = shellHPx - (safeBottomPx + 94f * dens)

        val obstaclePx = when {
            cfg.music && showNotifs -> shortcutsTopPx - notifNeedPx - cardGapPx - npActualHPx - clockGapPx
            cfg.music -> npBaseBotPx - npActualHPx - clockGapPx
            showNotifs -> shortcutsTopPx - notifNeedPx - clockGapPx
            else -> shellHPx - (safeBottomPx + 96f * dens)
        }
        val maxW = max(140f, hostW - 16f - 36f)
        val maxTextH = max(92f, min((obstaclePx - minInkTopPx) / dens, hostH * 0.74f))
        return maxW to maxTextH
    }

    private var clockRenderDeferredWhileUnlocked = false

    private fun scheduleClockRender(force: Boolean) {
        // Defer non-forced lock-screen C++ clock field renders (~177ms + ~5MB GPU cache spike)
        // while the user is actively on the unlocked Home screen with the lock editor closed.
        val editorOpen = ::editorSheet.isInitialized && editorSheet.isOpen
        val transitioning = unlockDriver.isRunning || unlockDriver.isDragging
        if (!force && isUnlocked && !editorOpen && !transitioning) {
            clockRenderDeferredWhileUnlocked = true
            return
        }
        clockRenderDeferredWhileUnlocked = false
        val hostW = estimatedShellWidthDp()
        val (_, maxTextH) = computeClockLimitsDp()
        val art = clockView.activeArtifact
        val padEstimate = art?.padDp ?: 52f
        val maxStretchH = max(120f, maxTextH + padEstimate)
        clockView.scheduleRender(cfg, hostW, maxStretchH, force)
    }

    private fun updateDateLabel() {
        if (::homeView.isInitialized) homeView.refreshGlass()
        val cal = Calendar.getInstance()
        if (::notifShadeOverlay.isInitialized) {
            val timeStr = SimpleDateFormat("h:mm", Locale.US).format(cal.time)
            val amPmStr = if (cal.get(Calendar.AM_PM) == Calendar.PM) "م" else "ص"
            val fullDate = SimpleDateFormat("EEEE، d MMMM", Locale("ar")).format(cal.time)
            notifShadeOverlay.updateClockAndDate(timeStr, fullDate, amPmStr)
        }
    }

    private fun scheduleMinuteTicker() {
        minuteTickRunnable?.let { mainHandler.removeCallbacks(it) }
        val cal = Calendar.getInstance()
        val delayMs = (60 - cal.get(Calendar.SECOND)) * 1000L - cal.get(Calendar.MILLISECOND) + 30L
        minuteTickRunnable = Runnable {
            updateDateLabel()
            scheduleClockRender(force = false)
            scheduleMinuteTicker()
        }
        mainHandler.postDelayed(minuteTickRunnable!!, max(500L, delayMs))
    }

    private fun setFlashlight(on: Boolean) {
        flashBurstTimer?.let { mainHandler.removeCallbacks(it) }
        flashOn = on
        shLeft.isActive = on
        flashOverlay.visibility = View.GONE
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            for (id in cm.cameraIdList) {
                val hasFlash = cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    cm.setTorchMode(id, on)
                    break
                }
            }
        } catch (_: Throwable) {}
        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
            controlCenterOverlay.refreshTileStates()
        }
    }

    private fun openControlCenter() {
        if (!::controlCenterOverlay.isInitialized) return
        if (editorSheet.isOpen || musicLibraryOverlay.isOpen || passcodeOverlay.isOpen) return
        if (::notifShadeOverlay.isInitialized && notifShadeOverlay.isOpen) notifShadeOverlay.closeImmediate()
        cancelActivePullForPasscode()
        if (resizeOverlay.isOpen) resizeOverlay.close()
        if (::volumeCapsule.isInitialized && volumeCapsule.isExpanded) volumeCapsule.collapseToCompact()
        haptic("pop")
        controlCenterOverlay.openAnimated()
    }

    private fun openNotificationShade() {
        if (!::notifShadeOverlay.isInitialized) return
        if (editorSheet.isOpen || musicLibraryOverlay.isOpen || passcodeOverlay.isOpen) return
        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) controlCenterOverlay.closeImmediate()
        cancelActivePullForPasscode()
        if (resizeOverlay.isOpen) resizeOverlay.close()
        if (::volumeCapsule.isInitialized && volumeCapsule.isExpanded) volumeCapsule.collapseToCompact()
        haptic("pop")
        notifShadeOverlay.openAnimated()
    }

    private fun updateEyeComfortOverlay(on: Boolean, strength: Float) {
        if (!::eyeComfortOverlay.isInitialized) return
        if (!on || strength <= 0.01f) {
            eyeComfortOverlay.animate().cancel()
            eyeComfortOverlay.animate().alpha(0f).setDuration(240L).withEndAction {
                if (!controlBridge.eyeComfortOn) eyeComfortOverlay.visibility = View.GONE
            }.start()
        } else {
            val a = (strength.coerceIn(0f, 1f) * 86f).roundToInt().coerceIn(8, 96)
            eyeComfortOverlay.setBackgroundColor(Color.argb(a, 255, 162, 46))
            if (eyeComfortOverlay.visibility != View.VISIBLE) {
                eyeComfortOverlay.alpha = 0f
                eyeComfortOverlay.visibility = View.VISIBLE
            }
            eyeComfortOverlay.animate().cancel()
            eyeComfortOverlay.animate().alpha(1f).setDuration(240L).start()
        }
    }

    private fun openPhoneCameraApp() {
        if (::resizeOverlay.isInitialized && resizeOverlay.isOpen) resizeOverlay.close()
        if (flashOn) setFlashlight(false)
        val pm = packageManager

        fun findBestCameraIntent(action: String): Intent? {
            val probe = Intent(action)
            val resolved = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.resolveActivity(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
                }
            } catch (_: Throwable) { null }
            val resolvedPkg = resolved?.activityInfo?.packageName
            if (resolved?.activityInfo != null &&
                resolvedPkg != null &&
                resolvedPkg != "android" &&
                !resolved.activityInfo.name.contains("ResolverActivity")
            ) {
                return Intent(action).apply {
                    setClassName(resolvedPkg, resolved.activityInfo.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val list = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
                }
            } catch (_: Throwable) {
                emptyList()
            }
            if (list.isEmpty()) return null
            val sysMatch = list.firstOrNull { ri ->
                val flags = ri.activityInfo?.applicationInfo?.flags ?: 0
                (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            } ?: list.first()
            return Intent(action).apply {
                setClassName(sysMatch.activityInfo.packageName, sysMatch.activityInfo.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val actions = arrayOf(
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA,
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
            MediaStore.ACTION_IMAGE_CAPTURE
        )
        for (act in actions) {
            val intent = findBestCameraIntent(act) ?: continue
            try {
                startActivity(intent)
                return
            } catch (_: Throwable) {}
        }

        val knownPackages = arrayOf(
            "com.sec.android.app.camera",
            "com.android.camera",
            "com.android.camera2",
            "com.google.android.GoogleCamera",
            "com.miui.camera",
            "com.oplus.camera",
            "com.oppo.camera",
            "com.huawei.camera",
            "com.hihonor.camera",
            "com.oneplus.camera",
            "com.motorola.camera3",
            "com.sonyericsson.android.camera",
            "org.lineageos.aperture"
        )
        for (pkg in knownPackages) {
            val launch = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null } ?: continue
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(launch)
                return
            } catch (_: Throwable) {}
        }

        try {
            startActivity(
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
            showToast("لم يتم العثور على تطبيق الكاميرا في الهاتف")
        }
    }

    private fun haptic(kind: String) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                val (ms, amp) = when (kind) {
                    "heavy" -> 22L to 210
                    "shutter" -> 18L to 180
                    "pop" -> 10L to 130
                    else -> 8L to 90
                }
                vib.vibrate(VibrationEffect.createOneShot(ms, amp))
                return
            }
        } catch (_: Throwable) {}
        rootFrame.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun showToast(msg: String) {
        toastTimer?.let { mainHandler.removeCallbacks(it) }
        toastView.text = msg
        toastView.visibility = View.VISIBLE
        toastView.animate().cancel()
        toastView.animate().alpha(1f).setDuration(180L).start()
        toastTimer = Runnable {
            toastView.animate().alpha(0f).setDuration(240L).withEndAction {
                toastView.visibility = View.GONE
            }.start()
        }.also { mainHandler.postDelayed(it, 1900L) }
    }

    /**
     * The unlock scene is one continuous spring: drag, release, lock and screen-off all
     * sample the same [UnlockMotion] curve, so a reversed gesture rewinds the same scene
     * instead of cross-fading two independent animations.
     */
    private fun applyUnlockFrame(frame: UnlockFrame) {
        unlockFrame = frame
        unlockedFrac = frame.progress
        applyDepthAndLayerTransforms()
    }

    private fun onUnlockSettled(unlocked: Boolean) {
        unlockCommitHaptic = false
        if (isUnlocked != unlocked) setUnlockedState(unlocked)
        if (!::homeView.isInitialized) return
        if (unlocked) {
            haptic("pop")
            if (entranceArmed) {
                entranceArmed = false
                homeView.playEntrance(unlockOriginX, unlockOriginY)
            }
        } else {
            entranceArmed = false
            homeView.cancelEntrance()
        }
    }

    /** State only: never starts a second animation on top of the running spring. */
    private fun setUnlockedState(unlocked: Boolean, silent: Boolean = false) {
        isUnlocked = unlocked
        if (!unlocked && ::iosNotifBanner.isInitialized) {
            iosNotifBanner.dismiss(animated = false)
        }
        if (unlocked) {
            perf.recordInteraction("unlock", "to_home")
        } else {
            perf.setHomeContext(scene = "lock", editing = false, jiggling = false, paging = false, dragging = false, resizing = false)
            perf.recordInteraction("lock", "to_lock")
        }
        if (::homeView.isInitialized) {
            homeView.setActive(unlocked)
            if (unlocked) {
                // Compile the AGSL programs and lens geometry before the first
                // visible frame; otherwise the very first glass draw lands inside
                // the transition and reads as a stutter.
                homeView.prepareUnlockReveal()
                homeView.revealFromUnlock()
                entranceArmed = true
                // Refresh banner refraction once unlock entrance settles if a notice is visible.
                homeView.postDelayed({
                    if (isUnlocked && ::iosNotifBanner.isInitialized && iosNotifBanner.isBannerVisible) {
                        iosNotifBanner.notifyBackdropChanged(forceImmediate = true)
                    }
                }, 260L)
            }
        }
        if (unlocked && ::resizeOverlay.isInitialized && resizeOverlay.isOpen) {
            resizeOverlay.close()
        }
        if (unlocked && ::notificationCenter.isInitialized && notificationCenter.expandFrac > 0.05f) {
            notificationCenter.collapseScrollIfExpanded()
        }
        if (!unlocked) {
            ensureLockClockHealthy(forceRender = clockRenderDeferredWhileUnlocked)
            if (::passcodeOverlay.isInitialized) passcodeOverlay.resetToClosedState(notify = false)
            passcodeProgress = 0f
            if (!silent) {
                haptic("tick")
            }
        }
        // Re-apply the current scene immediately so the freshly armed cascade never
        // shows one frame of fully opaque icons.
        applyDepthAndLayerTransforms()
    }

    /** Immediate state snap (used on screen-off so lock clock/chrome are already visible at alpha=1 on wake). */
    private fun snapUnlocked(unlocked: Boolean) {
        setUnlockedState(unlocked, silent = !unlocked)
        unlockDriver.snapTo(if (unlocked) 1f else 0f)
    }

    // v1.9.100: the user's own password again — no fingerprint, no system prompt — but with a
    // real attempt budget (4 wrong entries → 30 s), persisted so a restart does not reset it.
    private val lockPrefs by lazy { getSharedPreferences("oclock_lock", android.content.Context.MODE_PRIVATE) }

    private fun attemptsNow(): Int = lockPrefs.getInt("fails", 0)
    private fun lockedUntilNow(): Long = lockPrefs.getLong("until", 0L)

    private fun saveAttempts(failures: Int, lockedUntil: Long) {
        lockPrefs.edit().putInt("fails", failures).putLong("until", lockedUntil).apply()
    }

    /** ms left in the cooldown, 0 when the entry is allowed. */
    private fun cooldownLeftMs(): Long {
        val left = lockedUntilNow() - android.os.SystemClock.elapsedRealtime()
        return left.coerceAtLeast(0L)
    }

    private fun announceCooldownIfNeeded(): Boolean {
        val left = cooldownLeftMs()
        if (left <= 0L) return false
        val secs = PasscodeAttemptPolicy.remainingSeconds(android.os.SystemClock.elapsedRealtime(), lockedUntilNow())
        showToast("محاولات كثيرة — انتظر $secs ثانية")
        return true
    }

    private fun onWrongPasscode() {
        val st = PasscodeAttemptPolicy.afterFailure(attemptsNow(), android.os.SystemClock.elapsedRealtime())
        saveAttempts(st.failures, st.lockedUntil)
        if (st.lockedUntil > 0L) {
            showToast("4 محاولات خاطئة — القفل متوقف 30 ثانية")
            passcodeOverlay.closeAnimated()
            return
        }
        val left = PasscodeAttemptPolicy.attemptsLeft(st.failures)
        showToast("كلمة المرور غير صحيحة — متبقي $left محاولات")
    }

    private fun setUnlocked(unlocked: Boolean) {
        if (isUnlocked == unlocked && !unlockDriver.isRunning && !unlockDriver.isDragging) {
            unlockDriver.snapTo(if (unlocked) 1f else 0f)
            return
        }
        setUnlockedState(unlocked)
        // Reuse the spring's current progress and momentum when the state is retargeted
        // mid-flight (screen off while unlocking, PIN dismissed while settling, ...).
        unlockDriver.animateTo(if (unlocked) 1f else 0f)
    }

    private fun previewUnlockGate(progress: Float) {
        if (cfg.passcodeEnabled) {
            passcodeOverlay.setInteractiveProgress(progress)
            return
        }
        // No PIN: the lock chrome, wallpaper and home all follow the finger live.
        if (progress > 0.02f && ::homeView.isInitialized) homeView.prepareUnlockReveal()
        unlockDriver.preview(progress)
        val ready = progress >= UnlockMotion.COMMIT_PROGRESS
        if (ready != unlockCommitHaptic) {
            unlockCommitHaptic = ready
            if (ready) haptic("tick")
        }
    }
    private fun openUnlockGate(velocity: Float) {
        // v1.9.100: the user's password sheet, never a bare swipe; 4 wrong entries stop the entry
        // for 30 seconds before the sheet is even shown again.
        if (!cfg.passcodeEnabled) {
            setUnlocked(true)
            return
        }
        if (announceCooldownIfNeeded()) {
            unlockDriver.snapTo(0f)
            return
        }
        passcodeOverlay.openAnimated(velocity)
    }
    private fun settleUnlockGate(velocity: Float, distance: Float) {
        if (cfg.passcodeEnabled) {
            if (announceCooldownIfNeeded()) {
                unlockDriver.snapTo(0f)
                return
            }
            passcodeOverlay.settleInteractive(velocity, distance)
            return
        }
        // Release keeps the gesture's momentum, so a flick from 5% still unlocks.
        unlockDriver.release(velocity, distance, resources.displayMetrics.density)
    }

    private fun isPointInView(v: View, rawX: Float, rawY: Float, padPx: Float = 0f): Boolean {
        if (v.visibility != View.VISIBLE || v.alpha <= 0.05f || v.width <= 0 || v.height <= 0) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return rawX >= loc[0] - padPx && rawX <= loc[0] + v.width + padPx &&
            rawY >= loc[1] - padPx && rawY <= loc[1] + v.height + padPx
    }

    private fun isEligibleForUnlockSwipe(rawX: Float, rawY: Float): Boolean {
        val dens = resources.displayMetrics.density
        if (isWallOrClockPulling && pullAnimator?.isRunning != true && pullY <= 0.5f && !wallView.isPressed && !clockView.isPressed) {
            isWallOrClockPulling = false
        }
        if (isWallOrClockPulling || pullY > 6f * dens) return false
        val hasVisibleNotifs = ::notificationCenter.isInitialized &&
            notificationCenter.visibility == View.VISIBLE &&
            notificationCenter.displayedCount() > 0
        if (hasVisibleNotifs && notifExpandFrac > 0.04f) return false
        if (::notificationCenter.isInitialized && notificationCenter.isActivelyInteracting()) return false
        if (isPointInView(shLeft, rawX, rawY, 4f * dens)) return false
        if (isPointInView(shRight, rawX, rawY, 4f * dens)) return false
        if (::volumeCapsule.isInitialized && volumeCapsule.containsScreenTouch(rawX, rawY)) return false
        if (cfg.music && npCard.isTouchInScrubBar(rawX, rawY)) return false
        if (cfg.notifications && ::notificationCenter.isInitialized &&
            notificationCenter.isPointInsideInteractiveDeck(rawX, rawY)
        ) {
            return false
        }
        return true
    }

    private fun isEligibleTopSidePull(rawX: Float, rawY: Float, wantLeft: Boolean): Boolean {
        if (!::controlCenterOverlay.isInitialized || controlCenterOverlay.isOpen) return false
        if (!::notifShadeOverlay.isInitialized || notifShadeOverlay.isOpen) return false
        if (editorSheet.isOpen || musicLibraryOverlay.isOpen || passcodeOverlay.isOpen) return false
        val dens = resources.displayMetrics.density
        val shellLoc = IntArray(2)
        phoneShell.getLocationOnScreen(shellLoc)
        val localX = rawX - shellLoc[0]
        val localY = rawY - shellLoc[1]
        val shellW = max(1f, phoneShell.width.toFloat())
        val shellH = max(1f, phoneShell.height.toFloat())
        val inSide = if (wantLeft) localX < shellW * 0.50f else localX >= shellW * 0.50f
        if (!inSide) return false
        if (isUnlocked) return localY <= safeTopPx + 44f * dens
        if (localY <= safeTopPx + 148f * dens) return true
        return localY <= shellH * 0.52f &&
            !isPointInView(clockContainer, rawX, rawY, 10f * dens) &&
            !isPointInView(npCard, rawX, rawY) &&
            !isPointInView(notificationCenter, rawX, rawY)
    }

    // LEFT side opens Control Center; RIGHT side opens Liquid Glass Notifications Shade
    private fun isEligibleForControlCenterPull(rawX: Float, rawY: Float): Boolean =
        isEligibleTopSidePull(rawX, rawY, wantLeft = true)

    private fun isEligibleForNotifShadePull(rawX: Float, rawY: Float): Boolean =
        isEligibleTopSidePull(rawX, rawY, wantLeft = false)

    private inner class UnlockSwipeShell(context: Context) : FrameLayout(context) {
        private val dens = resources.displayMetrics.density
        private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downX = 0f
        private var downY = 0f
        private var startSwipeY = 0f
        private var eligible = false
        private var swipingUp = false
        private var ccEligible = false
        private var nsEligible = false
        private var pullingControlCenter = false
        private var pullingNotifShade = false
        private var ccStartPullY = 0f
        private var vt: VelocityTracker? = null
        private var bannerSceneRecorder: Any? = null
        private var inBannerSceneDispatchDraw = false
        private var bannerSceneDirty = true
        private var bannerSceneW = 0
        private var bannerSceneH = 0
        private var bannerBandGen = 1
        private val tmpBannerBand = FloatArray(2)

        fun markBannerSceneDirty(bandAffected: Boolean = true) {
            bannerSceneDirty = true
            if (bandAffected) bannerBandGen++
        }

        fun releaseBannerSceneNode() {
            bannerSceneDirty = true
            bannerSceneW = 0
            bannerSceneH = 0
            bannerBandGen++
            if (Build.VERSION.SDK_INT >= 33) {
                (bannerSceneRecorder as? ShellBannerSceneRecorder)?.discard()
            }
            if (::iosNotifBanner.isInitialized) iosNotifBanner.clearLiveSceneNode()
            invalidate()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (changed || (right - left) != bannerSceneW || (bottom - top) != bannerSceneH) {
                bannerSceneDirty = true
                bannerBandGen++
            }
        }

        override fun onViewAdded(child: View?) {
            super.onViewAdded(child)
            if (!::iosNotifBanner.isInitialized || child !== iosNotifBanner) {
                bannerSceneDirty = true
                bannerBandGen++
            }
        }

        override fun onViewRemoved(child: View?) {
            super.onViewRemoved(child)
            if (!::iosNotifBanner.isInitialized || child !== iosNotifBanner) {
                bannerSceneDirty = true
                bannerBandGen++
            }
        }

        override fun invalidate() {
            if (!inBannerSceneDispatchDraw) bannerSceneDirty = true
            super.invalidate()
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (Build.VERSION.SDK_INT >= 33 &&
                canvas.isHardwareAccelerated &&
                isUnlocked &&
                ::iosNotifBanner.isInitialized &&
                iosNotifBanner.visibility == VISIBLE &&
                width > 0 && height > 0
            ) {
                val recorder = (bannerSceneRecorder as? ShellBannerSceneRecorder)
                    ?: ShellBannerSceneRecorder().also { bannerSceneRecorder = it }
                inBannerSceneDispatchDraw = true
                try {
                    val dt = drawingTime
                    val sizeChanged = width != bannerSceneW || height != bannerSceneH
                    if (bannerSceneDirty || sizeChanged || !recorder.hasDisplayList()) {
                        val rec = recorder.begin(width, height)
                        try {
                            for (i in 0 until childCount) {
                                val child = getChildAt(i)
                                if (child === iosNotifBanner || (child.visibility != VISIBLE && child.animation == null)) continue
                                drawChild(rec, child, dt)
                            }
                        } finally {
                            recorder.end()
                        }
                        bannerSceneDirty = false
                        bannerSceneW = width
                        bannerSceneH = height
                        if (sizeChanged) bannerBandGen++
                    }
                    iosNotifBanner.setLiveSceneNode(recorder.node, width, height)
                    iosNotifBanner.setLiveSceneGeneration(bannerBandGen)
                    recorder.enableZ(canvas)
                    try {
                        recorder.drawScene(canvas)
                        drawChild(canvas, iosNotifBanner, dt)
                    } finally {
                        recorder.disableZ(canvas)
                    }
                } finally {
                    inBannerSceneDispatchDraw = false
                }
                return
            }
            if (Build.VERSION.SDK_INT >= 33 && bannerSceneRecorder != null) {
                (bannerSceneRecorder as? ShellBannerSceneRecorder)?.discard()
                bannerSceneDirty = true
                bannerSceneW = 0
                bannerSceneH = 0
                if (::iosNotifBanner.isInitialized && iosNotifBanner.hasLiveSceneNode()) {
                    iosNotifBanner.clearLiveSceneNode()
                }
            }
            super.dispatchDraw(canvas)
        }

        override fun onDescendantInvalidated(child: View, target: View) {
            super.onDescendantInvalidated(child, target)
            if (inBannerSceneDispatchDraw) return
            if (!::iosNotifBanner.isInitialized || child === iosNotifBanner) return
            bannerSceneDirty = true
            if (Build.VERSION.SDK_INT < 33 ||
                !isUnlocked ||
                iosNotifBanner.visibility != VISIBLE
            ) return
            if (targetOverlapsBannerBand(target)) {
                bannerBandGen++
                if (!iosNotifBanner.isLiveSceneRefreshPending()) {
                    iosNotifBanner.noteLiveSceneDirty()
                }
            }
        }

        private fun targetOverlapsBannerBand(target: View): Boolean {
            if (target === this || target === wallView ||
                (::homeView.isInitialized && target === homeView) ||
                target is HomeWorkspacePager || target is ScrollView
            ) return true
            if (!iosNotifBanner.getCardScreenBandY(tmpBannerBand)) return true
            val margin = 48f * dens
            val bandTop = tmpBannerBand[0] - margin
            val bandBot = tmpBannerBand[1] + margin
            var topY = 0f
            var scaleAcc = 1f
            var v: View? = target
            while (v != null && v !== this) {
                val vsy = v.scaleY
                topY = (topY - v.pivotY) * vsy + v.pivotY + v.top + v.translationY
                scaleAcc *= vsy
                val p = v.parent as? View
                if (p != null) topY -= p.scrollY
                v = p
            }
            if (v !== this) return true
            val h = target.height * abs(scaleAcc)
            return topY <= bandBot && topY + h >= bandTop
        }

        private fun trackRaw(ev: MotionEvent) {
            val copy = MotionEvent.obtain(ev)
            copy.offsetLocation(ev.rawX - ev.x, ev.rawY - ev.y)
            vt?.addMovement(copy)
            copy.recycle()
        }

        private fun resetTouchFlags() {
            vt?.recycle()
            vt = null
            swipingUp = false
            eligible = false
            ccEligible = false
            nsEligible = false
            pullingControlCenter = false
            pullingNotifShade = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
                ::volumeCapsule.isInitialized && volumeCapsule.isExpanded &&
                !volumeCapsule.containsScreenTouch(ev.rawX, ev.rawY)
            ) {
                volumeCapsule.collapseToCompact()
            }
            if (::passcodeOverlay.isInitialized && (passcodeOverlay.isOpen || passcodeProgress > 0.01f)) {
                if (isWallOrClockPulling || pullY > 0.5f || pullAnimator?.isRunning == true) {
                    cancelActivePullForPasscode()
                    applyDepthAndLayerTransforms()
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (editorSheet.isOpen ||
                musicLibraryOverlay.isOpen || passcodeOverlay.isOpen ||
                (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) ||
                (::notifShadeOverlay.isInitialized && notifShadeOverlay.isOpen)
            ) {
                if (swipingUp || eligible || ccEligible || nsEligible || pullingControlCenter || pullingNotifShade) {
                    resetTouchFlags()
                }
                return false
            }
            val canPasscodeSwipe = !isUnlocked
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    // The home cascade radiates from where the finger actually landed.
                    unlockOriginX = ev.rawX
                    unlockOriginY = ev.rawY
                    startSwipeY = ev.rawY
                    ccStartPullY = ev.rawY
                    swipingUp = false
                    pullingControlCenter = false
                    pullingNotifShade = false
                    ccEligible = isEligibleForControlCenterPull(ev.rawX, ev.rawY)
                    nsEligible = !ccEligible && isEligibleForNotifShadePull(ev.rawX, ev.rawY)
                    eligible = canPasscodeSwipe &&
                        !(resizeOverlay.isOpen && isPointInView(resizeOverlay, ev.rawX, ev.rawY, 16f * dens)) &&
                        isEligibleForUnlockSwipe(ev.rawX, ev.rawY)
                    vt?.recycle()
                    vt = if (eligible || ccEligible || nsEligible) VelocityTracker.obtain().also { trackRaw(ev) } else null
                    return false
                }
                MotionEvent.ACTION_POINTER_DOWN -> return false
                MotionEvent.ACTION_MOVE -> {
                    if (!eligible && !ccEligible && !nsEligible) return false
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx < 0) return false
                    trackRaw(ev)
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    val dx = curRawX - downX
                    val dy = curRawY - downY

                    if (ccEligible && dy > slop * 0.85f && dy > abs(dx) * 1.05f) {
                        pullingControlCenter = true
                        ccStartPullY = downY + slop * 0.35f
                        eligible = false
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                        val travel = max(200f * dens, height * 0.34f)
                        val p = ((curRawY - ccStartPullY) / travel).coerceIn(0.01f, 1.04f)
                        controlCenterOverlay.setInteractiveProgress(p)
                        return true
                    }

                    if (nsEligible && dy > slop * 0.85f && dy > abs(dx) * 1.05f) {
                        pullingNotifShade = true
                        ccStartPullY = downY + slop * 0.35f
                        eligible = false
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                        val travel = max(200f * dens, height * 0.34f)
                        val p = ((curRawY - ccStartPullY) / travel).coerceIn(0.01f, 1.04f)
                        notifShadeOverlay.setInteractiveProgress(p)
                        return true
                    }

                    if (!eligible) return false
                    if (isWallOrClockPulling || pullY > 6f * dens) {
                        eligible = false
                        return false
                    }
                    if (-dy > slop && -dy > abs(dx) * 1.12f) {
                        swipingUp = true
                        startSwipeY = downY + slop * 0.35f
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                        val travel = max(220f * dens, height * 0.42f)
                        val p = ((startSwipeY - curRawY) / travel).coerceIn(0.01f, 1f)
                        previewUnlockGate(p)
                        return true
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (ev.getPointerId(ev.actionIndex) == activePointerId) {
                        resetTouchFlags()
                    }
                    return false
                }
                MotionEvent.ACTION_UP -> {
                    if (eligible) {
                        val idx = ev.findPointerIndex(activePointerId).let { if (it >= 0) it else 0 }
                        val curRawX = ptrRawX(ev, idx)
                        val curRawY = ptrRawY(ev, idx)
                        trackRaw(ev)
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        val netDy = curRawY - downY
                        val netDx = curRawX - downX
                        resetTouchFlags()
                        if (!isWallOrClockPulling && pullY <= 6f * dens &&
                            -vy > 280f * dens && -netDy > 12f * dens && abs(netDy) > abs(netDx) * 1.15f
                        ) {
                            cancelActivePullForPasscode()
                            openUnlockGate(vy)
                            return true
                        }
                    } else {
                        resetTouchFlags()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    resetTouchFlags()
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val canPasscodeSwipe = !isUnlocked
            if (!canPasscodeSwipe && !ccEligible && !nsEligible && !pullingControlCenter && !pullingNotifShade) {
                return super.onTouchEvent(ev)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = ev.getPointerId(0)
                    downX = ev.rawX
                    downY = ev.rawY
                    // The home cascade radiates from where the finger actually landed.
                    unlockOriginX = ev.rawX
                    unlockOriginY = ev.rawY
                    startSwipeY = ev.rawY
                    ccStartPullY = ev.rawY
                    swipingUp = false
                    pullingControlCenter = false
                    pullingNotifShade = false
                    ccEligible = isEligibleForControlCenterPull(ev.rawX, ev.rawY)
                    nsEligible = !ccEligible && isEligibleForNotifShadePull(ev.rawX, ev.rawY)
                    eligible = canPasscodeSwipe && isEligibleForUnlockSwipe(ev.rawX, ev.rawY)
                    vt?.recycle()
                    vt = if (eligible || ccEligible || nsEligible) VelocityTracker.obtain().also { trackRaw(ev) } else null
                    return eligible || ccEligible || nsEligible
                }
                MotionEvent.ACTION_POINTER_DOWN -> return eligible || ccEligible || nsEligible
                MotionEvent.ACTION_MOVE -> {
                    if (!eligible && !ccEligible && !nsEligible && !pullingControlCenter && !pullingNotifShade) return false
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx < 0) return true
                    trackRaw(ev)
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    val dx = curRawX - downX
                    val dy = curRawY - downY

                    if (ccEligible && !pullingControlCenter && dy > slop * 0.85f && dy > abs(dx) * 1.05f) {
                        pullingControlCenter = true
                        ccStartPullY = downY + slop * 0.35f
                        eligible = false
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                    }
                    if (pullingControlCenter) {
                        val travel = max(200f * dens, height * 0.34f)
                        val p = ((curRawY - ccStartPullY) / travel).coerceIn(0f, 1.04f)
                        controlCenterOverlay.setInteractiveProgress(p)
                        return true
                    }

                    if (nsEligible && !pullingNotifShade && dy > slop * 0.85f && dy > abs(dx) * 1.05f) {
                        pullingNotifShade = true
                        ccStartPullY = downY + slop * 0.35f
                        eligible = false
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                    }
                    if (pullingNotifShade) {
                        val travel = max(200f * dens, height * 0.34f)
                        val p = ((curRawY - ccStartPullY) / travel).coerceIn(0f, 1.04f)
                        notifShadeOverlay.setInteractiveProgress(p)
                        return true
                    }

                    if (!eligible) return ccEligible || nsEligible
                    if (!swipingUp && -dy > slop && -dy > abs(dx) * 1.12f) {
                        if (isWallOrClockPulling || pullY > 6f * dens) {
                            eligible = false
                            vt?.recycle()
                            vt = null
                            activePointerId = MotionEvent.INVALID_POINTER_ID
                            return false
                        }
                        swipingUp = true
                        startSwipeY = downY + slop * 0.35f
                        cancelActivePullForPasscode()
                        if (resizeOverlay.isOpen) resizeOverlay.close()
                    }
                    if (swipingUp) {
                        val travel = max(220f * dens, height * 0.42f)
                        val p = ((startSwipeY - curRawY) / travel).coerceIn(0f, 1f)
                        previewUnlockGate(p)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (ev.getPointerId(ev.actionIndex) == activePointerId) {
                        val upIdx = ev.actionIndex
                        val curRawX = ptrRawX(ev, upIdx)
                        val curRawY = ptrRawY(ev, upIdx)
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        val netDy = curRawY - downY
                        val netDx = curRawX - downX
                        val wasCcPull = pullingControlCenter
                        val wasNsPull = pullingNotifShade
                        val wasSwipe = swipingUp
                        resetTouchFlags()
                        if (wasCcPull) {
                            controlCenterOverlay.settleInteractive(vy, draggedDownPx = max(0f, netDy))
                        } else if (wasNsPull) {
                            notifShadeOverlay.settleInteractive(vy, draggedDownPx = max(0f, netDy))
                        } else if (wasSwipe) {
                            settleUnlockGate(vy, max(0f, -netDy))
                        } else if (!isWallOrClockPulling && pullY <= 6f * dens &&
                            -vy > 280f * dens && -netDy > 12f * dens && abs(netDy) > abs(netDx) * 1.15f
                        ) {
                            cancelActivePullForPasscode()
                            openUnlockGate(vy)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val idx = ev.findPointerIndex(activePointerId).let { if (it >= 0) it else 0 }
                    val curRawX = ptrRawX(ev, idx)
                    val curRawY = ptrRawY(ev, idx)
                    trackRaw(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    val netDy = curRawY - downY
                    val netDx = curRawX - downX
                    val wasCcPull = pullingControlCenter
                    val wasNsPull = pullingNotifShade
                    val wasCcEligible = ccEligible
                    val wasNsEligible = nsEligible
                    val wasSwipe = swipingUp
                    resetTouchFlags()
                    if (wasCcPull) {
                        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                            controlCenterOverlay.closeAnimated()
                        } else {
                            controlCenterOverlay.settleInteractive(vy, draggedDownPx = max(0f, netDy))
                        }
                        return true
                    }
                    if (wasNsPull) {
                        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                            notifShadeOverlay.closeAnimated()
                        } else {
                            notifShadeOverlay.settleInteractive(vy, draggedDownPx = max(0f, netDy))
                        }
                        return true
                    }
                    if (wasCcEligible && ev.actionMasked == MotionEvent.ACTION_UP &&
                        abs(netDy) < slop && abs(netDx) < slop
                    ) {
                        openControlCenter()
                        return true
                    }
                    if (wasNsEligible && ev.actionMasked == MotionEvent.ACTION_UP &&
                        abs(netDy) < slop && abs(netDx) < slop
                    ) {
                        openNotificationShade()
                        return true
                    }
                    if (wasSwipe) {
                        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                            passcodeOverlay.closeAnimated()
                        } else {
                            settleUnlockGate(vy, max(0f, -netDy))
                        }
                        return true
                    }
                    if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        !isWallOrClockPulling && pullY <= 6f * dens &&
                        -vy > 280f * dens && -netDy > 12f * dens && abs(netDy) > abs(netDx) * 1.15f
                    ) {
                        cancelActivePullForPasscode()
                        openUnlockGate(vy)
                        return true
                    }
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    private fun handleBackNavigation() {
        when {
            ::overlayPermissionSetupView.isInitialized && overlayPermissionSetupView.visibility == View.VISIBLE -> overlayPermissionSetupView.close()
            ::controlCenterOverlay.isInitialized && controlCenterOverlay.handleBackPressed() -> {}
            ::notifShadeOverlay.isInitialized && notifShadeOverlay.handleBackPressed() -> {}
            musicLibraryOverlay.isOpen -> musicLibraryOverlay.close()
            resizeOverlay.isOpen -> resizeOverlay.close()
            editorSheet.isOpen && editorSheet.dismissWallpaperDestination() -> {}
            editorSheet.isOpen -> editorSheet.close()
            ::passcodeOverlay.isInitialized && passcodeOverlay.isOpen -> passcodeOverlay.closeAnimated()
            ::notificationCenter.isInitialized && notificationCenter.expandFrac > 0.08f -> {
                notificationCenter.collapseScrollIfExpanded()
            }
            isUnlocked -> { homeView.goHome() }
            else -> if (!homeController.isDefaultHome()) finish()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            handleHardwareVolumeKey(if (keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun handleHardwareVolumeKey(direction: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxVol = max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val prevVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        } catch (_: Throwable) {}
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val hitEdge = (direction == AudioManager.ADJUST_RAISE && curVol == prevVol && curVol >= maxVol) ||
            (direction == AudioManager.ADJUST_LOWER && curVol == prevVol && curVol <= 0)
        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
            controlCenterOverlay.refreshTileStates()
            return
        }
        if (::volumeCapsule.isInitialized) {
            volumeCapsule.showFromHardwareKey(curVol, maxVol, direction, hitEdge)
        }
    }

    private val homeScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Snap immediately on screen-off so Choreographer pausing never freezes
            // the lock screen at alpha=0 when the user wakes the display.
            if (intent?.action == Intent.ACTION_SCREEN_OFF && ::cfg.isInitialized && isUnlocked) snapUnlocked(false)
        }
    }

    private fun updatePowerSaveStatus() {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val enabled = runCatching { power?.isPowerSaveMode == true }.getOrDefault(false)
        if (::statusBar.isInitialized) statusBar.updatePowerSave(enabled)
    }

    private fun registerReceivers() {
        ContextCompat.registerReceiver(this, homeScreenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, timeReceiver, IntentFilter(Intent.ACTION_TIME_TICK), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, powerSaveReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_EXPORTED)
        updatePowerSaveStatus()
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val updateNet = {
                val state = StatusBarNetworkPolicy.read(this)
                statusBar.updateNetwork(state.label, state.isWifi, offline = !state.hasInternet, strength = state.signalLevel)
                if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
                    controlCenterOverlay.refreshTileStates()
                }
            }
            updateNet()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (::controlBridge.isInitialized) controlBridge.clearNetworkOverridesOnExternalChange()
                        updateNet()
                    }
                }
                override fun onLost(network: Network) {
                    mainHandler.post {
                        if (::controlBridge.isInitialized) controlBridge.clearNetworkOverridesOnExternalChange()
                        updateNet()
                    }
                }
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    mainHandler.post { updateNet() }
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Throwable) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == AppUpdateNotifications.REQUEST_PERMISSION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) appUpdates.check(manual = false)
            else showToast("يمكنك تفعيل إشعارات التحديث لاحقًا من التخصيص")
        }
        if (requestCode == REQ_MEDIA_PERM) {
            musicLibraryOverlay.onPermissionResult(media.hasAudioPermission())
        }
    }

    private fun launchPhotoPicker(reqCode: Int) {
        val intent = when {
            reqCode == REQ_AUDIO -> Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "audio/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            Build.VERSION.SDK_INT >= 33 && reqCode != REQ_SUBJECT -> {
                Intent(MediaStore.ACTION_PICK_IMAGES).apply { type = "image/*" }
            }
            else -> Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, reqCode)
        } catch (_: Throwable) {
            val fallback = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = if (reqCode == REQ_AUDIO) "audio/*" else "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(fallback, reqCode)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::homeController.isInitialized && homeController.handleResult(requestCode, resultCode, data)) return
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQ_AUDIO -> {
                media.loadLocalAudio(uri)
            }
            REQ_WALL -> {
                pendingWallpaperUri = uri.toString()
                pendingWallpaperPreset = null
                if (!editorSheet.isOpen) {
                    editorSheet.setLockDepthControlsVisible(wallpaperEditorFromLock)
                    media.setSheetOpen(true)
                    editorSheet.open(EditorSheetView.Mode.WALLPAPER)
                }
                showPendingWallpaperChoice()
            }
            REQ_SUBJECT, REQ_ART -> {
                bgExecutor.execute {
                    val bmp = decodeUriBitmap(uri, maxSide = if (requestCode == REQ_ART) 512 else 1920) ?: return@execute
                    mainHandler.post {
                        when (requestCode) {
                            REQ_SUBJECT -> {
                                customSubjectBmp = bmp
                                cfg.depth = true
                                cfg.hasCustomSubject = store.saveCustomSubject(bmp)
                                store.save(cfg)
                                applyWallpaperAndTheme(reRenderClock = false)
                                editorSheet.syncFromConfig()
                                editorSheet.setAiStatus("تم تطبيق صورة العمق يدوياً ✓", false)
                                if (editorSheet.isOpen) editorSheet.close()
                                mainHandler.postDelayed({
                                    if (!isDestroyed && cfg.depth && customSubjectBmp === bmp) {
                                        playDepthSeparationReveal(bmp)
                                    }
                                }, 180L)
                            }
                            REQ_ART -> {
                                media.setCustomArt(bmp)
                                showToast("تم تحديث الغلاف ✓")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun decodeUriBitmap(uri: Uri, maxSide: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.isMutableRequired = false
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val scale = min(1f, maxSide / max(w, h).toFloat())
                    if (scale < 1f) {
                        decoder.setTargetSize((w * scale).roundToInt(), (h * scale).roundToInt())
                    }
                }
            } else {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val raw = BitmapFactory.decodeStream(stream) ?: return null
                    val scale = min(1f, maxSide / max(raw.width, raw.height).toFloat())
                    if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).roundToInt(), (raw.height * scale).roundToInt(), true) else raw
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    // ─────────────── EditorCallbacks ───────────────
    override fun onClose() {
        if (!wallpaperChoiceSaving) clearPendingWallpaperChoice()
        media.setSheetOpen(false)
        animateEditorStage(clockTarget = 0f, wallTarget = 0f)
    }

    override fun onModeChanged(mode: EditorSheetView.Mode) {
        if (mode == EditorSheetView.Mode.CLOCK) {
            animateEditorStage(clockTarget = 1f, wallTarget = 0f)
        } else {
            animateEditorStage(clockTarget = 0f, wallTarget = 1f)
        }
    }

    override fun onFontChanged(fontId: String) {
        haptic("tick")
        store.save(cfg)
        clockView.beginFontTransition()
        scheduleClockRender(force = true)
    }

    override fun onGeometryPreview(sizeChanged: Boolean, stretchChanged: Boolean, yChanged: Boolean) {
        if (yChanged) {
            layoutScreenPositions(animatedLayout = true)
            if (clockEditorStageFrac > 0.01f) applyDepthAndLayerTransforms()
        } else {
            geometryLiveActive = true
            val (w, h) = computeClockLimitsDp()
            clockView.previewGeometry(cfg, w, h)
            if (sizeChanged || stretchChanged) updateMusicAndNotificationsLayout(animated = true)
        }
        if (geometryDebounce == null) {
            geometryDebounce = object : Runnable {
                override fun run() {
                    if (clockView.isBuildingArtifact) { mainHandler.postDelayed(this, 64L); return }
                    geometryDebounce = null
                    scheduleClockRender(force = true)
                }
            }.also { mainHandler.postDelayed(it, 48L) }
        }
    }

    private fun applyClockAlignment() {
        // Physical left/right are intentional, independent of the editor's Arabic locale.
        val horizontal = when (cfg.clockAlignment) {
            "left" -> Gravity.LEFT
            "right" -> Gravity.RIGHT
            else -> Gravity.CENTER_HORIZONTAL
        }
        for (view in listOf(clockView, clockGhostView)) {
            val lp = view.layoutParams as FrameLayout.LayoutParams
            val gravity = Gravity.TOP or horizontal
            if (lp.gravity != gravity) {
                lp.gravity = gravity
                view.layoutParams = lp
            }
        }
    }

    override fun onGeometryCommit() {
        geometryLiveActive = false
        geometryDebounce?.let { mainHandler.removeCallbacks(it) }
        geometryDebounce = null
        applyClockAlignment()
        store.save(cfg)
        scheduleClockRender(force = true)
    }

    override fun onFormatToggled() {
        haptic("tick")
        store.save(cfg)
        scheduleClockRender(force = true)
    }

    override fun onColorOrOpacityChanged() {
        smartMorphAnim?.cancel()
        smartBreathScale = 1f
        clockView.liveGlassModeOverride = null
        val bmp = currentWallBmp ?: return
        val wallKey = if (cfg.wall == "custom") "custom:${bmp.generationId}" else cfg.wall
        currentColors = adaptive.sample(wallKey, bmp, cfg)
        clockView.colors = currentColors
        clockView.config = cfg
        clockView.invalidate()
        store.save(cfg)
    }

    override fun onPickCustomWall() {
        if (!wallpaperChoiceSaving) launchPhotoPicker(REQ_WALL)
    }

    private fun clearPendingWallpaperChoice() {
        wallpaperChoiceToken++
        pendingWallpaperUri = null
        pendingWallpaperPreset = null
    }

    private fun showPendingWallpaperChoice() {
        val uri = pendingWallpaperUri
        val preset = pendingWallpaperPreset
        if (uri == null && preset == null) return
        val token = ++wallpaperChoiceToken
        bgExecutor.execute {
            val bmp = when {
                uri != null -> decodeUriBitmap(Uri.parse(uri), 1920)
                else -> WallpaperEngine.getWallpaper(preset ?: "angel", null)
            }
            mainHandler.post {
                if (isDestroyed || !editorSheet.isOpen || token != wallpaperChoiceToken) return@post
                if (bmp == null) {
                    clearPendingWallpaperChoice()
                    showToast("تعذر فتح الصورة، اختر صورة أخرى")
                    return@post
                }
                editorSheet.showWallpaperDestination(bmp, { destination ->
                    applyWallpaperChoice(destination, if (uri != null) "custom" else preset ?: "angel", bmp)
                }, { clearPendingWallpaperChoice() })
            }
        }
    }

    /** Update Android's real launcher wallpaper too, keeping Recents behind OClock's selected Home image. */
    private fun syncAndroidHomeWallpaper(bitmap: Bitmap): Boolean = runCatching {
        WallpaperManager.getInstance(applicationContext)
            .setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM)
    }.isSuccess

    private fun applyWallpaperChoice(destination: WallpaperDestination, wallId: String, bmp: Bitmap) {
        if (wallpaperChoiceSaving) return
        wallpaperChoiceSaving = true
        val plan = WallpaperDestinationPlan.forChoice(destination, cfg.homeWallpaperShared)
        val oldWall = cfg.wall
        val oldCustom = customWallBmp
        val prevColors = currentColors
        val prevCfg = cfg.copy()
        bgExecutor.execute {
            // Prepare private files before touching either live wallpaper. The rename and
            // settings update happen together on the UI thread only if this editor survives.
            val previousShared = if (plan.preserveSharedHome && oldWall == "custom")
                oldCustom ?: store.loadCustomWall() else null
            val oldStage = if (plan.preserveSharedHome && oldWall == "custom" && previousShared != null)
                store.stageWallpaperImage(previousShared) else null
            val newStage = if (wallId == "custom") store.stageWallpaperImage(bmp) else null
            val prepared = (!plan.preserveSharedHome || oldWall != "custom" || oldStage != null) &&
                (wallId != "custom" || newStage != null)
            mainHandler.post {
                wallpaperChoiceSaving = false
                if (isDestroyed) { oldStage?.delete(); newStage?.delete(); return@post }
                val savedOld = prepared && (oldStage == null ||
                    (previousShared != null && store.commitWallpaperImage(oldStage, previousShared, home = true)))
                val saved = savedOld && (newStage == null ||
                    store.commitWallpaperImage(newStage, bmp, home = destination == WallpaperDestination.HOME))
                oldStage?.delete()
                newStage?.delete()
                if (!saved) {
                    showToast("تعذر حفظ الخلفية، حاول مرة أخرى")
                    if (editorSheet.isOpen) showPendingWallpaperChoice() else clearPendingWallpaperChoice()
                    return@post
                }
                plan.applyTo(cfg, wallId)
                if (plan.changeLock) {
                    cancelDepthActivationFlow()
                    if (wallId == "custom") customWallBmp = bmp
                    customSubjectBmp = null
                    store.clearCustomSubject()
                }
                store.save(cfg)
                clearPendingWallpaperChoice()
                if (plan.changeLock) {
                    applyWallpaperAndTheme(reRenderClock = true)
                    if (cfg.smartWallTheme || cfg.clockGlassPreset) {
                        runSmartWallpaperHarmony(bmp, animated = true, playEffect = true,
                            prevColorsOverride = prevColors, prevConfigOverride = prevCfg)
                    }
                } else applyHomeWallpaper()
                if (plan.mirrorToAndroidHome) {
                    // The app's Home surface and Android's overview/Recents background are separate
                    // renderers. Mirror explicit Home/Both choices to the system wallpaper as well.
                    runCatching {
                        wallpaperSyncExecutor.execute {
                            if (!syncAndroidHomeWallpaper(bmp)) {
                                mainHandler.post {
                                    if (!isDestroyed) showToast("تم حفظ الخلفية داخل OClock لكن تعذّرت مزامنة خلفية الهاتف")
                                }
                            }
                        }
                    }
                }
                editorSheet.syncFromConfig()
                showToast("تم تعيين الخلفية ✓")
            }
        }
    }

    private fun cancelDepthActivationFlow() {
        depthFlowGen++
        isDepthRevealAnimating = false
        if (::depthRevealView.isInitialized) depthRevealView.stopAll()
        if (::depthLoadingPill.isInitialized) depthLoadingPill.hide(immediate = true)
    }

    private fun playDepthSeparationReveal(cutout: Bitmap) {
        if (isDestroyed) return
        val dens = resources.displayMetrics.density
        val yDp = pullY / dens
        val baseWallZoom = 1f + yDp * 0.00028f + passcodeProgress * 0.015f
        val baseClockScale = clockFitScale
        val clockCenterY = if (clockContainer.height > 0) {
            clockContainer.y + clockContainer.height * 0.5f
        } else {
            phoneShell.height * 0.34f
        }

        isDepthRevealAnimating = true
        subjectView.setImageBitmap(cutout)
        subjectView.visibility = View.VISIBLE
        subjectView.alpha = 0f
        haptic("pop")

        depthRevealView.playSeparationReveal(
            subjectBmp = cutout,
            baseScale = baseWallZoom,
            clockCenterY = clockCenterY,
            onFrameProgress = { t, liftAlpha, liftScale, liftTyPx, wallDip, clockDip ->
                subjectView.alpha = liftAlpha * LockDepthVisibility.alphaForHomeReveal(unlockFrame.homeAlpha)
                subjectView.scaleX = liftScale
                subjectView.scaleY = liftScale
                subjectView.translationY = liftTyPx

                wallView.scaleX = wallDip
                wallView.scaleY = wallDip

                val sc = baseClockScale * clockDip
                clockContainer.scaleX = sc
                clockContainer.scaleY = sc
                clockContainer.alpha = (1f - 0.12f * kotlin.math.sin((t / 0.55f).coerceIn(0f, 1f) * kotlin.math.PI).toFloat()).coerceIn(0f, 1f)
            },
            onFinished = {
                isDepthRevealAnimating = false
                applyDepthAndLayerTransforms()
            }
        )
    }

    private fun runLockScreenDepthActivation(forceAiExtract: Boolean) {
        val wall = currentWallBmp ?: return
        if (aiDepth.isBusy) return
        val myGen = ++depthFlowGen
        val startMs = SystemClock.uptimeMillis()

        if (editorSheet.isOpen) editorSheet.close()
        if (resizeOverlay.isOpen) resizeOverlay.close()
        if (::notificationCenter.isInitialized && notificationCenter.expandFrac > 0.05f) {
            notificationCenter.collapseScrollIfExpanded()
        }

        depthRevealView.startScanning()
        depthLoadingPill.show("جارٍ عزل الشخصية عن الخلفية…")

        val existingSubject = if (!forceAiExtract) customSubjectBmp else null
        if (existingSubject != null) {
            mainHandler.postDelayed({
                if (myGen != depthFlowGen || isDestroyed) return@postDelayed
                depthRevealView.stopScanning()
                depthLoadingPill.hide()
                cfg.depth = true
                store.save(cfg)
                applyWallpaperAndTheme(reRenderClock = false)
                editorSheet.syncFromConfig()
                playDepthSeparationReveal(existingSubject)
            }, 680L)
            return
        }

        aiDepth.extractSubject(
            wall,
            onProgress = { pct, msg ->
                mainHandler.post {
                    if (myGen != depthFlowGen || isDestroyed) return@post
                    editorSheet.setAiStatus("$msg ($pct%)", true)
                    depthLoadingPill.updateStatus("جارٍ عزل الشخصية… $pct%")
                }
            },
            onReady = { cutout ->
                val elapsed = SystemClock.uptimeMillis() - startMs
                val remain = (680L - elapsed).coerceAtLeast(0L)
                mainHandler.postDelayed({
                    if (myGen != depthFlowGen || isDestroyed) return@postDelayed
                    depthRevealView.stopScanning()
                    depthLoadingPill.hide()
                    customSubjectBmp = cutout
                    cfg.depth = true
                    cfg.hasCustomSubject = store.saveCustomSubject(cutout)
                    store.save(cfg)
                    applyWallpaperAndTheme(reRenderClock = false)
                    editorSheet.syncFromConfig()
                    editorSheet.setAiStatus("تم عزل العنصر بنجاح ✓", false)
                    playDepthSeparationReveal(cutout)
                }, remain)
            },
            onError = { err ->
                mainHandler.post {
                    if (myGen != depthFlowGen || isDestroyed) return@post
                    depthRevealView.stopScanning()
                    depthLoadingPill.hide()
                    cfg.depth = false
                    store.save(cfg)
                    applyWallpaperAndTheme(reRenderClock = false)
                    editorSheet.syncFromConfig()
                    editorSheet.setAiStatus(err, false)
                    val tip = if (cfg.wall != "custom") {
                        "اختر صورة تحتوي على شخصية من «صور جهازي» لعزلها أمام الساعة"
                    } else err
                    showToast(tip)
                }
            }
        )
    }

    override fun onExtractAiDepth() {
        haptic("pop")
        runLockScreenDepthActivation(forceAiExtract = true)
    }

    override fun onPickManualSubject() {
        cancelDepthActivationFlow()
        launchPhotoPicker(REQ_SUBJECT)
    }

    override fun onInnerShadowChanged() {
        smartMorphAnim?.cancel()
        smartBreathScale = 1f
        clockView.liveGlassModeOverride = null
        clockView.config = cfg
        clockView.invalidate()
        store.save(cfg)
    }

    override fun onToggleClockGlassPreset(enabled: Boolean) {
        haptic("pop")
        val prevCfg = cfg.copy(clockGlassPreset = !enabled)
        cfg.clockGlassPreset = enabled
        val bmp = currentWallBmp
        if (enabled) {
            cfg.clockOpacity = 8
            cfg.clockGlass = 45
            cfg.clockRefraction = 150
            cfg.clockBevel = 0
            cfg.innerOpacity = 100
            cfg.innerThickness = 0.3f
            cfg.innerFade = 100
            cfg.innerColor = "#ffffff"
            if (bmp != null) {
                store.save(cfg)
                runSmartWallpaperHarmony(
                    bmp = bmp,
                    animated = true,
                    playEffect = true,
                    prevColorsOverride = currentColors,
                    prevConfigOverride = prevCfg
                )
                return
            }
            cfg.innerAngle = 36f
        } else {
            cfg.clockGlass = 0
            cfg.clockRefraction = 127
            cfg.clockBevel = 124
            cfg.innerOpacity = 100
            cfg.innerThickness = 0.3f
            cfg.innerFade = 100
            if (cfg.smartWallTheme && bmp != null) {
                store.save(cfg)
                runSmartWallpaperHarmony(
                    bmp = bmp,
                    animated = true,
                    playEffect = false,
                    prevColorsOverride = currentColors,
                    prevConfigOverride = prevCfg
                )
                return
            }
            cfg.color = "auto"
            cfg.clockOpacity = 14
            cfg.innerAngle = 76f
            cfg.innerColor = "#e2e8f0"
        }
        smartWallToken++
        smartMorphAnim?.cancel()
        smartBreathScale = 1f
        store.save(cfg)
        if (::editorSheet.isInitialized) editorSheet.syncFromConfig()
        if (bmp == null) {
            clockView.liveGlassModeOverride = null
            clockView.config = cfg
            clockView.invalidate()
            return
        }
        val myToken = smartWallToken
        val wallKey = if (cfg.wall == "custom") "custom:${bmp.generationId}" else cfg.wall
        val startCols = currentColors ?: adaptive.sample(wallKey, bmp, prevCfg)
        val targetCols = adaptive.sample(wallKey, bmp, cfg)
        val fromMode = if (prevCfg.clockGlassPreset) 1f else 0f
        val toMode = if (cfg.clockGlassPreset) 1f else 0f
        val fromInnerInt = AppConstants.parseHexColor(prevCfg.innerColor, Color.WHITE)
        val toInnerInt = AppConstants.parseHexColor(cfg.innerColor, Color.WHITE)
        val interpCfg = cfg.copy()
        clockView.liveGlassModeOverride = fromMode
        clockView.colors = startCols
        clockView.config = prevCfg
        clockView.invalidate()

        smartMorphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            var cancelled = false
            addUpdateListener { a ->
                if (myToken != smartWallToken || isDestroyed) return@addUpdateListener
                val t = (a.animatedValue as Float).coerceIn(0f, 1f)
                val curCols = WallpaperThemeAI.lerpAdaptiveColors(startCols, targetCols, t)
                interpCfg.clockOpacity = (prevCfg.clockOpacity + (cfg.clockOpacity - prevCfg.clockOpacity) * t).roundToInt()
                interpCfg.clockGlass = (prevCfg.clockGlass + (cfg.clockGlass - prevCfg.clockGlass) * t).roundToInt()
                interpCfg.clockRefraction = (prevCfg.clockRefraction + (cfg.clockRefraction - prevCfg.clockRefraction) * t).roundToInt()
                interpCfg.clockBevel = (prevCfg.clockBevel + (cfg.clockBevel - prevCfg.clockBevel) * t).roundToInt()
                interpCfg.innerOpacity = (prevCfg.innerOpacity + (cfg.innerOpacity - prevCfg.innerOpacity) * t).roundToInt()
                interpCfg.innerThickness = prevCfg.innerThickness + (cfg.innerThickness - prevCfg.innerThickness) * t
                interpCfg.innerFade = (prevCfg.innerFade + (cfg.innerFade - prevCfg.innerFade) * t).roundToInt()
                interpCfg.innerAngle = WallpaperThemeAI.lerpAngleDeg(prevCfg.innerAngle, cfg.innerAngle, t)
                interpCfg.innerColor = AppConstants.toHex(WallpaperThemeAI.lerpArgb(fromInnerInt, toInnerInt, t))
                clockView.liveGlassModeOverride = fromMode + (toMode - fromMode) * t
                clockView.colors = curCols
                clockView.config = interpCfg
                clockView.invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                    clockView.liveGlassModeOverride = null
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled || myToken != smartWallToken || isDestroyed) return
                    clockView.liveGlassModeOverride = null
                    applyThemeColors(targetCols)
                    clockView.invalidate()
                }
            })
            start()
        }
    }

    override fun onToggleSmartWallTheme(enabled: Boolean) {
        haptic("tick")
        cfg.smartWallTheme = enabled
        store.save(cfg)
        if (enabled) {
            currentWallBmp?.let { bmp ->
                runSmartWallpaperHarmony(bmp = bmp, animated = true, playEffect = true)
            }
        } else {
            smartWallToken++
            smartMorphAnim?.cancel()
            smartBreathScale = 1f
            if (::harmonyAuraView.isInitialized) harmonyAuraView.cancelSweep()
            if (::harmonyPillView.isInitialized) harmonyPillView.hide(immediate = false)
            applyDepthAndLayerTransforms()
        }
    }

    override fun onApplySmartWallThemeNow() {
        haptic("pop")
        currentWallBmp?.let { bmp ->
            runSmartWallpaperHarmony(bmp = bmp, animated = true, playEffect = true)
        }
    }

    override fun onToggleMusic() {
        cfg.music = !cfg.music
        store.save(cfg)
        applyToggles()
        scheduleClockRender(force = true)
        haptic("tick")
    }

    override fun onToggleNotifications() {
        cfg.notifications = !cfg.notifications
        store.save(cfg)
        applyToggles()
        scheduleClockRender(force = true)
        haptic("tick")
    }

    override fun onTestNotification() {
        haptic("pop")
        if (!cfg.notifications) {
            cfg.notifications = true
            store.save(cfg)
        }
        notifHub.addSampleNotification()
    }

    override fun onOpenNotificationAccess() {
        haptic("pop")
        notifHub.openNotificationSettings()
        showToast("فعّل صلاحية إشعارات OClock زجاج")
    }

    override fun onToggleDepth() {
        if (!cfg.depth) {
            if (aiDepth.isBusy) return
            haptic("pop")
            cfg.depth = true
            store.save(cfg)
            runLockScreenDepthActivation(forceAiExtract = false)
        } else {
            cancelDepthActivationFlow()
            cfg.depth = false
            store.save(cfg)
            if (subjectView.visibility == View.VISIBLE) {
                subjectView.animate().cancel()
                subjectView.animate().alpha(0f).setDuration(220L).withEndAction {
                    if (!cfg.depth) applyWallpaperAndTheme(reRenderClock = false)
                }.start()
            } else {
                applyWallpaperAndTheme(reRenderClock = false)
            }
            haptic("tick")
        }
    }

    override fun onToggleDnd() {
        cfg.dnd = !cfg.dnd
        store.save(cfg)
        applyToggles()
        haptic("tick")
    }

    override fun onChooseDefaultHome() { homeController.requestDefaultHome() }

    private fun requireUnlockedForSecurityChange(): Boolean {
        if (isUnlocked || !pinVault.hasPin() || !cfg.passcodeEnabled) return true
        showToast("افتح القفل أولًا لتغيير رمز الدخول")
        editorSheet.close(afterClose = { passcodeOverlay.openAnimated() })
        return false
    }

    override fun onTogglePasscode() {
        if (!requireUnlockedForSecurityChange()) return
        cfg.passcodeEnabled = !cfg.passcodeEnabled
        applyDepthAndLayerTransforms()
        if (!cfg.passcodeEnabled && isUnlocked) {
            setUnlocked(false)
        }
        store.save(cfg)
        showToast(if (cfg.passcodeEnabled) "تم تفعيل رمز القفل" else "تم إيقاف رمز القفل")
        haptic("tick")
    }

    override fun onChangePasscodePin() {
        if (!requireUnlockedForSecurityChange()) return
        haptic("pop")
        editorSheet.close(afterClose = {
            if (!isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                passcodeOverlay.openForSetup(pinVault.pinLength())
            }
        })
    }

    override fun onPickAudio() = launchPhotoPicker(REQ_AUDIO)
    override fun onPickAlbumArt() = launchPhotoPicker(REQ_ART)

    override fun onDownloadPerf() {
        haptic("pop")
        bgExecutor.execute {
            val savedPath = perf.saveReportToDownloads(cfg)
            mainHandler.post {
                if (savedPath != null) {
                    editorSheet.setPerfStatus("تم الحفظ: $savedPath")
                    showToast("تم حفظ تقرير الأداء ✓")
                } else {
                    editorSheet.setPerfStatus("تعذر الحفظ")
                }
            }
        }
    }

    override fun onSharePerf() {
        haptic("pop")
        bgExecutor.execute {
            val intent = perf.shareReport(cfg)
            mainHandler.post {
                if (intent != null) {
                    startActivity(Intent.createChooser(intent, "مشاركة تقرير الأداء"))
                }
            }
        }
    }

    override fun onResetPerf() {
        haptic("tick")
        perf.reset()
        editorSheet.updatePerfUi(perf.snapshot())
        editorSheet.setPerfStatus("تم تصفير العداد")
    }

    override fun onHaptic(kind: String) = haptic(kind)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        phoneShell.post {
            layoutScreenPositions()
            applyWallpaperAndTheme(reRenderClock = true)
        }
    }

    private val launcherIntro = Runnable {
        if(!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            !passcodeOverlay.isOpen && !editorSheet.isOpen) homeController.showIntroduction()
    }

    private fun showSampleIosBanner() {
        if (!::iosNotifBanner.isInitialized) return
        val sample = LockNotification(
            id = "preview_${System.currentTimeMillis()}",
            packageName = "org.telegram.messenger",
            appName = "Telegram",
            title = "Telegram • من \u200E@OClockGlass",
            text = "التصميم الزجاجي الشفاف الجديد بحركة iOS 27 السلسة",
            timestampMs = System.currentTimeMillis(),
            count = 1,
            accentColor = 0xFF38BDF8.toInt(),
            isSystem = false,
            isDismissible = true
        )
        val icon = notifHub.getAppIcon(sample.packageName, (34f * resources.displayMetrics.density).roundToInt())
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && ::iosNotifBanner.isInitialized) {
                iosNotifBanner.show(sample, icon)
            }
        }, 140L)
    }

    override fun onResume() {
        super.onResume()
        if (::overlayPermissionSetupView.isInitialized) overlayPermissionSetupView.refreshPermissions()
        applyImmersiveMode()
        OClockNotificationListenerService.isAppForeground = true
        SystemOverlayService.onAppForegroundChanged(true)
        SystemOverlayService.refreshPermissionState(this)
        if (::controlBridge.isInitialized) controlBridge.applySessionWindowSettings()
        if (::shLeft.isInitialized) shLeft.isActive = flashOn
        if (::statusBar.isInitialized && ::cfg.isInitialized) {
            statusBar.applyTheme(Color.WHITE, cfg.dnd)
        }
        if (::eyeComfortOverlay.isInitialized && ::controlBridge.isInitialized) {
            updateEyeComfortOverlay(controlBridge.eyeComfortOn, controlBridge.eyeComfortStrength)
        }
        IosNotificationBannerOverlay.hideAll(animated = false)
        if (::homeView.isInitialized) homeView.setActive(isUnlocked)
        if (!isUnlocked && !unlockDriver.isDragging && (unlockDriver.isRunning || unlockedFrac > 0.005f)) {
            unlockDriver.snapTo(0f)
        } else if (!isUnlocked && hasInitialLayout) {
            applyDepthAndLayerTransforms()
        }
        mainHandler.removeCallbacks(launcherIntro)
        mainHandler.postDelayed(launcherIntro,650L)
        if (::appUpdates.isInitialized) appUpdates.resume()
        consumeUpdateNotificationIntent()
        updatePermissionRequest?.let { mainHandler.removeCallbacks(it) }
        updatePermissionRequest = Runnable {
            if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                !passcodeOverlay.isOpen && !editorSheet.isOpen) {
                AppUpdateNotifications.requestPermissionIfNeeded(this)
            }
        }.also { mainHandler.postDelayed(it, 900L) }
        perf.setVisible(true)
        media.setVisible(true)
        if (media.hasAudioPermission() && !media.hasDeviceTracks()) {
            media.scanDeviceMusic()
        }
        if (musicLibraryOverlay.isOpen) {
            musicLibraryOverlay.onPermissionResult(media.hasAudioPermission())
        }
        notifHub.refreshFromSystem()
        if (::notificationCenter.isInitialized) {
            notificationCenter.refreshPermissionBadge()
            updateMusicAndNotificationsLayout(animated = hasInitialLayout)
        }
        if (::notifShadeOverlay.isInitialized) {
            notifShadeOverlay.refreshAccessBadge()
        }
        updateDateLabel()
        if (!isUnlocked) {
            ensureLockClockHealthy(forceRender = false)
        } else {
            scheduleClockRender(force = false)
        }
        scheduleMinuteTicker()
        if (::controlCenterOverlay.isInitialized && controlCenterOverlay.isOpen) {
            controlCenterOverlay.refreshTileStates()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
            // OEM SystemUI (notably MIUI) can restore its status/navigation bars after focus
            // changes. Re-assert immersive mode after the transition settles as well.
            window.decorView.post { if (!isDestroyed && window.decorView.hasWindowFocus()) applyImmersiveMode() }
            window.decorView.postDelayed({ if (!isDestroyed && window.decorView.hasWindowFocus()) applyImmersiveMode() }, 250L)
            window.decorView.postDelayed({ if (!isDestroyed && window.decorView.hasWindowFocus()) applyImmersiveMode() }, 800L)
            window.decorView.postDelayed({ if (!isDestroyed && window.decorView.hasWindowFocus()) applyImmersiveMode() }, 1600L)
        } else {
            collapseSystemPanels()
        }
        if (hasFocus && !isDestroyed && ::clockView.isInitialized && ::cfg.isInitialized && !isUnlocked) {
            if (!clockView.isArtifactHealthy(cfg) || backdrop.wallShader == null) {
                ensureLockClockHealthy(forceRender = false)
            } else {
                clockView.ensureGpuShaderReady()
                clockView.invalidate()
            }
        }
    }

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        // Fallback for devices where WindowInsetsControllerCompat alone doesn't stick.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        applySystemGestureExclusion()
    }

    private fun applySystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < 29) return
        val v = if (::rootFrame.isInitialized) rootFrame else return
        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0) return
        // Reserve only the top strip for OClock's own status/shade/control-center gestures so
        // the system status-bar pull-down does not steal them. Side (back) and bottom (home)
        // system gestures remain available outside this strip.
        val topBand = (safeTopPx + (72f * resources.displayMetrics.density).roundToInt()).coerceIn(0, h)
        v.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, w, topBand))
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION", "WrongConstant")
    private fun collapseSystemPanels() {
        // Best-effort: ask system to close notification shade / QS / recents so our own
        // launcher overlays remain the only panels. Requires no special permission.
        try {
            sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        } catch (_: Throwable) {}
        // Legacy reflection fallback (may throw SecurityException on modern Android; ignored).
        try {
            val sbm = getSystemService("statusbar") ?: return
            val clazz = Class.forName("android.app.StatusBarManager")
            val method = if (Build.VERSION.SDK_INT >= 17) {
                clazz.getMethod("collapsePanels")
            } else {
                clazz.getMethod("collapse")
            }
            method.invoke(sbm)
        } catch (_: Throwable) {}
    }

    /**
     * Re-sync wallpaper shader, theme colors, clock alignment/margin, live glass override,
     * preview scale, and full-resolution C++ Liquid Glass artifact whenever returning to the
     * lock screen after leaving the app or unlocking for an extended period.
     */
    private fun ensureLockClockHealthy(forceRender: Boolean = false) {
        if (isDestroyed || !::clockView.isInitialized || !::cfg.isInitialized) return
        val bmp = currentWallBmp
        val wallMissing = backdrop.wallShader == null ||
            backdrop.wallBitmap?.isRecycled == true ||
            bmp == null || bmp.isRecycled
        if (wallMissing) {
            if (cfg.hasCustomWall && (customWallBmp == null || customWallBmp?.isRecycled == true)) {
                customWallBmp = store.peekCachedCustomWall()
            }
            if (cfg.hasCustomSubject && (customSubjectBmp == null || customSubjectBmp?.isRecycled == true)) {
                customSubjectBmp = store.peekCachedCustomSubject()
            }
            applyWallpaperAndTheme(reRenderClock = false)
        } else {
            val shellW = max(1, phoneShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
            val shellH = max(1, phoneShell.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
            val subj = if (cfg.depth) customSubjectBmp?.takeIf { !it.isRecycled } else null
            backdrop.updateWallAndSubject(bmp, subj, cfg.depth && subj != null, shellW, shellH, wallView.scaleX)
        }
        if (smartMorphAnim?.isRunning != true) {
            clockView.liveGlassModeOverride = null
        }
        if (!geometryLiveActive && (!::resizeOverlay.isInitialized || !resizeOverlay.isOpen)) {
            if (clockView.previewScaleX != 1f || clockView.previewScaleY != 1f ||
                clockView.scaleX != 1f || clockView.scaleY != 1f
            ) {
                clockView.clearPreviewTransform()
            }
        }
        currentColors?.let { clockView.colors = it }
        clockView.config = cfg
        clockView.ensureGpuShaderReady()
        val dens = resources.displayMetrics.density
        val isShortLandscape = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels &&
            (resources.displayMetrics.heightPixels / dens) < 520f
        val wantTop = safeTopPx + ((if (isShortLandscape) 20f else 28f) + cfg.clockY).let { (it * dens).roundToInt() }
        val clp = clockContainer.layoutParams as? FrameLayout.LayoutParams
        if (clp != null && clp.topMargin != wantTop) {
            clp.topMargin = wantTop
            clockContainer.layoutParams = clp
        }
        applyClockAlignment()
        val art = clockView.activeArtifact
        val broken = art == null || art.alphaBmp.isRecycled || art.fieldBmp.isRecycled
        if (broken) {
            clockView.resetCommittedBootKey()
        }
        if (broken || forceRender || !clockView.isArtifactHealthy(cfg)) {
            scheduleClockRender(force = broken || forceRender)
        }
        if (hasInitialLayout && !isUnlocked) {
            updateMusicAndNotificationsLayout(animated = false)
            applyDepthAndLayerTransforms()
        }
        clockView.invalidate()
    }

    override fun onPause() {
        super.onPause()
        OClockNotificationListenerService.isAppForeground = false
        SystemOverlayService.onAppForegroundChanged(false)
        if (::iosNotifBanner.isInitialized) iosNotifBanner.dismiss(animated = false)
        mainHandler.removeCallbacks(launcherIntro)
        updatePermissionRequest?.let { mainHandler.removeCallbacks(it) }
        updatePermissionRequest = null
        if (::appUpdates.isInitialized) appUpdates.pause()
        perf.setVisible(false)
        media.setVisible(false)
        minuteTickRunnable?.let { mainHandler.removeCallbacks(it) }
    }

    override fun onStop() {
        if (::homeController.isInitialized) homeController.setVisible(false)
        if (::homeView.isInitialized) homeView.setActive(false)
        if (::passcodeOverlay.isInitialized) passcodeOverlay.resetToClosedState(notify = false)
        passcodeProgress = 0f
        if (::homeView.isInitialized) applyDepthAndLayerTransforms()
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::homeView.isInitialized) homeView.close()
        if (::homeController.isInitialized) homeController.close()
        if (::appUpdates.isInitialized) appUpdates.close()
        cancelDepthActivationFlow()
        smartWallToken++
        smartMorphAnim?.cancel()
        if (::harmonyAuraView.isInitialized) harmonyAuraView.cancelSweep()
        if (::harmonyPillView.isInitialized) harmonyPillView.hide(immediate = true)
        stageGlideAnim?.cancel()
        editorStageSpringRunning = false
        Choreographer.getInstance().removeFrameCallback(editorStageSpringCallback)
        clockHoldPendingRunnable?.let { mainHandler.removeCallbacks(it) }
        wallHoldPendingRunnable?.let { mainHandler.removeCallbacks(it) }
        springRunning = false
        Choreographer.getInstance().removeFrameCallback(layoutSpringCallback)
        try { unregisterReceiver(homeScreenReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(timeReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(batteryReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(powerSaveReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(volumeReceiver) } catch (_: Throwable) {}
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (_: Throwable) {}
        if (flashOn) setFlashlight(false)
        if (::controlBridge.isInitialized) controlBridge.shutdown()
        if (::controlCenterConfig.isInitialized) store.saveControlCenterConfig(controlCenterConfig)
        clockView.shutdown()
        MediaControllerPool.release(this, media)
        NotificationHubPool.release(this, notifHub)
        aiDepth.shutdown()
        if (::phoneShell.isInitialized) (phoneShell as? UnlockSwipeShell)?.releaseBannerSceneNode()
        // Shared PerfMonitor lives process-wide (v1.9.81); not shut down here.
        bgExecutor.shutdownNow()
        wallpaperSyncExecutor.shutdown()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && ::homeView.isInitialized) {
            homeView.trimMemoryCaches(aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }
}

/**
 * Isolates API 29+/33+ [RenderNode] calls from [MainActivity] bytecode verification on API 26–28.
 * Records all visible shell children beneath `iosNotifBanner` once as GPU display-list references
 * (zero CPU redraw of clean views) so the unlocked notification banner refracts every app, widget,
 * folder, status bar, and open sheet behind it at full 1:1 native screen resolution.
 */
@RequiresApi(33)
private class ShellBannerSceneRecorder {
    val node = RenderNode("OClockBannerScene")
    private var activeRec: Canvas? = null

    fun begin(w: Int, h: Int): Canvas {
        node.setPosition(0, 0, w, h)
        node.setClipToBounds(true)
        val rec = node.beginRecording(w, h)
        rec.enableZ()
        activeRec = rec
        return rec
    }

    fun end() {
        activeRec?.disableZ()
        activeRec = null
        node.endRecording()
    }

    fun enableZ(canvas: Canvas) {
        canvas.enableZ()
    }

    fun drawScene(canvas: Canvas) {
        canvas.drawRenderNode(node)
    }

    fun disableZ(canvas: Canvas) {
        canvas.disableZ()
    }

    fun hasDisplayList(): Boolean = node.hasDisplayList()

    fun discard() {
        if (node.hasDisplayList()) node.discardDisplayList()
    }
}
