package com.oclock.liquidglass

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Choreographer
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

class PerfMonitor(private val context: Context) : Choreographer.FrameCallback {
    private val startedWallMs = System.currentTimeMillis()
    private val startedMonoMs = SystemClock.elapsedRealtime()
    private val memExecutor = Executors.newSingleThreadExecutor()

    private var running = false
    private var visible = true
    /** Only run the per-frame Choreographer loop & /proc/smaps memory polls when diagnostics UI or recording is active. */
    @Volatile private var samplingActive = false
    @Volatile private var manualSampling = false
    @Volatile private var editorSampling = false
    @Volatile private var recordingSession = false
    private var recordingSource = "home"
    private var sessionStartMonoMs = startedMonoMs
    private var sessionStartWallMs = startedWallMs

    @Volatile private var refreshRateHz = 60f
    private var frameBudgetMs = 16.67
    private var dropThresholdMs = 24.0
    private var severeThresholdMs = 50.0

    private var lastFrameNs = 0L
    private var lastMemPollMs = 0L
    private var lastSampleMs = 0L

    private var totalFrames = 0L
    private var dropped24 = 0L
    private var jank50 = 0L
    private var rateDrops = 0L
    private var rateSevere = 0L
    private var maxFrameGapMs = 0.0
    private var totalFrameSumMs = 0.0
    private var currentFps = 60.0

    private val recentFrameBuf = DoubleArray(120)
    private var recentHead = 0
    private var recentCount = 0
    private var recentSumMs = 0.0

    // Fixed 8-bucket frame duration histogram: <9, 9-13, 13-17, 17-25, 25-34, 34-50, 50-100, >100 ms.
    private val histCounts = LongArray(8)
    private val timeline = ArrayDeque<JSONObject>(240)
    private val consumers = LinkedHashMap<String, ConsumerStats>()

    // Live Home/Lock context fields (primitive-only, zero allocation).
    @Volatile private var ctxScene = "lock"
    @Volatile private var ctxPage = 0
    @Volatile private var ctxPageCount = 1
    @Volatile private var ctxEditing = false
    @Volatile private var ctxJiggling = false
    @Volatile private var ctxPaging = false
    @Volatile private var ctxBannerVisible = false
    @Volatile private var ctxOverlayCapsule = false
    @Volatile private var ctxDragging = false
    @Volatile private var ctxResizing = false
    @Volatile private var ctxMenuOpen = false
    @Volatile private var ctxFolderOpen = false
    @Volatile private var ctxVisibleItems = 0
    @Volatile private var ctxVisibleGlass = 0
    @Volatile private var ctxVisibleWidgets = 0

    // Per-frame lightweight counters (reset at each doFrame; zero allocation).
    private var frameGlassInvalidates = 0
    private var frameGlassDraws = 0
    private var framePreDrawChecks = 0
    private var frameBannerCaptures = 0
    // Most recent recorded work segment anywhere (drop-cause attribution
    // for gaps whose own frame carried no measured work).
    private var lastWorkName = ""
    private var lastWorkMs = 0.0
    private var lastWorkMonoMs = 0L
    private var totalGlassInvalidates = 0L
    private var totalGlassDraws = 0L
    private var totalPreDrawChecks = 0L
    private var totalBannerCaptures = 0L

    // Fixed-size per-frame work accumulator (16 slots, avoids HashMap/JSON alloc on smooth frames).
    private val frameWorkNames = arrayOfNulls<String>(16)
    private val frameWorkMs = DoubleArray(16)
    private val frameWorkCalls = IntArray(16)
    private var frameWorkCount = 0

    // Interaction trace & frame-drop correlation rings.
    private val interactions = ArrayDeque<JSONObject>(400)
    private var totalInteractions = 0L
    private val frameDrops = ArrayDeque<JSONObject>(300)
    private var lastActionType = "none"
    private var lastActionDetail = ""
    private var lastActionMonoMs = 0L

    // Per-scenario aggregated metrics (e.g. home_edit_jiggle_scroll vs home_scroll vs home_idle).
    private val scenarios = LinkedHashMap<String, ScenarioStats>()

    @Volatile private var totalPssMb = 0.0
    @Volatile private var nativeHeapMb = 0.0
    @Volatile private var dalvikPssMb = 0.0
    @Volatile private var availRamMb = 0.0
    @Volatile private var gpuFieldCacheBytes = 0L

    private var configProvider: (() -> LockConfig)? = null
    private var listener: ((SummarySnapshot) -> Unit)? = null

    data class ConsumerStats(
        var calls: Long = 0,
        var totalMs: Double = 0.0,
        var maxMs: Double = 0.0,
        var lastMs: Double = 0.0
    )

