package com.oclock.liquidglass

import android.app.Dialog
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Owns OClock's three window roles and reuses the existing Liquid Glass panel views. */
internal class OverlayController(private val service: SystemOverlayService) {
    private val context: Context = service.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private val backdrop = OverlayRuntimeState.backdrop
    private val store = StateStore(context)
    private val lockConfig = OverlayRuntimeState.lockConfig(store)
    private val controlCenterConfig = OverlayRuntimeState.controlCenterConfig(store)
    private val adaptiveTheme = AdaptiveTheme()
    private val perf = PerfMonitor.shared(context)
    private val backdropExecutor = Executors.newSingleThreadExecutor()
    private val attachedHosts = IdentityHashMap<View, OverlayWindowHost>()

    private var backend: OverlayWindowHost? = null
    private var started = false
    private var destroyed = false
    private var appForeground = OClockNotificationListenerService.isAppForeground
    private var foreignWindowSuppressed = SystemOverlayService.isForeignWindowSuppressed
    private var activePanel: OverlayPanelKind? = null
    private var suppressCloseCallback = false
    private var panelWindowAdded = false
    private var statusWindowAdded = false
    private var triggerStripWindowAdded = false
    private var eyeComfortWindowAdded = false
    private var volumeWindowAdded = false
    private var backdropLoadToken = 0
    private var lastForeignVolume = -1
    private var volumeCapsule: VolumeCapsuleView? = null
    private var volumeDialog: Dialog? = null
    private val screenCaptureListener: () -> Unit = {
        volumeCapsule?.takeIf { it.isShowing }?.invalidate()
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (appForeground || destroyed || intent?.action != "android.media.VOLUME_CHANGED_ACTION") return
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != android.media.AudioManager.STREAM_MUSIC) return
            val audio = service.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
            val current = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
            val maximum = max(1, audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC))
            val previous = lastForeignVolume
            lastForeignVolume = current
            if (volumeCapsule?.isShowing != true) ScreenCaptureBackdrop.freeze()
            if (!ensureVolumeWindow()) {
                ScreenCaptureBackdrop.unfreeze()
                return
            }
            volumeCapsule?.onExternalVolumeChanged(current, maximum)
            volumeCapsule?.invalidate()
            if (previous >= 0 && previous != current) volumeCapsule?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    private var sourceBackdropLoadToken: Int? = null
    private var pendingBlurKey: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var overlayBrightness = OverlayRuntimeState.controlBridgeState.sessionBrightness01

    // v1.9.88: the over-app status band mirrors the *system* status bar. Hidden system
    // bar (fullscreen video) → the band glides away; any visible system bar, including
    // Android's transient top-swipe reveal → the band glides back in.
    private var watchConcealed = false
    private var watchRevealUntilMs = 0L
    private var watchSampleScheduled = false
    private val watchEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val watchSampleTask = object : Runnable {
        override fun run() {
            watchSampleScheduled = false
            if (destroyed || !started) return
            // The band is only ever concealed over another app; when OClock's own launcher
            // is in front the sampler idles and `setAppForeground(false)` restarts it.
            if (appForeground) return
            evaluateWatchMode()
            scheduleWatchSample()
        }
    }
    private val watchHoldTask = Runnable { evaluateWatchMode(force = true) }

    val hasVisibleOverlayWindows: Boolean
        get() = !destroyed && !foreignWindowSuppressed && (statusWindowAdded || triggerStripWindowAdded || panelWindowAdded)

    private var statusBar: StatusBarView? = null
    private var triggerStrip: TriggerStrip? = null
    private var panelHost: FrameLayout? = null
    private var controlCenterView: ControlCenterOverlayView? = null
    private var notificationShadeView: NotificationShadeOverlayView? = null
    private var eyeComfortView: View? = null

    private lateinit var bridge: ControlDeviceBridge
    private lateinit var media: MediaController
    private lateinit var notificationHub: NotificationHub

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent != null) updateBatteryStatus(intent)
        }
    }

    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT ->
                    refreshWindowAvailability()
                Intent.ACTION_CONFIGURATION_CHANGED -> onConfigurationChanged()
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    updatePowerSaveStatus()
                    refreshControlCenterTiles()
                }
            }
            updateNetworkStatus()
            refreshControlCenterTiles()
        }
    }

    init {
        bridge = ControlDeviceBridge(
            activity = null,
            context = context,
            getCfg = { lockConfig },
            saveCfg = { store.save(lockConfig) },
            getFlashOn = { OverlayRuntimeState.flashOn },
            applyTorchExternal = { enabled -> setTorch(enabled) },
            onNotifyTorchLevelChanged = { refreshControlCenterTiles() },
            onApplyDndState = { enabled ->
                lockConfig.dnd = enabled
                store.save(lockConfig)
                refreshStatusBarTheme()
                refreshControlCenterTiles()
            },
            onApplyNightShift = { enabled, strength -> applyEyeComfort(enabled, strength) },
            onOpenCamera = { openCamera() },
            onOpenMusicLibrary = { launchMainActivity(MainActivity.ACTION_OVERLAY_OPEN_MUSIC_LIBRARY) },
            onOpenLockCustomizer = { launchMainActivity(MainActivity.ACTION_OVERLAY_OPEN_LOCK_CUSTOMIZER) },
            onLockDeviceScreen = { launchMainActivity(MainActivity.ACTION_OVERLAY_LOCK_SCREEN) },
            onPulseIsland = { message, _ -> showToast(message) },
            onShowToast = { message -> showToast(message) },
            onApplyOverlayWindowBrightness = { value -> applyWindowBrightness(value) },
            onApplyKeepScreenOn = { enabled -> applyKeepScreenOn(enabled) },
            runtimeState = OverlayRuntimeState.controlBridgeState
        )
        media = MediaControllerPool.acquire(context, this) { track, art, playing, position, duration ->
            if (!appForeground && activePanel == OverlayPanelKind.CONTROL_CENTER) {
                controlCenterView?.syncMediaState(track, art, playing, position, duration)
            }
        }
        notificationHub = NotificationHubPool.acquire(context, this)
    }

    fun start() {
        if (started || destroyed) return
        started = true
        ScreenCaptureBackdrop.addListener(screenCaptureListener)
        registerSystemReceivers()
        try {
            ContextCompat.registerReceiver(service, volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_EXPORTED)
        } catch (_: Throwable) {}
        bridge.applySessionWindowSettings()
        refreshWindowAvailability()
        if (!appForeground) prepareBackdrop()
        scheduleWatchSample(StatusBarWatchPolicy.SAMPLE_MS)
    }

    fun setAppForeground(foreground: Boolean) {
        if (destroyed || appForeground == foreground) return
        appForeground = foreground
        if (foreground) {
            // Close only when returning to OClock's launcher surface.
            closeActivePanelImmediately()
            volumeCapsule?.hideSmooth()
        } else {
            bridge.applySessionWindowSettings()
        }
        controlCenterView?.setLiveAppBackdrop(!foreground)
        notificationShadeView?.setLiveAppBackdrop(!foreground)
        // Returning to the launcher always restores the band; leaving may conceal it.
        if (foreground) {
            watchRevealUntilMs = 0L
            mainHandler.removeCallbacks(watchHoldTask)
        }
        refreshWindowAvailability()
        evaluateWatchMode(force = true)
        scheduleWatchSample(StatusBarWatchPolicy.SAMPLE_MS)
    }

    fun onOverlayHostAvailabilityChanged() {
        if (!destroyed && started) refreshWindowAvailability()
    }

    fun setForeignWindowSuppressed(suppressed: Boolean) {
        if (destroyed || foreignWindowSuppressed == suppressed) return
        foreignWindowSuppressed = suppressed
        refreshWindowAvailability()
    }

    fun onConfigurationChanged() {
        if (destroyed || !started) return
        // v1.9.92: panel geometry (grid columns, paddings, text sizes, page rail) is cached when
        // the views are built, so a rotation rebuilds them for the new orientation instead of
        // leaving landscape metrics behind in portrait — the reported "everything is wrong after
        // rotating back, panels overlap and the tiles are huge".
        rebuildPanelViewsForOrientation()
        refreshWindowAvailability()
        updateStatusBarWindowLayout()
        updateVolumeWindowLayout()
        panelHost?.let(::postApplyPanelInsets)
        refreshPanelBackdropForOrientation()
        evaluateWatchMode(force = true)
    }

    /**
     * v1.9.93: the blurred wallpaper is generated for the bounds it was captured at, so after a
     * rotation the panels kept stretching the previous orientation's blur — the reported
     * "the refraction does not update when I switch from landscape to portrait".
     */
    private fun refreshPanelBackdropForOrientation() {
        val wall = backdrop.wallBitmap?.takeIf { !it.isRecycled } ?: return
        val bounds = displayBoundsPx()
        val w = max(1, bounds.width())
        val h = max(1, bounds.height())
        val current = backdrop.blurredBitmap
        if (current != null && !current.isRecycled) {
            val landNow = w > h
            val landBlur = current.width > current.height
            if (landNow == landBlur) {
                // Same orientation: only the matrix needs to know the new bounds.
                backdrop.updateBlurredBackdrop(current, w, h, 1f)
                controlCenterView?.refreshGlass()
                notificationShadeView?.refreshGlass()
                return
            }
        }
        // Orientation flipped: a fresh blur for the new bounds (cached by size, ~240 px wide).
        backdropRefreshExecutor.execute {
            val blurred = try {
                LiquidGlassShaders.createSoftBlurredBackdrop(wall, null, false, w, h)
            } catch (_: Throwable) {
                null
            } ?: return@execute
            mainHandler.post {
                if (destroyed) return@post
                backdrop.updateBlurredBackdrop(blurred, w, h, 1f)
                controlCenterView?.refreshGlass()
                notificationShadeView?.refreshGlass()
                panelHost?.invalidate()
            }
        }
    }

    private val backdropRefreshExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "OClockBackdropRefresh").apply { isDaemon = true }
    }

    private var lastConfigOrientation = -1
    private var lastConfigWidthPx = 0
    private var lastConfigHeightPx = 0

    /**
     * v1.9.92: rebuilds both panel views (and their window) with the dp unit of the orientation
     * they are now drawn in, then re-opens the panel that was open before the rotation.
     */
    private fun rebuildPanelViewsForOrientation() {
        // Only a real orientation/size change invalidates the measured panels; uiMode, locale or
        // font-weight broadcasts must not throw a live panel away.
        val bounds = displayBoundsPx()
        val orientation = service.resources.configuration.orientation
        val changed = orientation != lastConfigOrientation ||
            bounds.width() != lastConfigWidthPx ||
            bounds.height() != lastConfigHeightPx
        lastConfigOrientation = orientation
        lastConfigWidthPx = bounds.width()
        lastConfigHeightPx = bounds.height()
        if (!changed) return
        val host = panelHost ?: return
        val wasOpen = activePanel?.takeIf { panelIsOpen(it) }
        closeActivePanelImmediately()
        if (panelWindowAdded) {
            removeWindow(host)
            panelWindowAdded = false
        }
        host.removeAllViews()
        panelHost = null
        controlCenterView = null
        notificationShadeView = null
        ensurePanelViews()
        // Re-open it animated: a freshly built panel starts at progress 0 (invisible).
        if (wasOpen != null) showPanelFromSystemUi(wasOpen)
    }

    /** Re-places the attached volume capsule after rotation / split-screen changes. */
    fun updateVolumeWindowLayout() {
        if (!destroyed) applyVolumeWindowPlacement()
    }

    private fun updateStatusBarWindowLayout() {
        val view = statusBar ?: return
        if (!statusWindowAdded) return
        val host = attachedHosts[view] ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        params.width = WindowManager.LayoutParams.MATCH_PARENT
        params.height = statusBarBandHeightPx()
        try { host.update(view, params) } catch (_: Throwable) {}
    }

    fun refreshWindowAvailability() {
        if (destroyed || !started) return
        val selected = OverlayWindowHost.resolve(context)
        val current = backend
        val changed = if (current == null) selected != null else !current.matches(selected)
        if (changed) {
            closeActivePanelImmediately()
            removeAllWindows()
            backend = selected
        }
        if (!shouldShowSystemWindows() || selected == null) {
            closeActivePanelImmediately()
            removeAllWindows()
            return
        }

        prepareBackdrop()
        ensureStatusBarViews()
        if (bridge.eyeComfortOn) ensureEyeComfortWindow() else removeEyeComfortWindow()
        ensureStatusBarWindow()
        evaluateWatchMode()
        scheduleWatchSample(StatusBarWatchPolicy.SAMPLE_MS)
    }

    private fun shouldShowSystemWindows(): Boolean {
        if (foreignWindowSuppressed) return false
        val interactive = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)
        val locked = runCatching { keyguardManager?.isKeyguardLocked == true }.getOrDefault(false)
        return interactive && !locked
    }

    private fun ensureStatusBarViews() {
        if (triggerStrip != null) return
        val status = StatusBarView(service).apply {
            setForceWhiteInk(true)
            // Opaque band masks OEM status icons beneath the accessibility overlay.
            setBackgroundColor(Color.rgb(18, 19, 22))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                statusBarBandHeightPx()
            )
            setOnControlCenterTrigger { openPanel(OverlayPanelKind.CONTROL_CENTER) }
            setOnNotificationShadeTrigger { openPanel(OverlayPanelKind.NOTIFICATIONS) }
            setOnNetworkTrigger { openPanel(OverlayPanelKind.CONTROL_CENTER) }
            setOnBatteryTrigger { openPanel(OverlayPanelKind.CONTROL_CENTER) }
        }
        val strip = TriggerStrip(
            context = service,
            statusBar = status,
            onSwipeStart = { kind, progress -> beginPanelGesture(kind, progress) },
            onSwipeProgress = { kind, progress -> updatePanelGesture(kind, progress) },
            onSwipeEnd = { kind, velocity, distance, cancelled ->
                finishPanelGesture(kind, velocity, distance, cancelled)
            }
        )
        ViewCompat.setOnApplyWindowInsetsListener(status) { _, insets ->
            onStatusBarInsets(insets)
            insets
        }
        statusBar = status
        triggerStrip = strip
        refreshStatusBarFromSystem()
    }

    private fun ensureStatusBarWindow(): Boolean {
        val view = statusBar ?: return false
        if (statusWindowAdded) return true
        statusWindowAdded = addWindow(view, makeStatusBarParams())
        if (statusWindowAdded) {
            // Never flash the band on a re-add: adopt the current mirror state instantly.
            applyWatchStatusBar(watchConcealed, animate = false)
        }
        return statusWindowAdded
    }

    private fun makeStatusBarParams(): WindowManager.LayoutParams =
        makeWindowParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = statusBarBandHeightPx(),
            touchable = false
        ).apply {
            if (backend?.isAccessibility != true) y = systemStatusBarHeightPx()
        }

    private fun ensureEyeComfortWindow(): Boolean {
        val currentBackend = backend ?: return false
        if (!bridge.eyeComfortOn) return false
        val view = eyeComfortView ?: View(service).apply {
            isClickable = false
            isFocusable = false
            setBackgroundColor(Color.TRANSPARENT)
        }.also { eyeComfortView = it }
        val strength = bridge.eyeComfortStrength.coerceIn(0f, 1f)
        val alpha = (strength * 86f).roundToInt().coerceIn(8, 96)
        view.setBackgroundColor(Color.argb(alpha, 255, 162, 46))
        if (eyeComfortWindowAdded) return true
        val params = makeWindowParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            touchable = false
        )
        eyeComfortWindowAdded = addWindow(view, params, currentBackend)
        return eyeComfortWindowAdded
    }

    private fun removeEyeComfortWindow() {
        eyeComfortView?.let(::removeWindow)
        eyeComfortWindowAdded = false
    }

    private fun ensurePanelViews() {
        if (panelHost != null) return
        val host = FrameLayout(service).apply {
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        val control = ControlCenterOverlayView(
            context = service,
            backdrop = backdrop,
            perf = perf,
            bridge = bridge,
            media = media,
            ccConfig = controlCenterConfig,
            onSaveConfig = { store.saveControlCenterConfig(controlCenterConfig) },
            onProgressChanged = { /* The service window has no Activity scene to transform. */ },
            onClosed = { onPanelClosed(OverlayPanelKind.CONTROL_CENTER) },
            onHaptic = { kind -> performOverlayHaptic(kind) }
        ).apply {
            setLiveAppBackdrop(!appForeground)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val shade = NotificationShadeOverlayView(
            context = service,
            backdrop = backdrop,
            perf = perf,
            hub = notificationHub
        ).apply {
            setLiveAppBackdrop(!appForeground)
            onProgressChanged = { /* The service window has no Activity scene to transform. */ }
            onClosed = { onPanelClosed(OverlayPanelKind.NOTIFICATIONS) }
            onDismissNotification = { id -> notificationHub.dismiss(id) }
            onClearAll = { notificationHub.clearAll() }
            onMuteApp = { item -> notificationHub.muteApp(item.packageName) }
            onUnmuteAllApps = { notificationHub.unmuteAllApps() }
            onCardTapped = { item ->
                if (OClockNotificationListenerService.sendContentIntent(service, item.id, item.packageName)) {
                    closePanelAnimated(OverlayPanelKind.NOTIFICATIONS)
                }
            }
            onRequestAccess = { notificationHub.openNotificationSettings() }
            onHaptic = { kind -> performOverlayHaptic(kind) }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        control.visibility = View.GONE
        shade.visibility = View.GONE
        host.addView(control)
        host.addView(shade)
        ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val top = max(cutout.top, dp(4f))
            val bottom = max(navigation.bottom, navigationBarHeightPx())
            control.applySafeInsets(top, bottom)
            shade.applySafeInsets(top, bottom)
            insets
        }

        controlCenterView = control
        notificationShadeView = shade
        panelHost = host
        control.applyWallpaperPalette(backdrop.wallBitmap)
        shade.applyWallpaperPalette(backdrop.wallBitmap)
        val palette = adaptiveColors()
        shade.applyTheme(palette.uiInk, palette.uiDim, palette.glassBg)
        shade.setNotifications(notificationHub.getItems(), null, null)
        notificationHub.setListener(this, object : NotificationHub.Listener {
            override fun onNotificationsUpdated(
                items: List<LockNotification>,
                added: LockNotification?,
                removedId: String?
            ) {
                if (!appForeground && activePanel == OverlayPanelKind.NOTIFICATIONS) {
                    notificationShadeView?.setNotifications(items, added, removedId)
                }
            }
        })
        media.emit()
        postApplyPanelInsets(host)
    }

    private fun postApplyPanelInsets(host: View) {
        host.post {
            if (!destroyed && host.isAttachedToWindow) ViewCompat.requestApplyInsets(host)
        }
    }

    private fun beginPanelGesture(kind: OverlayPanelKind, progress: Float): Boolean {
        if (destroyed || backend == null) return false
        // v1.9.90: over a fullscreen video the first pull asks for the status band (for a
        // few seconds) instead of covering the picture with a panel; a second pull, once
        // the band is back, opens the panel as usual.
        if (watchConcealed) {
            revealStatusBarBriefly()
            return false
        }
        if (!shouldShowSystemWindows()) return false
        if (!showPanelWindow(kind)) return false
        onSystemPanelOpened()
        setPanelInteractiveProgress(kind, progress)
        return true
    }

    private fun updatePanelGesture(kind: OverlayPanelKind, progress: Float) {
        if (activePanel != kind || appForeground) return
        setPanelInteractiveProgress(kind, progress)
    }

    private fun finishPanelGesture(kind: OverlayPanelKind, velocity: Float, distance: Float, cancelled: Boolean) {
        if (activePanel != kind) return
        when (kind) {
            OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.let { view ->
                if (cancelled) view.closeAnimated() else view.settleInteractive(velocity, distance)
            }
            OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.let { view ->
                if (cancelled) view.closeAnimated() else view.settleInteractive(velocity, distance)
            }
        }
    }

    private fun setPanelInteractiveProgress(kind: OverlayPanelKind, progress: Float) {
        when (kind) {
            OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.setInteractiveProgress(progress)
            OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.setInteractiveProgress(progress)
        }
    }

    private fun panelIsOpen(kind: OverlayPanelKind): Boolean = when (kind) {
        OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.isOpen == true
        OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.isOpen == true
    }

    private fun openPanel(kind: OverlayPanelKind) {
        if (!shouldShowSystemWindows() || destroyed || backend == null) return
        if (activePanel == kind && panelIsOpen(kind)) {
            closePanelAnimated(kind)
            return
        }
        if (!showPanelWindow(kind)) return
        onSystemPanelOpened()
        when (kind) {
            OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.openAnimated()
            OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.openAnimated()
        }
    }

    /** Replaces a native SystemUI shade opened over another app with the matching OClock panel. */
    fun showPanelFromSystemUi(kind: OverlayPanelKind) {
        if (!shouldShowSystemWindows() || destroyed || backend == null) return
        if (activePanel == kind && panelIsOpen(kind)) {
            SystemUiGuardService.dismissNotificationShade()
            return
        }
        if (!showPanelWindow(kind)) return
        onSystemPanelOpened()
        when (kind) {
            OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.openAnimated()
            OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.openAnimated()
        }
    }

    private fun showPanelWindow(kind: OverlayPanelKind): Boolean {
        ensurePanelViews()
        if (panelWindowAdded && activePanel != kind) closeActivePanelImmediately()
        val host = panelHost ?: return false
        if (!panelWindowAdded) {
            val params = makeWindowParams(
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                touchable = true
            ).apply {
                if (!appForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Blur the actual foreground app beneath OClock's translucent glass panels.
                    flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND
                    blurBehindRadius = dp(36f)
                    dimAmount = 0.12f
                }
            }
            panelWindowAdded = addWindow(host, params)
            if (!panelWindowAdded) {
                activePanel = null
                showToast("تعذّر إضافة نافذة مركز التحكم. راجع أذونات التراكب.")
                return false
            }
        }
        activePanel = kind
        // Leave the selected View GONE until its public open/interactive method prepares the session.
        controlCenterView?.visibility = View.GONE
        notificationShadeView?.visibility = View.GONE
        media.setVisible(true)
        media.emit()
        if (kind == OverlayPanelKind.NOTIFICATIONS) {
            notificationShadeView?.setNotifications(notificationHub.getItems(), null, null)
            notificationShadeView?.refreshAccessBadge()
        }
        return true
    }

    private fun closePanelAnimated(kind: OverlayPanelKind) {
        if (activePanel != kind) return
        when (kind) {
            OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.closeAnimated()
            OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.closeAnimated()
        }
    }

    private fun closeActivePanelImmediately() {
        val kind = activePanel
        if (kind != null) {
            suppressCloseCallback = true
            try {
                when (kind) {
                    OverlayPanelKind.CONTROL_CENTER -> controlCenterView?.closeImmediate()
                    OverlayPanelKind.NOTIFICATIONS -> notificationShadeView?.closeImmediate()
                }
            } catch (_: Throwable) {
            } finally {
                suppressCloseCallback = false
            }
        }
        activePanel = null
        removePanelWindow()
        if (!appForeground) media.setVisible(false)
    }

    private fun onPanelClosed(kind: OverlayPanelKind) {
        if (suppressCloseCallback || activePanel != kind) return
        activePanel = null
        removePanelWindow()
        if (!appForeground) media.setVisible(false)
    }

    private fun onSystemPanelOpened() {
        SystemUiGuardService.dismissNotificationShade()
    }

    private fun scheduleWatchSample(delayMs: Long = StatusBarWatchPolicy.SAMPLE_MS) {
        if (destroyed || !started || watchSampleScheduled) return
        watchSampleScheduled = true
        mainHandler.postDelayed(watchSampleTask, delayMs)
    }

    /** Window insets are the primary trigger: every dispatch re-checks the mirror. */
    private fun onStatusBarInsets(insets: WindowInsetsCompat) {
        if (destroyed || !started) return
        evaluateWatchMode()
        scheduleWatchSample(StatusBarWatchPolicy.DEBOUNCE_MS)
    }

    /**
     * v1.9.89: "is the system status bar on screen?" — answered by evidence, never by the
     * absence of evidence.
     *
     * v1.9.88 trusted the band's own window insets and made *them* the whole answer. That
     * is wrong on the draw-over-apps host: the band is placed **below** the real status bar
     * (`y = systemStatusBarHeightPx()`), so the status bar never overlaps its window, its
     * `statusBars()` visibility is always false, and the band hid over every app while the
     * launcher (which always keeps it) looked fine.
     *
     * So: our insets may only ever **prove the bar is visible**; hiding requires the same
     * "both system bars hidden" probe the iOS banner already trusts (which is exactly what
     * fires during fullscreen video and stops firing while Android shows its transient
     * bars after a top pull).
     */
    @Suppress("DEPRECATION")
    private fun systemStatusBarVisible(): Boolean {
        val view = statusBar
        val insets = if (view != null) runCatching { ViewCompat.getRootWindowInsets(view) }.getOrNull() else null
        if (insets != null && insets.isVisible(WindowInsetsCompat.Type.statusBars())) return true
        // The gesture strip starts at the real top edge (y = 0), so *its* insets overlap the
        // system status bar even on the draw-over-apps host where the band sits below it.
        // This is what makes Android's transient top-pull reveal visible to us.
        val stripInsets = triggerStrip?.let { runCatching { ViewCompat.getRootWindowInsets(it) }.getOrNull() }
        if (stripInsets != null && stripInsets.isVisible(WindowInsetsCompat.Type.statusBars())) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val legacy = runCatching { view?.rootWindowInsets }.getOrNull()
            if (legacy != null && legacy.systemWindowInsetTop > 0) return true
        }
        // Anything ambiguous keeps the band: only a genuinely immersive foreground app
        // (both system bars hidden) may conceal it.
        return !IosNotificationBannerOverlay.isForegroundImmersive(context)
    }

    private fun evaluateWatchMode(force: Boolean = false) {
        if (destroyed || !started) return
        // Two independent reveal sources, OR-ed: the system status bar being on screen,
        // and our own post-pull hold. Neither can ever force a hide.
        val holding = StatusBarWatchPolicy.holdActive(watchRevealUntilMs, SystemClock.uptimeMillis())
        val statusBarVisible = systemStatusBarVisible() || holding
        val concealed = StatusBarWatchPolicy.shouldConceal(
            statusBarVisible = statusBarVisible,
            appForeground = appForeground,
            locked = runCatching { keyguardManager?.isKeyguardLocked == true }.getOrDefault(false),
            interactive = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true),
            suppressed = foreignWindowSuppressed
        )
        val changed = concealed != watchConcealed
        watchConcealed = concealed
        if (changed || force) applyWatchStatusBar(concealed)
        // The strip follows the band: attached while the band is visible over another app
        // (a top pull then opens OClock's panel), detached while it is hidden so the
        // platform's own pull-to-reveal still works.
        updateGestureStrip()
    }

    /** The band's whole watch-mode motion: alpha + a short upward glide, one ease. */
    private fun applyWatchStatusBar(conceal: Boolean, animate: Boolean = true) {
        val view = statusBar ?: return
        triggerStrip?.bandInteractive = !conceal
        view.animate().cancel()
        val alpha = StatusBarWatchPolicy.alpha(conceal)
        val lift = if (conceal) StatusBarWatchPolicy.concealLiftPx(statusBarBandHeightPx())
        else StatusBarWatchPolicy.revealLiftPx()
        if (!animate || !statusWindowAdded) {
            view.alpha = alpha
            view.translationY = lift
            return
        }
        view.animate()
            .alpha(alpha)
            .translationY(lift)
            .setDuration(StatusBarWatchPolicy.durationMs(conceal))
            .setInterpolator(watchEase)
            .start()
    }

    /**
     * v1.9.88: a touch strip over the band so a top pull over any other app opens
     * OClock's own panel instead of SystemUI's Control Center (the reported
     * "system Control Center appears, OClock's does not respond").
     */
    private fun updateGestureStrip() {
        if (destroyed) return
        // v1.9.90: the strip stays attached for the whole over-app session, also while the
        // band is concealed — otherwise a top pull over a video went to SystemUI (its own
        // status bar appeared) and OClock's band only came back when the system shade was
        // dragged open.
        val shouldAttach = !appForeground && !foreignWindowSuppressed &&
            shouldShowSystemWindows() && backend != null && statusBar != null
        if (!shouldAttach) {
            removeGestureStrip()
            return
        }
        if (!ensureGestureStrip()) return
        val strip = triggerStrip ?: return
        strip.bandInteractive = !watchConcealed
        // Keep the window in sync with the band: full height (band + status bar) while the
        // band is on screen so panel pulls win, a thin edge target while it is parked away
        // so a tap on the video's own top controls is not swallowed.
        val desired = desiredGestureStripHeightPx()
        val params = strip.layoutParams as? WindowManager.LayoutParams ?: return
        if (params.height == desired) return
        params.height = desired
        attachedHosts[strip]?.let { host -> runCatching { host.update(strip, params) } }
    }

    private fun desiredGestureStripHeightPx(): Int {
        val density = service.resources.displayMetrics.density
        if (watchConcealed) return StatusBarWatchPolicy.gestureStripHeightPx(0, density)
        val bandOffset = if (backend?.isAccessibility != true) systemStatusBarHeightPx() else 0
        return StatusBarWatchPolicy.gestureStripHeightPx(statusBarBandHeightPx() + bandOffset, density)
    }

    private fun ensureGestureStrip(): Boolean {
        val strip = triggerStrip ?: return false
        strip.bandInteractive = !watchConcealed
        if (triggerStripWindowAdded) return true
        // The strip starts at the very top edge, so a pull that begins on the platform's
        // own status bar is ours: full height while the band is shown, thin while it is
        // parked away (see [desiredGestureStripHeightPx]).
        val params = makeWindowParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = desiredGestureStripHeightPx(),
            touchable = true
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = 0
            title = "OClockGestureStrip"
        }
        triggerStripWindowAdded = addWindow(strip, params)
        return triggerStripWindowAdded
    }

    private fun removeGestureStrip() {
        if (!triggerStripWindowAdded) return
        triggerStrip?.let(::removeWindow)
        triggerStripWindowAdded = false
        watchRevealUntilMs = 0L
        mainHandler.removeCallbacks(watchHoldTask)
    }

    /** One top pull over an immersive app: show the band for a few seconds, then tuck away. */
    private fun revealStatusBarBriefly() {
        watchRevealUntilMs = StatusBarWatchPolicy.holdUntil(SystemClock.uptimeMillis())
        mainHandler.removeCallbacks(watchHoldTask)
        mainHandler.postDelayed(watchHoldTask, StatusBarWatchPolicy.TRANSIENT_HOLD_MS)
        if (watchConcealed) {
            watchConcealed = false
            triggerStrip?.bandInteractive = true
            applyWatchStatusBar(conceal = false)
        }
    }

    /** Live, already-oriented display bounds (portrait or landscape). */
    private fun displayBoundsPx(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
            if (bounds != null && !bounds.isEmpty) return Rect(bounds)
        }
        val metrics = service.resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    /**
     * v1.9.87: derived from the live bounds instead of the portrait-only
     * `displayMetrics.heightPixels`, so the capsule is never pushed off the bottom edge
     * in landscape (the reported "تنقص من الأسفل" / wrong-place-in-landscape bug).
     */
    private fun volumeWindowParams(capsule: VolumeCapsuleView): WindowManager.LayoutParams {
        val bounds = displayBoundsPx()
        val height = VolumeCapsulePlacement.windowHeight(capsule.desiredHeightPx(), bounds.height())
        return makeWindowParams(capsule.desiredWidthPx(), height, touchable = true).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12f)
            y = VolumeCapsulePlacement.windowY(
                visibleHeightPx = bounds.height(),
                windowHeightPx = height,
                topInsetPx = statusBarBandHeightPx(),
                bottomInsetPx = navigationBarHeightPx()
            )
            title = "OClockVolumeCapsule"
        }
    }

    /** Moves an already attached capsule (rotation, split screen, insets change). */
    private fun applyVolumeWindowPlacement() {
        val capsule = volumeCapsule ?: return
        if (!volumeWindowAdded) return
        try {
            val params = volumeWindowParams(capsule)
            val dialogWindow = volumeDialog?.window
            if (dialogWindow != null) {
                dialogWindow.attributes = params
                return
            }
            val host = attachedHosts[capsule] ?: return
            host.update(capsule, params)
        } catch (_: Throwable) {
        }
    }

    private fun makeWindowParams(width: Int, height: Int, touchable: Boolean): WindowManager.LayoutParams {
        val currentBackend = backend ?: throw IllegalStateException("Overlay permission backend is unavailable")
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (bridge.keepScreenOn) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        return currentBackend.layoutParams(width, height, flags).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            screenBrightness = overlayBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun addWindow(
        view: View,
        params: WindowManager.LayoutParams,
        targetBackend: OverlayWindowHost? = backend
    ): Boolean {
        val selected = targetBackend ?: return false
        if (!selected.add(view, params)) return false
        attachedHosts[view] = selected
        return true
    }

    private fun removeWindow(view: View) {
        attachedHosts.remove(view)?.remove(view)
    }

    private fun removePanelWindow() {
        panelHost?.let(::removeWindow)
        panelWindowAdded = false
    }

    private fun removeStatusBarWindow() {
        triggerStrip?.let(::removeWindow)
        statusBar?.let(::removeWindow)
        statusWindowAdded = false
        triggerStripWindowAdded = false
        // Keep [watchConcealed] so a quick re-add stays invisible over a running video;
        // only the view offset is parked back at the resting slot for a clean re-attach.
        statusBar?.apply {
            animate().cancel()
            if (!watchConcealed) {
                alpha = 1f
                translationY = 0f
            }
        }
    }

    private fun removeAllWindows() {
        removePanelWindow()
        removeStatusBarWindow()
        val wasVolumeShowing = volumeCapsule?.isShowing == true
        volumeCapsule?.hideSmooth()
        if (wasVolumeShowing) ScreenCaptureBackdrop.unfreeze()
        dismissVolumeDialog()
        volumeCapsule?.let(::removeWindow)
        volumeWindowAdded = false
        volumeCapsule = null
        removeEyeComfortWindow()
    }

    private fun applyWindowBrightness(value: Float) {
        overlayBrightness = if (value == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) null else value
        updateAttachedWindowParams { params ->
            params.screenBrightness = value
        }
    }

    private fun applyKeepScreenOn(enabled: Boolean) {
        updateAttachedWindowParams { params ->
            if (enabled) params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            else params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
    }

    private fun updateAttachedWindowParams(update: (WindowManager.LayoutParams) -> Unit) {
        val views = listOfNotNull(statusBar, triggerStrip, panelHost, eyeComfortView)
        views.forEach { view ->
            val host = attachedHosts[view] ?: return@forEach
            val params = view.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            try {
                update(params)
                host.update(view, params)
            } catch (_: Throwable) {}
        }
    }

    private fun applyEyeComfort(enabled: Boolean, strength: Float) {
        if (destroyed) return
        if (!enabled || strength <= 0.01f) {
            removeEyeComfortWindow()
            return
        }
        // Slider updates only repaint the existing filter; do not detach the active panel mid-gesture.
        if (eyeComfortWindowAdded) {
            ensureEyeComfortWindow()
            return
        }

        val oldPanelAdded = panelWindowAdded
        val oldStatusAdded = statusWindowAdded
        val oldTriggerAdded = triggerStripWindowAdded
        // Add the filter beneath both interactive windows, preserving the current visual stack.
        if (oldPanelAdded) removePanelWindow()
        if (oldStatusAdded || oldTriggerAdded) removeStatusBarWindow()
        ensureEyeComfortWindow()
        if (shouldShowSystemWindows() && backend != null) {
            if (oldStatusAdded || oldTriggerAdded || statusBar != null) {
                ensureStatusBarWindow()
                updateGestureStrip()
            }
            if (oldPanelAdded && activePanel != null) {
                panelWindowAdded = addWindow(panelHost ?: return, makeWindowParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    touchable = true
                ))
            }
        }
    }

    private fun setTorch(enabled: Boolean) {
        OverlayRuntimeState.flashOn = enabled
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        try {
            val manager = cameraManager
            if (manager != null) {
                for (cameraId in manager.cameraIdList) {
                    val hasFlash = manager.getCameraCharacteristics(cameraId)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    if (hasFlash) {
                        manager.setTorchMode(cameraId, enabled)
                        break
                    }
                }
            }
        } catch (_: Throwable) {}
        refreshControlCenterTiles()
    }

    private fun openCamera() {
        val actions = arrayOf(
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA,
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
            MediaStore.ACTION_IMAGE_CAPTURE
        )
        for (action in actions) {
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Throwable) {}
        }
        showToast("لم يتم العثور على تطبيق الكاميرا في الهاتف")
    }

    private fun launchMainActivity(action: String) {
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                this.action = action
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            showToast("تعذّر فتح واجهة OClock")
        }
    }

    private fun showToast(message: String) {
        if (message.isBlank()) return
        mainHandler.post {
            if (!destroyed) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun performOverlayHaptic(kind: String) {
        val view = panelHost ?: triggerStrip ?: return
        val feedback = when (kind) {
            "heavy" -> HapticFeedbackConstants.LONG_PRESS
            "pop" -> HapticFeedbackConstants.KEYBOARD_TAP
            else -> HapticFeedbackConstants.VIRTUAL_KEY
        }
        try { view.performHapticFeedback(feedback) } catch (_: Throwable) {}
    }

    private fun refreshStatusBarFromSystem() {
        val view = statusBar ?: return
        val batteryIntent = try {
            service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) { null }
        if (batteryIntent != null) updateBatteryStatus(batteryIntent)
        updateNetworkStatus()
        updatePowerSaveStatus()
        refreshStatusBarTheme()
        if (!statusWindowAdded) view.invalidate()
    }

    private fun updateBatteryStatus(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        if (level < 0 || scale <= 0) return
        val percent = ((level * 100f) / scale).roundToInt().coerceIn(1, 100)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        statusBar?.updateBattery(percent, charging)
    }

    private fun updateNetworkStatus() {
        val view = statusBar ?: return
        val state = StatusBarNetworkPolicy.read(context)
        view.updateNetwork(state.label, state.isWifi, offline = !state.hasInternet, strength = state.signalLevel)
    }

    private fun updatePowerSaveStatus() {
        val enabled = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
        statusBar?.updatePowerSave(enabled)
    }

    private fun refreshStatusBarTheme() {
        val status = statusBar ?: return
        // Keep the overlay glyphs white against its opaque dark status band on every wallpaper.
        status.applyTheme(Color.WHITE, lockConfig.dnd)
    }

    private fun refreshControlCenterTiles() {
        if (!appForeground && activePanel == OverlayPanelKind.CONTROL_CENTER) {
            controlCenterView?.refreshTileStates()
        }
    }

    private fun adaptiveColors(): AdaptiveColors {
        val wall = backdrop.wallBitmap?.takeIf { !it.isRecycled }
            ?: WallpaperEngine.makeInstantBackdropPlaceholder(lockConfig.wall)
        val key = if (lockConfig.wall == "custom") "custom:${wall.generationId}" else lockConfig.wall
        return adaptiveTheme.sample(key, wall, lockConfig)
    }

    private fun prepareBackdrop() {
        if (destroyed || appForeground) return
        val width = max(1, service.resources.displayMetrics.widthPixels)
        val height = max(1, service.resources.displayMetrics.heightPixels)
        val currentWall = backdrop.wallBitmap?.takeIf { !it.isRecycled }
        if (currentWall != null) {
            val subject = if (lockConfig.depth && lockConfig.hasCustomSubject) {
                store.peekCachedCustomSubject()?.takeIf { !it.isRecycled }
            } else null
            backdrop.updateWallAndSubject(currentWall, subject, lockConfig.depth && subject != null, width, height, 1f)
            val depthEnabled = lockConfig.depth && subject != null
            val cachedBlur = LiquidGlassShaders.peekSoftBlurredBackdrop(currentWall, subject, depthEnabled, width, height)
            if (cachedBlur != null) {
                backdrop.updateBlurredBackdrop(cachedBlur, width, height, 1f)
            } else if (sourceBackdropLoadToken == null) {
                requestBackdropBlur(currentWall, subject, depthEnabled, width, height)
            }
            refreshOverlayBackdropViews(currentWall)
            return
        }

        val placeholder = WallpaperEngine.makeInstantBackdropPlaceholder(lockConfig.wall)
        backdrop.updateWallAndSubject(placeholder, null, false, width, height, 1f)
        backdrop.updateBlurredBackdrop(placeholder, width, height, 1f)
        refreshOverlayBackdropViews(placeholder)
        val token = ++backdropLoadToken
        sourceBackdropLoadToken = token
        pendingBlurKey = null
        val configSnapshot = lockConfig.copy()
        backdropExecutor.execute {
            val loaded = try {
                val customWall = if (configSnapshot.hasCustomWall) store.loadCustomWall() else null
                val customSubject = if (configSnapshot.hasCustomSubject) store.loadCustomSubject() else null
                val wall = WallpaperEngine.getWallpaper(configSnapshot.wall, customWall)
                val depthEnabled = configSnapshot.depth && customSubject != null
                val blur = LiquidGlassShaders.createSoftBlurredBackdrop(
                    wall, customSubject, depthEnabled, width, height
                )
                Triple(wall, customSubject, blur)
            } catch (_: Throwable) {
                null
            }
            mainHandler.post {
                if (sourceBackdropLoadToken == token) sourceBackdropLoadToken = null
                if (destroyed || token != backdropLoadToken || backdrop.wallBitmap !== placeholder) return@post
                val (wall, customSubject, blur) = loaded ?: return@post
                val depthEnabled = configSnapshot.depth && customSubject != null
                val currentWidth = max(1, service.resources.displayMetrics.widthPixels)
                val currentHeight = max(1, service.resources.displayMetrics.heightPixels)
                backdrop.updateWallAndSubject(wall, customSubject, depthEnabled, currentWidth, currentHeight, 1f)
                backdrop.updateBlurredBackdrop(blur, width, height, 1f)
                refreshOverlayBackdropViews(wall)
                if (!appForeground && (width != currentWidth || height != currentHeight)) prepareBackdrop()
            }
        }
    }

    private fun requestBackdropBlur(
        wall: android.graphics.Bitmap,
        subject: android.graphics.Bitmap?,
        depthEnabled: Boolean,
        width: Int,
        height: Int
    ) {
        val key = listOf(
            System.identityHashCode(wall), wall.generationId,
            subject?.generationId ?: -1, depthEnabled, width, height
        ).joinToString(":")
        if (pendingBlurKey == key) return
        pendingBlurKey = key
        val token = ++backdropLoadToken
        backdropExecutor.execute {
            val blur = try {
                LiquidGlassShaders.createSoftBlurredBackdrop(wall, subject, depthEnabled, width, height)
            } catch (_: Throwable) {
                null
            }
            mainHandler.post {
                if (pendingBlurKey == key) pendingBlurKey = null
                if (destroyed || token != backdropLoadToken || backdrop.wallBitmap !== wall || blur == null) return@post
                backdrop.updateBlurredBackdrop(blur, width, height, 1f)
                refreshOverlayBackdropViews(wall)
            }
        }
    }

    private fun refreshOverlayBackdropViews(wall: android.graphics.Bitmap) {
        if (destroyed) return
        controlCenterView?.applyWallpaperPalette(wall)
        notificationShadeView?.applyWallpaperPalette(wall)
        val colors = adaptiveColors()
        notificationShadeView?.applyTheme(colors.uiInk, colors.uiDim, colors.glassBg)
        statusBar?.applyTheme(colors.uiInk, lockConfig.dnd)
        controlCenterView?.refreshGlass()
        notificationShadeView?.refreshGlass()
    }

    private fun registerSystemReceivers() {
        try {
            ContextCompat.registerReceiver(
                service,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )?.let(::updateBatteryStatus)
        } catch (_: Throwable) {}
        try {
            ContextCompat.registerReceiver(
                service,
                systemStateReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
                    addAction("android.net.wifi.WIFI_STATE_CHANGED")
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                    addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                },
                ContextCompat.RECEIVER_EXPORTED
            )
        } catch (_: Throwable) {}
        try {
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        bridge.clearNetworkOverridesOnExternalChange()
                        updateNetworkStatus()
                        refreshControlCenterTiles()
                    }
                }
                override fun onLost(network: Network) {
                    mainHandler.post {
                        bridge.clearNetworkOverridesOnExternalChange()
                        updateNetworkStatus()
                        refreshControlCenterTiles()
                    }
                }
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    mainHandler.post {
                        updateNetworkStatus()
                        refreshControlCenterTiles()
                    }
                }
            }
            connectivity?.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: Throwable) {}
    }

    internal fun onForeignVolumeKey(direction: Int): Boolean {
        if (destroyed || !started || appForeground || foreignWindowSuppressed) return false
        if (!VolumeKeyCapturePolicy.isEnabled(context)) return false
        return try {
            if (!ensureVolumeWindow()) return false
            val audio = service.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return false
            val stream = VolumeKeyCapturePolicy.resolveStream(audio)
            val capsule = volumeCapsule ?: return false
            capsule.useStream(stream)
            val before = audio.getStreamVolume(stream)
            audio.adjustStreamVolume(stream, direction, 0)
            val current = audio.getStreamVolume(stream)
            val maximum = max(1, audio.getStreamMaxVolume(stream))
            val edge = current == before && (direction == android.media.AudioManager.ADJUST_RAISE && current >= maximum ||
                direction == android.media.AudioManager.ADJUST_LOWER && current <= 0)
            if (!capsule.isShowing) ScreenCaptureBackdrop.freeze()
            capsule.showFromHardwareKey(current, maximum, direction, edge)
            perf.setOverlayCapsuleVisible(true)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureVolumeWindow(): Boolean {
        val currentBackend = backend ?: return false
        var capsule = volumeCapsule
        if (capsule == null) {
            capsule = VolumeCapsuleView(
                service,
                onHaptic = { },
                onHidden = {
                    ScreenCaptureBackdrop.unfreeze()
                    perf.setOverlayCapsuleVisible(false)
                }
            )
            volumeCapsule = capsule
            val theme = adaptiveColors()
            capsule.applyTheme(theme.isLight, theme.uiInk)
            capsule.layoutParams = FrameLayout.LayoutParams(capsule.desiredWidthPx(), capsule.desiredHeightPx())
        }
        if (volumeWindowAdded) {
            // Re-place on every show so a rotation between two volume presses is picked up.
            applyVolumeWindowPlacement()
            return true
        }
        volumeWindowAdded = showVolumeWindow(capsule, volumeWindowParams(capsule), currentBackend)
        return volumeWindowAdded
    }

    /**
     * Hosts the over-app capsule in a translucent Dialog window. The capsule
     * paints a flat dark iOS-style material (v1.9.75), so no OS blur is
     * requested — lighter, and the pill shape is identical. Falls back to the plain
     * WindowManager window whenever Dialog hosting is unavailable (e.g. the
     * accessibility backend is in use without the overlay permission).
     */
    private fun showVolumeWindow(
        capsule: VolumeCapsuleView,
        params: WindowManager.LayoutParams,
        targetBackend: OverlayWindowHost
    ): Boolean {
        try {
            val dialog = Dialog(ContextThemeWrapper(service, android.R.style.Theme_Translucent_NoTitleBar))
            dialog.setContentView(capsule)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            val win = dialog.window ?: return addWindow(capsule, params, targetBackend)
            win.attributes = params
            // Dialogs own a Window, which is what makes shape-clipped window
            // background blur available; force the application overlay type so
            // the blur works over other apps wherever the permission exists.
            win.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            win.setDimAmount(0f)
            // v1.9.81: clear the Dialog window background so no black
            // rectangle is painted behind the capsule over other apps.
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            capsule.layoutParams = FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            dialog.setOnDismissListener {
                if (volumeDialog === dialog) {
                    volumeDialog = null
                    volumeWindowAdded = false
                }
            }
            dialog.show()
            volumeDialog = dialog
            return true
        } catch (_: Throwable) {
            volumeDialog = null
            return addWindow(capsule, params, targetBackend)
        }
    }

    private fun dismissVolumeDialog() {
        val dialog = volumeDialog
        volumeDialog = null
        if (dialog != null) {
            try { dialog.dismiss() } catch (_: Throwable) {}
        }
    }

    private fun unregisterSystemReceivers() {
        try { service.unregisterReceiver(volumeReceiver) } catch (_: Throwable) {}
        try { service.unregisterReceiver(batteryReceiver) } catch (_: Throwable) {}
        try { service.unregisterReceiver(systemStateReceiver) } catch (_: Throwable) {}
        try {
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { connectivity?.unregisterNetworkCallback(it) }
        } catch (_: Throwable) {}
        networkCallback = null
    }

    private fun statusBarBandHeightPx(): Int = max(dp(30f), systemStatusBarHeightPx())

    private fun systemStatusBarHeightPx(): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) runCatching { context.resources.getDimensionPixelSize(id) }.getOrDefault(dp(24f)) else dp(24f)
    }

    private fun navigationBarHeightPx(): Int {
        val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id != 0) runCatching { context.resources.getDimensionPixelSize(id) }.getOrDefault(dp(14f)) else dp(14f)
    }

    private fun dp(value: Float): Int = (value * service.resources.displayMetrics.density).roundToInt()

    fun shutdown() {
        if (destroyed) return
        destroyed = true
        ScreenCaptureBackdrop.removeListener(screenCaptureListener)
        backdropLoadToken++
        closeActivePanelImmediately()
        removeAllWindows()
        unregisterSystemReceivers()
        mainHandler.removeCallbacks(watchSampleTask)
        mainHandler.removeCallbacks(watchHoldTask)
        watchSampleScheduled = false
        watchConcealed = false
        watchRevealUntilMs = 0L
        bridge.setTimerTickListener(null)
        bridge.shutdown()
        // Shared PerfMonitor lives process-wide (v1.9.81); not shut down here.
        backdropExecutor.shutdownNow()
        if (!OClockNotificationListenerService.isAppForeground) media.setVisible(false)
        MediaControllerPool.release(this, media)
        NotificationHubPool.release(this, notificationHub)
        triggerStrip?.release()
        panelHost = null
        controlCenterView = null
        notificationShadeView = null
        triggerStrip = null
        statusBar = null
        eyeComfortView = null
    }

}

