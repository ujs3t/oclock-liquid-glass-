package com.oclock.liquidglass

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.view.View
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Pre-resolved third-party AppWidget catalog entry computed off the UI thread for instant gallery opening. */
internal data class WidgetProviderEntry(
    val info: AppWidgetProviderInfo,
    val packageName: String,
    val appLabel: String,
    val widgetLabel: String,
    val description: String,
    val natSpanX: Int,
    val natSpanY: Int
) {
    val cacheKey: String get() = info.provider.flattenToShortString()
}

internal class LauncherController(private val activity: Activity, private val notify: (String) -> Unit) {
    companion object {
        const val REQ_BIND = 1101
        const val REQ_CONFIGURE = 1102
        const val REQ_HOME = 1103
        const val REQ_WIDGET_PHOTO = 1104

        /** Natural initial grid span for a third-party AppWidget without forcing manual size presets. */
        fun computeNaturalWidgetSpan(
            minWidthPx: Int,
            minHeightPx: Int,
            density: Float,
            targetCellW: Int = 0,
            targetCellH: Int = 0
        ): Pair<Int, Int> {
            val d = density.coerceAtLeast(1f)
            val sx = if (targetCellW > 0) targetCellW.coerceIn(1, 4) else {
                val wDp = minWidthPx / d
                when {
                    wDp >= 225f -> 4
                    wDp >= 165f -> 3
                    wDp >= 95f -> 2
                    else -> 1
                }
            }
            val sy = if (targetCellH > 0) targetCellH.coerceIn(1, 4) else {
                val hDp = minHeightPx / d
                when {
                    hDp >= 245f -> 4
                    hDp >= 175f -> 3
                    hDp >= 88f -> 2
                    else -> 1
                }
            }
            return sx to sy
        }
    }
    private val repository = LauncherRepository(activity)
    val layout = repository.load()
    var iconMode=HomeIconMode.restore(repository.prefs.getString("home_icon_mode",null)); private set
    var iconGlyphColor: Int = repository.prefs.getInt("home_icon_glyph_color", 0); private set
    var iconTileColor: Int = repository.prefs.getInt("home_icon_tile_color", 0); private set
    private val _iconOverrides: MutableMap<String, HomeIconColorOverride> = loadIconOverrides()
    val iconOverrides: Map<String, HomeIconColorOverride> get() = _iconOverrides
    private val _widgetOverrides: MutableMap<String, HomeWidgetColorOverride> = loadWidgetOverrides()
    val widgetOverrides: Map<String, HomeWidgetColorOverride> get() = _widgetOverrides
    var onAppearanceChanged: () -> Unit = {}
    /** Fast in-place color refresh fired while dragging the free-form icon color pickers. */
    var onIconColorsChanged: () -> Unit = {}
    /** Fast in-place color refresh fired while dragging a widget's inline free-form color picker. */
    var onWidgetColorsChanged: (itemId: String) -> Unit = {}
    fun setIconMode(mode: HomeIconMode) {
        if(mode==iconMode) return
        iconMode=mode; repository.prefs.edit().putString("home_icon_mode",mode.storage).apply()
        onAppearanceChanged()
    }
    fun resolvedIconStyle(appKey: String? = null): ResolvedIconStyle =
        HomeIconTint.resolve(iconMode, iconGlyphColor, iconTileColor, appKey?.let { _iconOverrides[it] })
    fun hasCustomIconColors(): Boolean =
        iconGlyphColor != 0 || iconTileColor != 0 || _iconOverrides.isNotEmpty()
    fun appIconOverride(appKey: String): HomeIconColorOverride =
        _iconOverrides[appKey] ?: HomeIconColorOverride()
    fun setGlobalIconColors(glyphColor: Int, tileColor: Int, persist: Boolean = true) {
        val g = if (glyphColor != 0) (glyphColor or 0xFF000000.toInt()) else 0
        val t = if (tileColor != 0) (tileColor or 0xFF000000.toInt()) else 0
        val changed = g != iconGlyphColor || t != iconTileColor
        iconGlyphColor = g
        iconTileColor = t
        if (persist) {
            repository.prefs.edit()
                .putInt("home_icon_glyph_color", g)
                .putInt("home_icon_tile_color", t)
                .apply()
        }
        if (changed) onIconColorsChanged()
    }
    fun setAppIconColors(appKey: String, glyphColor: Int, tileColor: Int, persist: Boolean = true) {
        val g = if (glyphColor != 0) (glyphColor or 0xFF000000.toInt()) else 0
        val t = if (tileColor != 0) (tileColor or 0xFF000000.toInt()) else 0
        val entry = HomeIconColorOverride(g, t)
        val prev = _iconOverrides[appKey]
        val changed = if (entry.isEmpty) prev != null else prev != entry
        if (entry.isEmpty) _iconOverrides.remove(appKey) else _iconOverrides[appKey] = entry
        if (persist) saveIconOverrides()
        if (changed) onIconColorsChanged()
    }
    fun clearAppIconColors(appKey: String) = setAppIconColors(appKey, 0, 0, persist = true)
    fun resetAllIconColors() {
        val changed = hasCustomIconColors()
        iconGlyphColor = 0
        iconTileColor = 0
        _iconOverrides.clear()
        repository.prefs.edit()
            .remove("home_icon_glyph_color")
            .remove("home_icon_tile_color")
            .remove("home_icon_overrides")
            .apply()
        if (changed) onIconColorsChanged()
    }
    private fun loadIconOverrides(): MutableMap<String, HomeIconColorOverride> {
        val out = LinkedHashMap<String, HomeIconColorOverride>()
        val raw = repository.prefs.getString("home_icon_overrides", null) ?: return out
        runCatching {
            val obj = org.json.JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optJSONObject(k) ?: continue
                val e = HomeIconColorOverride(v.optInt("g", 0), v.optInt("t", 0))
                if (!e.isEmpty) out[k] = e
            }
        }
        return out
    }
    private fun saveIconOverrides() {
        val obj = org.json.JSONObject()
        _iconOverrides.forEach { (k, v) ->
            if (!v.isEmpty) {
                obj.put(k, org.json.JSONObject().apply {
                    if (v.glyphColor != 0) put("g", v.glyphColor)
                    if (v.tileColor != 0) put("t", v.tileColor)
                })
            }
        }
        repository.prefs.edit().putString("home_icon_overrides", obj.toString()).apply()
    }
    fun widgetColorOverride(itemId: String): HomeWidgetColorOverride =
        _widgetOverrides[itemId] ?: HomeWidgetColorOverride()
    fun setWidgetColors(itemId: String, contentColor: Int, backgroundColor: Int, persist: Boolean = true) {
        val c = if (contentColor != 0) (contentColor or 0xFF000000.toInt()) else 0
        val b = if (backgroundColor != 0) (backgroundColor or 0xFF000000.toInt()) else 0
        val entry = HomeWidgetColorOverride(c, b)
        val prev = _widgetOverrides[itemId]
        val changed = if (entry.isEmpty) prev != null else prev != entry
        if (entry.isEmpty) _widgetOverrides.remove(itemId) else _widgetOverrides[itemId] = entry
        if (persist) saveWidgetOverrides()
        if (changed) onWidgetColorsChanged(itemId)
    }
    fun clearWidgetColors(itemId: String) = setWidgetColors(itemId, 0, 0, persist = true)
    private fun loadWidgetOverrides(): MutableMap<String, HomeWidgetColorOverride> {
        val out = LinkedHashMap<String, HomeWidgetColorOverride>()
        val raw = repository.prefs.getString("home_widget_overrides", null) ?: return out
        runCatching {
            val obj = org.json.JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optJSONObject(k) ?: continue
                val e = HomeWidgetColorOverride(v.optInt("c", 0), v.optInt("b", 0))
                if (!e.isEmpty) out[k] = e
            }
        }
        return out
    }
    private fun saveWidgetOverrides() {
        val obj = org.json.JSONObject()
        _widgetOverrides.forEach { (k, v) ->
            if (!v.isEmpty) {
                obj.put(k, org.json.JSONObject().apply {
                    if (v.contentColor != 0) put("c", v.contentColor)
                    if (v.backgroundColor != 0) put("b", v.backgroundColor)
                })
            }
        }
        repository.prefs.edit().putString("home_widget_overrides", obj.toString()).apply()
    }
    var apps: List<LaunchableApp> = emptyList(); private set
    var onChanged: () -> Unit = {}
    private var workspaceEditing=false
    private var seedPending=false
    fun beginWorkspaceEdit() { workspaceEditing=true }
    fun endWorkspaceEdit() {
        workspaceEditing=false
        if(seedPending) { seedPending=false; repository.seed(layout,apps); onChanged() }
    }
    var onIconsChanged: () -> Unit = {}
    private val executor = Executors.newSingleThreadExecutor()
    /** Dedicated thread so opening the widget gallery never queues behind app scanning or image decoding. */
    private val providerExecutor = Executors.newSingleThreadExecutor()
    /** Bounded parallel pool for fast viewport-lazy widget preview decoding & immediate photo imports. */
    private val previewExecutor = Executors.newFixedThreadPool(3)
    private val previewGeneration = AtomicInteger(0)
    @Volatile private var cachedProviderEntries: List<WidgetProviderEntry>? = null
    @Volatile private var providerLoading = false
    private val providerWaiters = mutableListOf<(List<WidgetProviderEntry>) -> Unit>()
    private val providerAppIconCache = LruCache<String, Drawable>(64)
    private val widgetPreviewCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
    private val widgetPreviewMissing = Collections.synchronizedSet(HashSet<String>())
    private val main = Handler(Looper.getMainLooper())
    private val widgets = AppWidgetManager.getInstance(activity)
    private val host = AppWidgetHost(activity, 1490)
    private var visible = false; private var listening = false; private var closed = false; private var loading = false; private var dirty = true
    private val launcherApps = activity.getSystemService(LauncherApps::class.java)
    private val packageCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) { invalidateApps() }
        override fun onPackageAdded(packageName: String, user: UserHandle) { invalidateApps() }
        override fun onPackageChanged(packageName: String, user: UserHandle) { invalidateApps() }
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) { invalidateApps() }
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) { invalidateApps() }
    }
    init {
        try { launcherApps.registerCallback(packageCallback, main) } catch (_: Exception) {}
        val retained = layout.items.filter { it.kind == "widget" }.map { it.widgetId }.toSet() + repository.prefs.getInt("pending_widget", -1)
        try { host.appWidgetIds.filter { it !in retained }.forEach { host.deleteAppWidgetId(it) } } catch (_: Exception) {}
        // Start while the lock/PIN is still visible, not after the unlock animation.
        refreshApps()
    }
    private fun invalidateApps() {
        dirty = true
        cachedProviderEntries = null
        providerAppIconCache.evictAll()
        widgetPreviewMissing.clear()
        if (listening) refreshApps()
    }
    fun forceClearCachesAndReload() {
        providerAppIconCache.evictAll()
        widgetPreviewCache.evictAll()
        cancelWidgetPreviewLoads()
        dirty = true
        refreshApps()
    }
    fun refreshApps() {
        if (closed || loading || !dirty) return
        dirty = false; loading = true
        val priority=layout.items.filter { it.inDock || it.page==0 }.map { it.target }.toSet()
        executor.execute {
            val cached = repository.cachedCatalog()
            if (cached.isNotEmpty()) main.post { if(!closed && apps.isEmpty()) { apps=cached; onIconsChanged() } }
            val found = try { repository.discover(onBatch={ batch ->
                main.post { if(!closed) { apps=(apps+batch).associateBy { it.key }.values.toList(); onIconsChanged() } }
            }, priority=priority) } catch (_: Exception) { null }
            main.post {
                loading = false
                if (!closed) {
                    if (found != null) {
                        apps=found
                        if(workspaceEditing) { seedPending=true; onIconsChanged() }
                        else { repository.seed(layout,apps); onChanged() }
                    } else { dirty = true; notify("تعذّر قراءة التطبيقات؛ افتح البحث للمحاولة مجددًا") }
                    if (dirty && found != null) refreshApps()
                }
            }
        }
    }
    fun setVisible(visible: Boolean) {
        if (closed) return
        this.visible = visible
        if (visible && !listening) { try { host.startListening(); listening = true } catch (_: Exception) {} ; refreshApps() }
        if (!visible && listening) { try { host.stopListening() } catch (_: Exception) {}; listening = false }
    }
    fun persist() { repository.save(layout); onChanged() }
    fun addApp(app: LaunchableApp, page: Int) {
        if (layout.items.any { it.id == app.key }) { notify("التطبيق موجود على الشاشة الرئيسية"); return }
        if (layout.add(HomeItem(app.key, "app", app.key), page)) persist() else notify("لا توجد مساحة إضافية")
    }
    fun launch(key: String): Boolean {
        if (closed || !visible) return false
        val component = ComponentName.unflattenFromString(key) ?: return false
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            activity.startActivity(intent)
            return true
        } catch (_: Exception) { notify("التطبيق غير متاح حاليًا"); invalidateApps(); return false }
    }
    fun appInfo(key: String) {
        if (closed || !visible) return
        val name = ComponentName.unflattenFromString(key)?.packageName ?: return
        try { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$name"))) }
        catch (_: Exception) { notify("تعذّر فتح معلومات التطبيق") }
    }
    fun isSystemApp(key:String):Boolean {
        val component=ComponentName.unflattenFromString(key) ?: return false
        val info=runCatching { activity.packageManager.getApplicationInfo(component.packageName,0) }.getOrNull()
        return info!=null && info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM!=0
    }
    fun uninstall(key:String) {
        val component=ComponentName.unflattenFromString(key) ?: return
        if(isSystemApp(key)) {
            // A normal launcher cannot silently delete a system package. Settings is
            // the privileged system surface where the user may disable it or remove
            // its updates when the device vendor exposes those actions.
            notify("تطبيق نظام: احذفه من الرئيسية، أو عطّله/أزل تحديثاته من معلومات التطبيق إن أتاح النظام ذلك")
            appInfo(key); return
        }
        try { activity.startActivity(Intent(Intent.ACTION_DELETE,android.net.Uri.parse("package:${component.packageName}"))) }
        catch (_:Exception) { appInfo(key) }
        // Never remove the shortcut until Android confirms package removal through LauncherApps.
    }
    fun remove(item: HomeItem) {
        layout.items.removeAll { it.id == item.id }
        if (item.kind == "widget") try { host.deleteAppWidgetId(item.widgetId) } catch (_: Exception) {}
        if (item.kind in HomeWidgetsContent.ALL_BUILTIN_KINDS) {
            HomeWidgetsContent.clearWidgetState(activity, item.id)
        }
        persist()
    }
    var onWidgetPhotoUpdated: (String) -> Unit = {}
    /** Sent only after a widget was successfully placed and persisted. */
    var onWidgetAdded: (HomeItem) -> Unit = {}

    /**
     * Build a direct gallery / photo-picker intent (never DocumentsUI file manager first) so users
     * pick widget photos directly from their Gallery / Photos app.
     */
    internal fun buildGalleryPhotoIntent(): Intent {
        val pm = activity.packageManager
        val galleryPick = Intent(Intent.ACTION_PICK).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val resolvedPick = runCatching { galleryPick.resolveActivity(pm) }.getOrNull()
        val isFileManager = resolvedPick?.packageName?.contains("documentsui", ignoreCase = true) == true
        if (resolvedPick != null && !isFileManager) {
            return galleryPick
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return galleryPick
    }

    fun pickWidgetPhoto(itemId: String) {
        if (closed) return
        repository.prefs.edit().putString("pending_photo_widget", itemId).apply()
        val candidates = buildList {
            add(buildGalleryPhotoIntent())
            if (Build.VERSION.SDK_INT >= 33) {
                add(Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            }
            add(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            add(Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }
        for (intent in candidates) {
            try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, REQ_WIDGET_PHOTO)
                return
            } catch (_: Exception) {
                // Try the next gallery picker candidate cleanly.
            }
        }
        repository.prefs.edit().remove("pending_photo_widget").apply()
        notify("تعذّر فتح معرض الصور")
    }
    fun clearWidgetPhoto(itemId: String) {
        WidgetPhotoStore.delete(activity, itemId)
        onWidgetPhotoUpdated(itemId)
        notify("تمت إزالة الصورة")
    }
    /** Reorder apps inside an open folder while preserving custom title & color. */
    fun reorderFolder(folderId: String, newKeys: List<String>, persistNow: Boolean = true): Boolean {
        val idx = layout.items.indexOfFirst { it.id == folderId && it.kind == "folder" }
        if (idx < 0) return false
        val cleaned = newKeys.filter { it.isNotBlank() }.distinct()
        if (cleaned.isEmpty()) return false
        val current = layout.items[idx]
        val joined = cleaned.joinToString("\n")
        if (current.target == joined) return false
        layout.items[idx] = current.copy(target = joined)
        if (persistNow) persist()
        return true
    }
    /** Dissolve a folder with 0 or 1 remaining apps after dragging an app out (iPhone style). */
    fun dissolveSmallFolderInList(items: MutableList<HomeItem>, folderId: String): Boolean {
        val idx = items.indexOfFirst { it.id == folderId && it.kind == "folder" }
        if (idx < 0) return false
        val folder = items[idx]
        val remaining = folder.target.split('\n').filter { it.isNotBlank() }.distinct()
        return when {
            remaining.isEmpty() -> { items.removeAt(idx); true }
            remaining.size == 1 -> {
                val sole = remaining[0]
                if (items.any { it.id == sole }) {
                    items.removeAt(idx)
                } else {
                    items[idx] = HomeItem(sole, "app", sole, folder.page, folder.cell)
                }
                true
            }
            else -> false
        }
    }
    fun addBuiltin(kind: String, page: Int): HomeItem? {
        val (sx, sy) = HomeWidgetsContent.defaultSpanFor(kind)
        val created = HomeItem(UUID.randomUUID().toString(), kind, spanX = sx, spanY = sy)
        return if (layout.add(created, page)) {
            persist()
            onWidgetAdded(created)
            created
        } else {
            notify("لا توجد مساحة للويدجت")
            null
        }
    }
    var onChooseWidget: () -> Unit = {}
    fun chooseWidget() { onChooseWidget() }

    /** Warm the installed AppWidget metadata cache quietly before the user taps into the provider gallery. */
    fun prefetchWidgetProviders() {
        if (closed || cachedProviderEntries != null || providerLoading) return
        loadWidgetProviderEntries {}
    }

    /** Fast cached third-party widget catalog with labels & natural spans pre-resolved off the UI thread. */
    fun loadWidgetProviderEntries(result: (List<WidgetProviderEntry>) -> Unit) {
        if (closed) return
        cachedProviderEntries?.let { cached ->
            result(cached)
            return
        }
        synchronized(providerWaiters) {
            providerWaiters.add(result)
            if (providerLoading) return
            providerLoading = true
        }
        val pm = activity.packageManager
        val density = activity.resources.displayMetrics.density
        val locale = Locale.getDefault()
        providerExecutor.execute {
            val entries = runCatching {
                val appLabels = HashMap<String, String>()
                val raw = widgets.installedProviders
                raw.map { info ->
                    val pkg = info.provider.packageName
                    val appLabel = appLabels.getOrPut(pkg) {
                        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrElse { pkg }
                    }
                    val widgetLabel = runCatching { info.loadLabel(pm).toString().trim() }
                        .getOrNull()?.takeIf { it.isNotEmpty() } ?: appLabel
                    val desc = if (Build.VERSION.SDK_INT >= 31) {
                        runCatching { info.loadDescription(activity)?.toString()?.trim() }.getOrNull().orEmpty()
                    } else ""
                    val tW = if (Build.VERSION.SDK_INT >= 31) info.targetCellWidth else 0
                    val tH = if (Build.VERSION.SDK_INT >= 31) info.targetCellHeight else 0
                    val (sx, sy) = computeNaturalWidgetSpan(info.minWidth, info.minHeight, density, tW, tH)
                    WidgetProviderEntry(info, pkg, appLabel, widgetLabel, desc, sx, sy)
                }.sortedWith(
                    compareBy<WidgetProviderEntry> { it.appLabel.lowercase(locale) }
                        .thenBy { it.widgetLabel.lowercase(locale) }
                )
            }.getOrDefault(emptyList())
            cachedProviderEntries = entries
            val callbacks = synchronized(providerWaiters) {
                providerLoading = false
                providerWaiters.toList().also { providerWaiters.clear() }
            }
            main.post {
                if (!closed) callbacks.forEach { it(entries) }
            }
        }
    }

    fun loadWidgetProviders(result: (List<AppWidgetProviderInfo>) -> Unit) {
        loadWidgetProviderEntries { entries -> result(entries.map { it.info }) }
    }

    /** Advance preview generation so queued decodes from a closed gallery or old search exit immediately. */
    fun cancelWidgetPreviewLoads(): Int = previewGeneration.incrementAndGet()
    fun currentPreviewGeneration(): Int = previewGeneration.get()

    /** Fast cached host-app icon (decoded on background pool when absent). */
    fun loadAppIcon(pkg: String, generation: Int = previewGeneration.get(), onLoaded: (Drawable?) -> Unit) {
        if (closed) return
        providerAppIconCache.get(pkg)?.let { onLoaded(it); return }
        previewExecutor.execute {
            if (closed || previewGeneration.get() != generation) return@execute
            val icon = runCatching { activity.packageManager.getApplicationIcon(pkg) }.getOrNull()
            if (icon != null) providerAppIconCache.put(pkg, icon)
            main.post {
                if (!closed && previewGeneration.get() == generation) onLoaded(icon)
            }
        }
    }

    /** Return already-cached widget preview synchronously so scrolled/reopened cards render in 0ms. */
    fun cachedWidgetPreview(info: AppWidgetProviderInfo): Drawable? {
        val bmp = widgetPreviewCache.get(info.provider.flattenToShortString()) ?: return null
        return if (!bmp.isRecycled) BitmapDrawable(activity.resources, bmp) else null
    }

    fun loadWidgetPreview(info: AppWidgetProviderInfo, onLoaded: (Drawable?) -> Unit) =
        loadWidgetPreview(info, previewGeneration.get(), onLoaded)

    /** Decode & downscale an AppWidget preview image off the UI thread on the parallel preview pool. */
    fun loadWidgetPreview(
        info: AppWidgetProviderInfo,
        generation: Int,
        onLoaded: (Drawable?) -> Unit
    ) {
        if (closed) return
        val key = info.provider.flattenToShortString()
        widgetPreviewCache.get(key)?.takeIf { !it.isRecycled }?.let { cached ->
            onLoaded(BitmapDrawable(activity.resources, cached))
            return
        }
        if (widgetPreviewMissing.contains(key)) {
            onLoaded(null)
            return
        }
        val previewDpi = activity.resources.displayMetrics.densityDpi.coerceAtMost(240)
        previewExecutor.execute {
            if (closed || previewGeneration.get() != generation) return@execute
            val raw = runCatching { info.loadPreviewImage(activity, previewDpi) }.getOrNull()
                ?: runCatching { info.loadIcon(activity, previewDpi) }.getOrNull()
            if (raw == null) {
                widgetPreviewMissing.add(key)
                main.post { if (!closed && previewGeneration.get() == generation) onLoaded(null) }
                return@execute
            }
            val bmp = rasterizeBoundedPreview(raw, 420)
            if (bmp != null) {
                widgetPreviewCache.put(key, bmp)
                val out = BitmapDrawable(activity.resources, bmp)
                main.post { if (!closed && previewGeneration.get() == generation) onLoaded(out) }
            } else {
                main.post { if (!closed && previewGeneration.get() == generation) onLoaded(raw) }
            }
        }
    }

    private fun rasterizeBoundedPreview(drawable: Drawable, maxSidePx: Int): Bitmap? = runCatching {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val src = drawable.bitmap
            val longest = maxOf(src.width, src.height)
            if (longest <= 0) return@runCatching null
            if (longest <= maxSidePx) return@runCatching src
            val s = maxSidePx.toFloat() / longest.toFloat()
            return@runCatching Bitmap.createScaledBitmap(
                src,
                (src.width * s).toInt().coerceAtLeast(1),
                (src.height * s).toInt().coerceAtLeast(1),
                true
            )
        }
        val iw = drawable.intrinsicWidth.takeIf { it > 0 } ?: 160
        val ih = drawable.intrinsicHeight.takeIf { it > 0 } ?: 160
        val longest = maxOf(iw, ih)
        val s = if (longest > maxSidePx) maxSidePx.toFloat() / longest.toFloat() else 1f
        val tw = (iw * s).toInt().coerceAtLeast(1)
        val th = (ih * s).toInt().coerceAtLeast(1)
        Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888).also { bmp ->
            val c = Canvas(bmp)
            drawable.setBounds(0, 0, tw, th)
            drawable.draw(c)
        }
    }.getOrNull()
    fun beginWidget(info: AppWidgetProviderInfo, preferredPage: Int = 0) {
        cancelPendingWidget()
        val id = try { host.allocateAppWidgetId() } catch (_: Exception) { notify("تعذّر تهيئة الويدجت على هذا الجهاز"); return }
        repository.prefs.edit().putInt("pending_widget", id)
            .putInt("pending_widget_page", preferredPage.coerceIn(0, LauncherLayout.MAX_PAGES - 1)).apply()
        try {
            if (widgets.bindAppWidgetIdIfAllowed(id, info.provider)) configureWidget(id)
            else {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider), REQ_BIND)
            }
        } catch (_: Exception) { cancelPendingWidget(); notify("تعذّر إضافة الويدجت") }
    }
    private fun configureWidget(id: Int) {
        val info = widgets.getAppWidgetInfo(id) ?: run { cancelPendingWidget(); return }
        if (info.configure != null) {
            try { host.startAppWidgetConfigureActivityForResult(activity, id, 0, REQ_CONFIGURE, null) }
            catch (_: Exception) { cancelPendingWidget(); notify("تعذّر فتح إعدادات الويدجت") }
        } else finishWidget(id)
    }
    fun naturalSpanFor(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val tW = if (Build.VERSION.SDK_INT >= 31) info.targetCellWidth else 0
        val tH = if (Build.VERSION.SDK_INT >= 31) info.targetCellHeight else 0
        return computeNaturalWidgetSpan(
            info.minWidth,
            info.minHeight,
            activity.resources.displayMetrics.density,
            tW,
            tH
        )
    }
    private fun finishWidget(id: Int) {
        val info = widgets.getAppWidgetInfo(id) ?: run { cancelPendingWidget(); return }
        val (sx, sy) = naturalSpanFor(info)
        val item = HomeItem("widget:$id", "widget", info.provider.flattenToString(), spanX = sx, spanY = sy, widgetId = id)
        val preferredPage = repository.prefs.getInt("pending_widget_page", 0)
        if (layout.add(item, preferredPage)) {
            repository.prefs.edit().remove("pending_widget").remove("pending_widget_page").apply()
            persist()
            onWidgetAdded(item)
            notify("تمت إضافة الويدجت • اضغط مطولًا لتغيير مقاسه بحرّية")
        } else { cancelPendingWidget(); notify("لا توجد مساحة للويدجت") }
    }
    private fun cancelPendingWidget() {
        val id = repository.prefs.getInt("pending_widget", -1)
        if (id >= 0) try { host.deleteAppWidgetId(id) } catch (_: Exception) {}
        repository.prefs.edit().remove("pending_widget").remove("pending_widget_page").apply()
    }
    fun handleResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request == REQ_HOME) { notify(if (isDefaultHome()) "تم تعيين OClock كشاشة رئيسية" else "لم يتم تغيير الشاشة الرئيسية"); return true }
        if (request == REQ_WIDGET_PHOTO) {
            val targetId = repository.prefs.getString("pending_photo_widget", null)
            repository.prefs.edit().remove("pending_photo_widget").apply()
            val uri = data?.data
            if (result == Activity.RESULT_OK && !targetId.isNullOrBlank() && uri != null && !closed) {
                previewExecutor.execute {
                    val ok = WidgetPhotoStore.importFromUri(activity, targetId, uri)
                    main.post {
                        if (!closed) {
                            if (ok) {
                                onWidgetPhotoUpdated(targetId)
                                notify("تم تحديث صورة الويدجت")
                            } else {
                                notify("تعذّر قراءة الصورة المختارة")
                            }
                        }
                    }
                }
            }
            return true
        }
        if (request != REQ_BIND && request != REQ_CONFIGURE) return false
        val id = repository.prefs.getInt("pending_widget", -1)
        val returned = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id) ?: id
        if (result != Activity.RESULT_OK || id < 0 || returned != id) { cancelPendingWidget(); return true }
        if (request == REQ_BIND) configureWidget(id) else finishWidget(id)
        return true
    }
    fun widgetView(item: HomeItem): AppWidgetHostView? = try {
        val info = widgets.getAppWidgetInfo(item.widgetId)
        if (info != null) host.createView(activity, item.widgetId, info).apply {
            setAppWidget(item.widgetId, info)
            // Remove Android's legacy host inset so pill widgets (e.g. Google Search) render cleanly.
            setPadding(0, 0, 0, 0)
        } else null
    } catch (_: Exception) { null }
    fun isDefaultHome(): Boolean = if (Build.VERSION.SDK_INT >= 29) {
        activity.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
    } else {
        activity.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName == activity.packageName
    }
    fun requestDefaultHome() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val role = activity.getSystemService(RoleManager::class.java)
                if (role.isRoleAvailable(RoleManager.ROLE_HOME) && !role.isRoleHeld(RoleManager.ROLE_HOME)) {
                    @Suppress("DEPRECATION")
                    activity.startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME); return
                }
            }
            activity.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) { notify("اختر OClock من إعدادات التطبيقات الافتراضية ← تطبيق الشاشة الرئيسية") }
    }
    fun showIntroduction() {
        if(closed || repository.prefs.getBoolean("home_intro_151",false)) return
        repository.prefs.edit().putBoolean("home_intro_151",true).apply()
        AlertDialog.Builder(activity).setTitle("OClock Home • لانشر Liquid Glass")
            .setMessage("التطبيق يتضمن شاشة قفل وشاشة رئيسية حقيقية. بعد فتح PIN تظهر تطبيقاتك والدّوك الزجاجي.\n\nاختره كتطبيق الشاشة الرئيسية من أندرويد. اضغط مطولًا للنقل بين الصفحات، ومن OClock Home بالأعلى أضف الويدجت أو افتح الإعدادات. يمكنك الرجوع إلى لانشرك السابق من إعدادات التطبيقات الافتراضية.")
            .setPositiveButton("تعيين اللانشر") { _, _ -> requestDefaultHome() }
            .setNegativeButton("معاينة بعد فتح القفل", null).show()
    }
    fun close() {
        closed = true; visible = false; previewGeneration.incrementAndGet()
        try { host.stopListening() } catch (_: Exception) {}
        try { launcherApps.unregisterCallback(packageCallback) } catch (_: Exception) {}
        executor.shutdownNow(); providerExecutor.shutdownNow(); previewExecutor.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }
}