    class ScenarioStats {
        var frames: Long = 0
        var sumMs: Double = 0.0
        var maxMs: Double = 0.0
        var drops: Long = 0
        var severe: Long = 0
        var glassInvalidates: Long = 0
        var glassDraws: Long = 0
        var preDrawChecks: Long = 0
        // Ring of last 120 frame durations inside this scenario for p95/p99 FPS estimation.
        val sampleBuf = DoubleArray(120)
        var sampleHead = 0
        var sampleCount = 0
    }

    data class ConsumerRow(
        val name: String,
        val calls: Long,
        val totalMs: Double,
        val avgMs: Double,
        val maxMs: Double
    )

    data class ScenarioRow(
        val key: String,
        val frames: Long,
        val avgFps: Int,
        val low5Fps: Int,
        val avgMs: Double,
        val maxMs: Double,
        val drops: Long,
        val severe: Long,
        val avgGlassInvPerFrame: Double
    )

    data class DropRow(
        val tSec: Double,
        val dtMs: Double,
        val fpsInst: Int,
        val scenario: String,
        val page: Int,
        val lastAction: String,
        val glassInvalidates: Int,
        val topWork: String
    )

    data class SummarySnapshot(
        val currentFps: Int,
        val avgFps: Int,
        val low5Fps: Int,
        val dropped24: Long,
        val jank50: Long,
        val totalPssMb: Double,
        val gpuCacheMb: Double,
        val engineLabel: String,
        val uptimeSec: Long,
        val refreshRateHz: Int = 60,
        val rateDrops: Long = 0,
        val rateSevere: Long = 0,
        val maxFrameGapMs: Double = 0.0,
        val interactionCount: Long = 0,
        val isRecording: Boolean = false,
        val activeScenario: String = "lock"
    )

    fun setListener(cb: ((SummarySnapshot) -> Unit)?) {
        listener = cb
    }

    fun setConfigProvider(provider: (() -> LockConfig)?) {
        configProvider = provider
    }

    fun setCacheBytes(bytes: Long) {
        gpuFieldCacheBytes = max(0L, bytes)
    }

    /** Configure display refresh rate so frame-drop thresholds match 60/90/120Hz panels accurately. */
    fun updateRefreshRate(hz: Float) {
        val safe = if (hz.isFinite() && hz in 30f..240f) hz else 60f
        refreshRateHz = safe
        frameBudgetMs = 1000.0 / safe.toDouble()
        dropThresholdMs = max(12.5, frameBudgetMs * 1.48)
        severeThresholdMs = max(25.0, frameBudgetMs * 2.85)
    }

    fun start() {
        if (running) return
        running = true
        visible = true
        lastFrameNs = 0L
        syncChoreographer()
    }

    /** Enable/disable active VSync + memory sampling (kept off during normal home/lock use for zero idle CPU drain). */
    fun setSamplingActive(active: Boolean) {
        manualSampling = active
        recomputeSamplingActive()
    }

    /** Called by the lock-screen EditorSheet so closing it never interrupts an active Home recording session. */
    fun setEditorSampling(open: Boolean) {
        editorSampling = open
        recomputeSamplingActive()
    }

    /** Begin a continuous diagnostics capture session that keeps running while navigating the Home screen. */
    fun startRecordingSession(source: String = "home", resetStats: Boolean = true) {
        recordingSource = source
        if (resetStats) reset()
        sessionStartMonoMs = SystemClock.elapsedRealtime()
        sessionStartWallMs = System.currentTimeMillis()
        recordingSession = true
        recomputeSamplingActive()
        recordInteraction("session_start", "source=$source,hz=${refreshRateHz.roundToInt()}")
        notifyListener()
    }

    /** Stop the continuous recording session and return to zero idle overhead. */
    fun stopRecordingSession() {
        if (!recordingSession) return
        recordInteraction("session_stop", "frames=$totalFrames,drops=$rateDrops,severe=$rateSevere")
        recordingSession = false
        recomputeSamplingActive()
        notifyListener()
    }

    val isRecordingSession: Boolean get() = recordingSession
    val isSamplingActive: Boolean get() = samplingActive

    private fun recomputeSamplingActive() {
        val want = manualSampling || editorSampling || recordingSession
        if (samplingActive == want) return
        samplingActive = want
        lastFrameNs = 0L
        resetCurrentFrameCounters()
        syncChoreographer()
        if (want && running && visible) {
            lastMemPollMs = SystemClock.elapsedRealtime()
            pollMemoryAsync()
        }
    }