/** Independent touch-only window aligned over the non-touchable StatusBarView window. */
@Suppress("ClickableViewAccessibility")
private class TriggerStrip(
    context: Context,
    private val statusBar: StatusBarView,
    private val onSwipeStart: (OverlayPanelKind, Float) -> Boolean,
    private val onSwipeProgress: (OverlayPanelKind, Float) -> Unit,
    private val onSwipeEnd: (OverlayPanelKind, Float, Float, Boolean) -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var tracking = false
    private var intercepted = false
    private var forwardingTouches = false
    private var horizontalGesture = false
    private var gestureSuppressed = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downLocalX = 0f
    private var downY = 0f
    private var activeKind: OverlayPanelKind? = null
    /**
     * v1.9.87: while the band is parked off-screen (watch mode) a tap on the thin edge
     * strip must not reach the invisible chips underneath. The controller flips this
     * together with the conceal animation.
     */
    var bandInteractive: Boolean = true
    private val velocityTracker = VelocityTracker.obtain()

    init {
        isClickable = true
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (30f * density).roundToInt())
    }

    /**
     * v1.9.90: all gesture detection happens here, not in [onInterceptTouchEvent].
     *
     * The strip is a childless ViewGroup, so once it consumes ACTION_DOWN itself the
     * framework stops calling `onInterceptTouchEvent` (there is no child touch target to
     * intercept for) — which is why every top pull over an app was forwarded to the
     * (invisible) band and OClock's Control Center never opened. Detecting the drag in
     * `onTouchEvent` is what makes the over-app pull work.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        velocityTracker.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearGestureState()
                activePointerId = event.getPointerId(0)
                downX = event.rawX
                downLocalX = event.x
                downY = event.rawY
                tracking = true
                forwardingTouches = bandInteractive
                if (forwardingTouches) forwardTouchToStatusBar(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val started = activeKind
                if (started != null) {
                    onSwipeProgress(started, progressFor(event))
                } else if (!maybeStartGesture(event)) {
                    if (forwardingTouches) forwardTouchToStatusBar(event)
                } else {
                    activeKind?.let { onSwipeProgress(it, progressFor(event)) }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    finishGesture(event, cancelled = true)
                } else if (forwardingTouches) {
                    forwardTouchToStatusBar(event)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finishGesture(event, cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL)
                return true
            }
        }
        return true
    }

    /** Converts a downward drag on the strip into an OClock panel drag (or suppresses it). */
    private fun maybeStartGesture(event: MotionEvent): Boolean {
        if (!tracking || horizontalGesture || gestureSuppressed || activeKind != null) return false
        val index = event.findPointerIndex(activePointerId)
        if (index < 0) return false
        val dx = event.getX(index) - downLocalX
        val dy = event.rawY - downY
        if (abs(dx) > slop && abs(dx) > abs(dy) * 1.05f) {
            horizontalGesture = true
            return false
        }
        if (dy < slop * 0.85f || dy <= abs(dx) * 1.05f) return false
        // Unchanged v1.9.56 side mapping: top-left pull = control center,
        // top-right pull = notifications.
        val panel = if (downX < resources.displayMetrics.widthPixels * 0.5f) {
            OverlayPanelKind.CONTROL_CENTER
        } else {
            OverlayPanelKind.NOTIFICATIONS
        }
        cancelForwardedStatusTouch(event)
        forwardingTouches = false
        return if (onSwipeStart(panel, progressFor(event))) {
            activeKind = panel
            true
        } else {
            // The controller asked for the band instead (watch mode) or refused: swallow
            // the rest of this drag so nothing else reacts to it.
            gestureSuppressed = true
            false
        }
    }

    private fun progressFor(event: MotionEvent): Float =
        ((event.rawY - downY - slop * 0.35f) / travelPx()).coerceIn(0f, 1.04f)

    private fun travelPx(): Float = max(200f * density, resources.displayMetrics.heightPixels * 0.34f)

    private fun finishGesture(event: MotionEvent, cancelled: Boolean) {
        val kind = activeKind
        if (kind != null) {
            velocityTracker.computeCurrentVelocity(1000)
            onSwipeEnd(kind, if (cancelled) 0f else velocityTracker.yVelocity, max(0f, event.rawY - downY), cancelled)
        } else if (forwardingTouches) {
            forwardTouchToStatusBar(event)
        }
        clearGestureState()
    }

    private fun forwardTouchToStatusBar(event: MotionEvent) {
        // Both top windows share the same screen origin; dispatch synchronously without cloning.
        try { statusBar.dispatchTouchEvent(event) } catch (_: Throwable) {}
    }

    private fun cancelForwardedStatusTouch(event: MotionEvent) {
        if (!forwardingTouches) return
        val originalAction = event.action
        try {
            event.action = MotionEvent.ACTION_CANCEL
            statusBar.dispatchTouchEvent(event)
        } catch (_: Throwable) {
        } finally {
            event.action = originalAction
        }
    }

    private fun clearGestureState() {
        tracking = false
        intercepted = false
        forwardingTouches = false
        horizontalGesture = false
        gestureSuppressed = false
        activeKind = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        clearVelocityTracker()
    }

    private fun clearVelocityTracker() {
        velocityTracker.clear()
    }

    fun release() {
        clearGestureState()
        velocityTracker.recycle()
    }
}