    private fun syncChoreographer() {
        Choreographer.getInstance().removeFrameCallback(this)
        // v1.9.81: a recording session keeps the frame loop alive even while
        // the launcher activity is paused behind other apps, so the trace
        // covers the whole foreground switch instead of a silent hole.
        if (running && samplingActive && (visible || recordingSession)) {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun setVisible(v: Boolean) {
        val changed = visible != v
        visible = v
        if (!recordingSession) {
            // Legacy behavior outside a recording session: fully park the loop.
            lastFrameNs = 0L
            resetCurrentFrameCounters()
        }
        syncChoreographer()
        if (changed && recordingSession) {
            recordInteraction(if (v) "app_foreground" else "app_background", "recording_continues")
        }
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    fun shutdown() {
        stop()
        memExecutor.shutdownNow()
    }

    /** Update active launcher state without allocating any objects. */
    fun setHomeContext(
        scene: String,
        page: Int = ctxPage,
        pageCount: Int = ctxPageCount,
        editing: Boolean = ctxEditing,
        jiggling: Boolean = ctxJiggling,
        paging: Boolean = ctxPaging,
        bannerVisible: Boolean = ctxBannerVisible,
        dragging: Boolean = ctxDragging,
        resizing: Boolean = ctxResizing,
        menuOpen: Boolean = ctxMenuOpen,
        folderOpen: Boolean = ctxFolderOpen,
        visibleItems: Int = ctxVisibleItems,
        visibleGlass: Int = ctxVisibleGlass,
        visibleWidgets: Int = ctxVisibleWidgets
    ) {
        ctxScene = scene
        ctxPage = page
        ctxPageCount = pageCount
        ctxEditing = editing
        ctxJiggling = jiggling
        ctxPaging = paging
        ctxBannerVisible = bannerVisible
        ctxDragging = dragging
        ctxResizing = resizing
        ctxMenuOpen = menuOpen
        ctxFolderOpen = folderOpen
        ctxVisibleItems = visibleItems
        ctxVisibleGlass = visibleGlass
        ctxVisibleWidgets = visibleWidgets
    }

    fun setBannerVisibleContext(visible: Boolean) {
        ctxBannerVisible = visible
    }

    fun setOverlayCapsuleVisible(visible: Boolean) {
        ctxOverlayCapsule = visible
    }

    private fun currentScenarioKey(): String = when {
        // v1.9.81: while the launcher is behind other apps the session keeps
        // recording and classifies frames by what is actually on screen.
        !visible && recordingSession -> when {
            ctxBannerVisible -> "overlay_banner"
            ctxOverlayCapsule -> "overlay_capsule"
            else -> "away_other_app"
        }
        ctxScene == "lock" -> "lock"
        ctxMenuOpen -> "home_menu_morph"
        ctxDragging || ctxResizing -> "home_drag_resize"
        ctxFolderOpen -> "home_folder"
        ctxScene == "home_search" -> "home_search"
        ctxScene == "home_sheet" -> "home_sheet"
        ctxEditing && ctxJiggling && ctxPaging -> "home_edit_jiggle_scroll"
        ctxEditing && ctxJiggling -> "home_edit_jiggle_idle"
        ctxEditing && ctxPaging -> "home_edit_scroll"
        ctxBannerVisible && ctxPaging -> "home_banner_scroll"
        ctxPaging -> "home_scroll"
        ctxBannerVisible -> "home_banner_idle"
        else -> "home_idle"
    }

    fun noteGlassInvalidate() {
        if (!samplingActive) return
        frameGlassInvalidates += 1
        totalGlassInvalidates += 1
    }

    fun noteGlassDraw() {
        if (!samplingActive) return
        frameGlassDraws += 1
        totalGlassDraws += 1
    }

    fun notePreDrawCheck() {
        if (!samplingActive) return
        framePreDrawChecks += 1
        totalPreDrawChecks += 1
    }

    fun noteBannerCapture() {
        if (!samplingActive) return
        frameBannerCaptures += 1
        totalBannerCaptures += 1
    }

    /** Record a user tap, swipe, long-press, page change, or mode switch for drop correlation. */
    fun recordInteraction(
        type: String,
        detail: String = "",
        x: Float = Float.NaN,
        y: Float = Float.NaN,
        extraMs: Double = Double.NaN
    ) {
        if (!samplingActive) return
        val nowMono = SystemClock.elapsedRealtime()
        val relMs = max(0L, nowMono - sessionStartMonoMs)
        val scenario = currentScenarioKey()
        synchronized(this) {
            totalInteractions += 1
            lastActionType = type
            lastActionDetail = detail
            lastActionMonoMs = nowMono
            val obj = JSONObject().apply {
                put("tMs", relMs)
                put("type", type)
                if (detail.isNotEmpty()) put("detail", detail)
                put("scenario", scenario)
                put("page", ctxPage)
                put("editing", ctxEditing)
                put("jiggling", ctxJiggling)
                put("paging", ctxPaging)
                put("banner", ctxBannerVisible)
                put("away", !visible)
                put("fps", currentFps.roundToInt())
                if (!x.isNaN() && !y.isNaN()) {
                    put("x", x.roundToInt())
                    put("y", y.roundToInt())
                }
                if (!extraMs.isNaN()) {
                    put("durMs", round1(extraMs))
                }
            }
            if (interactions.size >= MAX_INTERACTIONS) interactions.removeFirst()
            interactions.addLast(obj)
        }
    }

    fun recordWork(name: String, ms: Double) {
        if (!samplingActive) return
        synchronized(consumers) {
            val s = consumers.getOrPut(name) { ConsumerStats() }
            s.calls += 1
            s.totalMs += ms
            s.lastMs = ms
            lastWorkName = name
            lastWorkMs = ms
            lastWorkMonoMs = SystemClock.elapsedRealtime()
            if (ms > s.maxMs) s.maxMs = ms
            // Accumulate into the active frame's fixed slot table so dropped frames show exact culprit.
            var found = -1
            for (i in 0 until frameWorkCount) {
                if (frameWorkNames[i] == name) {
                    found = i
                    break
                }
            }
            if (found >= 0) {
                frameWorkMs[found] += ms
                frameWorkCalls[found] += 1
            } else if (frameWorkCount < frameWorkNames.size) {
                val idx = frameWorkCount++
                frameWorkNames[idx] = name
                frameWorkMs[idx] = ms
                frameWorkCalls[idx] = 1
            }
        }
    }

    private fun resetCurrentFrameCounters() {
        frameGlassInvalidates = 0
        frameGlassDraws = 0
        framePreDrawChecks = 0
        frameBannerCaptures = 0
        synchronized(consumers) {
            for (i in 0 until frameWorkCount) frameWorkNames[i] = null
            frameWorkCount = 0
        }
    }

    fun reset() {
        synchronized(this) {
            sessionStartMonoMs = SystemClock.elapsedRealtime()
            sessionStartWallMs = System.currentTimeMillis()
            totalFrames = 0
            dropped24 = 0
            jank50 = 0
            rateDrops = 0
            rateSevere = 0
            maxFrameGapMs = 0.0
            totalFrameSumMs = 0.0
            currentFps = refreshRateHz.toDouble()
            recentHead = 0
            recentCount = 0
            recentSumMs = 0.0
            for (i in histCounts.indices) histCounts[i] = 0L
            timeline.clear()
            interactions.clear()
            totalInteractions = 0
            frameDrops.clear()
            scenarios.clear()
            lastActionType = "none"
            lastActionDetail = ""
            lastActionMonoMs = 0L
            lastWorkName = ""
            lastWorkMs = 0.0
            lastWorkMonoMs = 0L
            totalGlassInvalidates = 0L
            totalGlassDraws = 0L
            totalPreDrawChecks = 0L
            totalBannerCaptures = 0L
        }
        synchronized(consumers) {
            consumers.clear()
            for (i in 0 until frameWorkCount) frameWorkNames[i] = null
            frameWorkCount = 0
        }
        frameGlassInvalidates = 0
        frameGlassDraws = 0
        framePreDrawChecks = 0
        frameBannerCaptures = 0
        lastFrameNs = 0L
        notifyListener()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running || !samplingActive || (!visible && !recordingSession)) return
        val nowMs = SystemClock.elapsedRealtime()
        if (lastFrameNs != 0L) {
            val dtMs = (frameTimeNanos - lastFrameNs) / 1_000_000.0
            if (dtMs in 2.0..1200.0) {
                val fInv = frameGlassInvalidates
                val fDraw = frameGlassDraws
                val fPre = framePreDrawChecks
                val fBan = frameBannerCaptures
                val scenarioKey = currentScenarioKey()
                val isDrop = dtMs > dropThresholdMs
                val isSevere = dtMs > severeThresholdMs
                val maxCap = max(60.0, refreshRateHz.toDouble())

                // Capture frame work snapshot only when this frame actually dropped (zero alloc on smooth frames).
                var dropWorkObj: JSONObject? = null
                var topWorkLabel = ""
                var workTotalMs = 0.0
                var lastWorkLabel = ""
                var lastWorkAgeMs = -1L
                if (isDrop) {
                    synchronized(consumers) {
                        if (frameWorkCount > 0) {
                            val obj = JSONObject()
                            var bestMs = -1.0
                            for (i in 0 until frameWorkCount) {
                                val nm = frameWorkNames[i] ?: continue
                                val wMs = frameWorkMs[i]
                                val wc = frameWorkCalls[i]
                                workTotalMs += wMs
                                obj.put(nm, round2(wMs))
                                if (wc > 1) obj.put("${nm}#n", wc)
                                if (wMs > bestMs) {
                                    bestMs = wMs
                                    topWorkLabel = "$nm (${round1(wMs)}ms)"
                                }
                            }
                            dropWorkObj = obj
                        }
                        if (lastWorkName.isNotEmpty() && lastWorkMonoMs > 0L) {
                            lastWorkLabel = "$lastWorkName (${round1(lastWorkMs)}ms)"
                            lastWorkAgeMs = max(0L, nowMs - lastWorkMonoMs)
                        }
                    }
                }

                synchronized(this) {
                    totalFrames += 1
                    totalFrameSumMs += dtMs
                    if (dtMs > maxFrameGapMs) maxFrameGapMs = dtMs
                    if (dtMs > 24.0) dropped24 += 1
                    if (dtMs > 50.0) jank50 += 1
                    if (isDrop) rateDrops += 1
                    if (isSevere) rateSevere += 1

                    val bucket = when {
                        dtMs < 9.0 -> 0
                        dtMs < 13.0 -> 1
                        dtMs < 17.0 -> 2
                        dtMs < 25.0 -> 3
                        dtMs < 34.0 -> 4
                        dtMs < 50.0 -> 5
                        dtMs < 100.0 -> 6
                        else -> 7
                    }
                    histCounts[bucket] += 1

                    if (recentCount >= recentFrameBuf.size) {
                        recentSumMs -= recentFrameBuf[recentHead]
                    } else {
                        recentCount += 1
                    }
                    recentFrameBuf[recentHead] = dtMs
                    recentSumMs += dtMs
                    recentHead = (recentHead + 1) % recentFrameBuf.size
                    val recentAvg = if (recentCount > 0) recentSumMs / recentCount else 0.0
                    currentFps = if (recentAvg > 0.0) (1000.0 / recentAvg).coerceAtMost(maxCap) else maxCap

                    val sc = scenarios.getOrPut(scenarioKey) { ScenarioStats() }
                    sc.frames += 1
                    sc.sumMs += dtMs
                    if (dtMs > sc.maxMs) sc.maxMs = dtMs
                    if (isDrop) sc.drops += 1
                    if (isSevere) sc.severe += 1
                    sc.glassInvalidates += fInv
                    sc.glassDraws += fDraw
                    sc.preDrawChecks += fPre
                    sc.sampleBuf[sc.sampleHead] = dtMs
                    sc.sampleHead = (sc.sampleHead + 1) % sc.sampleBuf.size
                    if (sc.sampleCount < sc.sampleBuf.size) sc.sampleCount += 1

                    if (isDrop) {
                        val estDropped = max(1, (dtMs / frameBudgetMs).roundToInt() - 1)
                        val actionAgeMs = if (lastActionMonoMs > 0L) max(0L, nowMs - lastActionMonoMs) else -1L
                        val actionDesc = if (lastActionDetail.isNotEmpty()) "$lastActionType:$lastActionDetail" else lastActionType
                        val dObj = JSONObject().apply {
                            put("tMs", max(0L, nowMs - sessionStartMonoMs))
                            put("dtMs", round1(dtMs))
                            put("budgetMs", round1(frameBudgetMs))
                            put("estDropped", estDropped)
                            put("severe", isSevere)
                            put("fpsInst", (1000.0 / dtMs).roundToInt())
                            put("scenario", scenarioKey)
                            put("page", ctxPage)
                            put("editing", ctxEditing)
                            put("jiggling", ctxJiggling)
                            put("paging", ctxPaging)
                            put("banner", ctxBannerVisible)
                            put("dragging", ctxDragging)
                            put("visibleItems", ctxVisibleItems)
                            put("visibleGlass", ctxVisibleGlass)
                            put("visibleWidgets", ctxVisibleWidgets)
                            put("glassInvalidates", fInv)
                            put("glassDraws", fDraw)
                            put("preDrawChecks", fPre)
                            if (fBan > 0) put("bannerCaptures", fBan)
                            put("lastAction", actionDesc)
                            if (actionAgeMs >= 0L) put("lastActionAgeMs", actionAgeMs)
                            if (topWorkLabel.isNotEmpty()) put("topWork", topWorkLabel)
                            if (dropWorkObj != null) put("frameWorkMs", dropWorkObj)
                            // v1.9.81: explicit cause classification so exported
                            // traces answer "what caused this drop" directly.
                            put("away", !visible)
                            put("workTotalMs", round2(workTotalMs))
                            if (lastWorkLabel.isNotEmpty()) {
                                put("lastWork", lastWorkLabel)
                                put("lastWorkAgeMs", lastWorkAgeMs)
                            }
                            val cause = when {
                                workTotalMs >= 4.0 && topWorkLabel.isNotEmpty() -> "main_thread_work:$topWorkLabel"
                                fBan > 0 -> "banner_capture"
                                workTotalMs >= 1.0 && topWorkLabel.isNotEmpty() -> "partial_work:$topWorkLabel"
                                fDraw > 0 || fInv > 0 -> "glass_redraw"
                                scenarioKey == "away_other_app" -> "away_system_gap"
                                actionAgeMs in 0L..300L -> "post_action:$lastActionType"
                                else -> "unattributed_gap"
                            }
                            put("cause", cause)
                        }
                        if (frameDrops.size >= MAX_FRAME_DROPS) frameDrops.removeFirst()
                        frameDrops.addLast(dObj)
                    }
                }
            }
        }
        resetCurrentFrameCounters()
        lastFrameNs = frameTimeNanos

        if (nowMs - lastMemPollMs >= 5000L) {
            lastMemPollMs = nowMs
            pollMemoryAsync()
        }
        if (nowMs - lastSampleMs >= 1000L) {
            lastSampleMs = nowMs
            appendTimelinePoint()
            notifyListener()
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun pollMemoryAsync() {
        memExecutor.execute {
            try {
                val mi = Debug.MemoryInfo()
                Debug.getMemoryInfo(mi)
                totalPssMb = round1(mi.totalPss / 1024.0)
                nativeHeapMb = round1(Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0))
                dalvikPssMb = round1(mi.dalvikPss / 1024.0)
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    val sys = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(sys)
                    availRamMb = round1(sys.availMem / (1024.0 * 1024.0))
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun computeP95Ms(buf: DoubleArray, count: Int, head: Int): Double {
        if (count <= 0) return 0.0
        val copy = DoubleArray(count) { idx ->
            val pos = if (count < buf.size) idx else (head + idx) % buf.size
            buf[pos]
        }
        copy.sort()
        return copy[(copy.size - 1 - (copy.size * 0.05).toInt()).coerceIn(0, copy.lastIndex)]
    }

    fun snapshot(): SummarySnapshot {
        val maxCap = max(60.0, refreshRateHz.toDouble())
        synchronized(this) {
            val avg = if (totalFrames > 0 && totalFrameSumMs > 0.0) {
                (1000.0 / (totalFrameSumMs / totalFrames)).coerceAtMost(maxCap).roundToInt()
            } else {
                refreshRateHz.roundToInt()
            }
            val p95 = computeP95Ms(recentFrameBuf, recentCount, recentHead)
            val low5 = if (p95 > 0.0) (1000.0 / p95).coerceAtMost(maxCap).roundToInt() else avg
            val engine = if (Build.VERSION.SDK_INT >= 33) "AGSL GPU + C++ مباشر" else "Native C++ مباشر"
            val baseMono = if (recordingSession || sessionStartMonoMs > startedMonoMs) sessionStartMonoMs else startedMonoMs
            return SummarySnapshot(
                currentFps = currentFps.roundToInt(),
                avgFps = avg,
                low5Fps = low5,
                dropped24 = dropped24,
                jank50 = jank50,
                totalPssMb = totalPssMb,
                gpuCacheMb = round1(gpuFieldCacheBytes / (1024.0 * 1024.0)),
                engineLabel = engine,
                uptimeSec = max(0L, (SystemClock.elapsedRealtime() - baseMono) / 1000L),
                refreshRateHz = refreshRateHz.roundToInt(),
                rateDrops = rateDrops,
                rateSevere = rateSevere,
                maxFrameGapMs = round1(maxFrameGapMs),
                interactionCount = totalInteractions,
                isRecording = recordingSession,
                activeScenario = currentScenarioKey()
            )
        }
    }

    fun topConsumersSnapshot(limit: Int = 6): List<ConsumerRow> = synchronized(consumers) {
        consumers.entries
            .sortedByDescending { it.value.totalMs }
            .take(limit)
            .map { (name, st) ->
                ConsumerRow(
                    name = name,
                    calls = st.calls,
                    totalMs = round1(st.totalMs),
                    avgMs = round2(if (st.calls > 0) st.totalMs / st.calls else 0.0),
                    maxMs = round1(st.maxMs)
                )
            }
    }

    fun scenarioSummarySnapshot(): List<ScenarioRow> {
        val maxCap = max(60.0, refreshRateHz.toDouble())
        return synchronized(this) {
            scenarios.entries
                .sortedByDescending { it.value.drops * 1000L + it.value.frames }
                .map { (key, sc) ->
                    val avgMs = if (sc.frames > 0) sc.sumMs / sc.frames else 0.0
                    val avgFps = if (avgMs > 0.0) (1000.0 / avgMs).coerceAtMost(maxCap).roundToInt() else refreshRateHz.roundToInt()
                    val p95 = computeP95Ms(sc.sampleBuf, sc.sampleCount, sc.sampleHead)
                    val low5 = if (p95 > 0.0) (1000.0 / p95).coerceAtMost(maxCap).roundToInt() else avgFps
                    ScenarioRow(
                        key = key,
                        frames = sc.frames,
                        avgFps = avgFps,
                        low5Fps = low5,
                        avgMs = round1(avgMs),
                        maxMs = round1(sc.maxMs),
                        drops = sc.drops,
                        severe = sc.severe,
                        avgGlassInvPerFrame = round2(if (sc.frames > 0) sc.glassInvalidates.toDouble() / sc.frames else 0.0)
                    )
                }
        }
    }

    fun worstDropsSnapshot(limit: Int = 5): List<DropRow> = synchronized(this) {
        frameDrops
            .sortedByDescending { it.optDouble("dtMs", 0.0) }
            .take(limit)
            .map { o ->
                DropRow(
                    tSec = round1(o.optLong("tMs", 0L) / 1000.0),
                    dtMs = o.optDouble("dtMs", 0.0),
                    fpsInst = o.optInt("fpsInst", 0),
                    scenario = o.optString("scenario", ""),
                    page = o.optInt("page", 0),
                    lastAction = o.optString("lastAction", "none"),
                    glassInvalidates = o.optInt("glassInvalidates", 0),
                    topWork = o.optString("topWork", "")
                )
            }
    }

    private fun appendTimelinePoint() {
        val snap = snapshot()
        val obj = JSONObject().apply {
            put("t", snap.uptimeSec)
            put("fps", snap.currentFps)
            put("dropped", snap.dropped24)
            put("rateDrops", snap.rateDrops)
            put("jank", snap.jank50)
            put("scenario", snap.activeScenario)
            put("page", ctxPage)
            put("editing", ctxEditing)
            put("jiggling", ctxJiggling)
            put("paging", ctxPaging)
            put("banner", ctxBannerVisible)
            put("away", !visible)
            put("pssMb", snap.totalPssMb)
            put("nativeMb", nativeHeapMb)
            put("cacheMb", snap.gpuCacheMb)
        }
        synchronized(this) {
            if (timeline.size >= MAX_TIMELINE) timeline.removeFirst()
            timeline.addLast(obj)
        }
    }

    private fun notifyListener() {
        listener?.invoke(snapshot())
    }

    fun buildReportJson(cfg: LockConfig? = null): String {
        val resolvedCfg = cfg ?: runCatching { configProvider?.invoke() }.getOrNull()
        val snap = snapshot()
        val root = JSONObject()
        root.put("schema", "oclock.liquidglass.perf.v1")
        root.put("schemaVersion", 2)
        root.put("runtime", "pure-native-kotlin-agsl-cpp")
        root.put("appVersion", resolveAppVersion())
        root.put("source", recordingSource)
        root.put("coverage", "all: lock + home + overlay banner/capsule + other-app foreground (recording continues while away)")
        root.put("sdkInt", Build.VERSION.SDK_INT)
        root.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        root.put("board", Build.HARDWARE)
        root.put("refreshRateHz", round1(refreshRateHz.toDouble()))
        root.put("frameBudgetMs", round2(frameBudgetMs))
        root.put("dropThresholdMs", round1(dropThresholdMs))
        root.put("severeThresholdMs", round1(severeThresholdMs))
        root.put("startedAt", sessionStartWallMs)
        root.put("generatedAt", System.currentTimeMillis())

        val sum = JSONObject().apply {
            put("uptimeSec", snap.uptimeSec)
            put("totalFrames", totalFrames)
            put("currentFps", snap.currentFps)
            put("avgFps", snap.avgFps)
            put("low5PctFps", snap.low5Fps)
            put("droppedOver24ms", snap.dropped24)
            put("jankOver50ms", snap.jank50)
            put("rateDrops", snap.rateDrops)
            put("rateSevere", snap.rateSevere)
            put("dropPct", round2(if (totalFrames > 0) (snap.rateDrops * 100.0) / totalFrames else 0.0))
            put("maxFrameGapMs", round1(maxFrameGapMs))
            put("totalInteractions", totalInteractions)
            put("totalGlassInvalidates", totalGlassInvalidates)
            put("totalGlassDraws", totalGlassDraws)
            put("totalPreDrawChecks", totalPreDrawChecks)
            put("totalBannerCaptures", totalBannerCaptures)
            put("totalPssMb", snap.totalPssMb)
            put("dalvikPssMb", dalvikPssMb)
            put("nativeHeapMb", nativeHeapMb)
            put("availSystemRamMb", availRamMb)
            put("gpuFieldCacheMb", snap.gpuCacheMb)
            put("engine", snap.engineLabel)
            if (resolvedCfg != null) {
                put("font", resolvedCfg.font)
                put("size", resolvedCfg.size.toDouble())
                put("sy", resolvedCfg.sy.toDouble())
                put("clockOpacity", resolvedCfg.clockOpacity)
            }
        }
        root.put("summary", sum)

        val histObj = JSONObject()
        val labels = arrayOf("<9ms", "9-13ms", "13-17ms", "17-25ms", "25-34ms", "34-50ms", "50-100ms", ">100ms")
        synchronized(this) {
            for (i in labels.indices) histObj.put(labels[i], histCounts[i])
        }
        root.put("frameHistogram", histObj)

        val scenArr = JSONArray()
        scenarioSummarySnapshot().forEach { s ->
            scenArr.put(JSONObject().apply {
                put("scenario", s.key)
                put("frames", s.frames)
                put("avgFps", s.avgFps)
                put("low5PctFps", s.low5Fps)
                put("avgMs", s.avgMs)
                put("maxMs", s.maxMs)
                put("drops", s.drops)
                put("severe", s.severe)
                put("dropPct", round2(if (s.frames > 0) (s.drops * 100.0) / s.frames else 0.0))
                put("avgGlassInvPerFrame", s.avgGlassInvPerFrame)
            })
        }
        root.put("scenarioBreakdown", scenArr)

        val topArr = JSONArray()
        synchronized(consumers) {
            consumers.entries
                .sortedByDescending { it.value.totalMs }
                .forEach { (name, st) ->
                    topArr.put(JSONObject().apply {
                        put("name", name)
                        put("calls", st.calls)
                        put("totalMs", round1(st.totalMs))
                        put("avgMs", round2(if (st.calls > 0) st.totalMs / st.calls else 0.0))
                        put("maxMs", round1(st.maxMs))
                        put("lastMs", round2(st.lastMs))
                    })
                }
        }
        root.put("topConsumers", topArr)

        val dropArr = JSONArray()
        synchronized(this) {
            frameDrops.forEach { dropArr.put(it) }
        }
        root.put("frameDrops", dropArr)

        val actArr = JSONArray()
        synchronized(this) {
            interactions.forEach { actArr.put(it) }
        }
        root.put("interactions", actArr)

        val tlArr = JSONArray()
        synchronized(this) {
            timeline.forEach { tlArr.put(it) }
        }
        root.put("timeline", tlArr)
        return root.toString(2)
    }

    private fun resolveAppVersion(): String = runCatching {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
        "${pi.versionName ?: "?"} ($code)"
    }.getOrDefault("unknown")

    fun saveReportToDownloads(
        cfg: LockConfig? = null,
        fixedName: String? = null,
        filePrefix: String = "oclock-perf"
    ): String? {
        val json = buildReportJson(cfg)
        val fileName = fixedName ?: ("$filePrefix-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json")
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                if (fixedName != null) {
                    resolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                        arrayOf(fixedName)
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OClock")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Downloads/OClock/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OClock").apply { mkdirs() }
                val out = File(dir, fileName)
                FileOutputStream(out).use { it.write(json.toByteArray(Charsets.UTF_8)) }
                out.absolutePath
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun shareReport(cfg: LockConfig? = null, filePrefix: String = "oclock-perf"): Intent? {
        return try {
            val dir = File(context.cacheDir, "perf").apply { mkdirs() }
            val name = "$filePrefix-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json"
            val f = File(dir, name)
            FileOutputStream(f).use { it.write(buildReportJson(cfg).toByteArray(Charsets.UTF_8)) }
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "OClock Performance & Frame Drop Report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = round(v * 100.0) / 100.0

    companion object {
        // v1.9.81: ONE process-wide monitor shared by the launcher activity
        // and the overlay service, so a single recording session covers the
        // home screen, the lock screen, over-app banner/capsule windows and
        // the time spent inside other apps.
        @Volatile private var sharedInstance: PerfMonitor? = null

        fun shared(context: Context): PerfMonitor {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: PerfMonitor(context.applicationContext).also { sharedInstance = it }
            }
        }

        private const val MAX_INTERACTIONS = 400
        private const val MAX_FRAME_DROPS = 300
        private const val MAX_TIMELINE = 240

        fun scenarioLabelAr(key: String): String = when (key) {
            "home_edit_jiggle_scroll" -> "تخصيص + اهتزاز + تقليب"
            "home_edit_jiggle_idle" -> "تخصيص + اهتزاز (ثابت)"
            "home_edit_scroll" -> "تخصيص + تقليب"
            "home_banner_scroll" -> "تقليب مع إشعار علوي"
            "home_banner_idle" -> "رئيسية مع إشعار علوي"
            "home_scroll" -> "تقليب صفحات عادي"
            "home_menu_morph" -> "قائمة منبثقة (ضغط مطوّل)"
            "home_folder" -> "داخل مجلد زجاجي"
            "home_drag_resize" -> "سحب / تغيير حجم"
            "home_search" -> "البحث السريع"
            "home_sheet" -> "نافذة إعدادات"
            "home_idle" -> "شاشة رئيسية ثابتة"
            "lock" -> "شاشة القفل"
            "overlay_banner" -> "إشعار منبثق فوق تطبيق آخر"
            "overlay_capsule" -> "كبسولة صوت فوق تطبيق آخر"
            "away_other_app" -> "تطبيق آخر في المقدمة"
            else -> key
        }
    }
}
