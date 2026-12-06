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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import java.util.UUID
import java.util.concurrent.Executors

internal class LauncherController(private val activity: Activity, private val notify: (String) -> Unit) {
    companion object { const val REQ_BIND = 1101; const val REQ_CONFIGURE = 1102; const val REQ_HOME = 1103 }
    private val repository = LauncherRepository(activity)
    val layout = repository.load()
    var iconMode=HomeIconMode.restore(repository.prefs.getString("home_icon_mode",null)); private set
    var iconGlyphColor: Int = repository.prefs.getInt("home_icon_glyph_color", 0); private set
    var iconTileColor: Int = repository.prefs.getInt("home_icon_tile_color", 0); private set
    private val _iconOverrides: MutableMap<String, HomeIconColorOverride> = loadIconOverrides()
    val iconOverrides: Map<String, HomeIconColorOverride> get() = _iconOverrides
    var onAppearanceChanged: () -> Unit = {}
    /** Fast in-place color refresh fired while dragging the free-form icon color pickers. */
    var onIconColorsChanged: () -> Unit = {}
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
    private fun invalidateApps() { dirty = true; if (listening) refreshApps() }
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
        persist()
    }
    fun addBuiltin(kind: String, page: Int) {
        val sx = if (kind in listOf("year", "music")) 4 else 2
        if (layout.add(HomeItem(UUID.randomUUID().toString(), kind, spanX = sx, spanY = if (kind == "year") 1 else 2), page)) persist()
        else notify("لا توجد مساحة للويدجت")
    }
    var onChooseWidget: () -> Unit = {}
    fun chooseWidget() { onChooseWidget() }
    fun loadWidgetProviders(result:(List<AppWidgetProviderInfo>)->Unit) {
        if(closed) return
        executor.execute {
            val providers=runCatching { widgets.installedProviders.sortedBy { it.loadLabel(activity.packageManager).toString().lowercase() } }.getOrDefault(emptyList())
            main.post { if(!closed) result(providers) }
        }
    }
    fun beginWidget(info: AppWidgetProviderInfo) {
        cancelPendingWidget()
        val id = try { host.allocateAppWidgetId() } catch (_: Exception) { notify("تعذّر تهيئة الويدجت على هذا الجهاز"); return }
        repository.prefs.edit().putInt("pending_widget", id).apply()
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
    private fun finishWidget(id: Int) {
        val info = widgets.getAppWidgetInfo(id) ?: run { cancelPendingWidget(); return }
        val density = activity.resources.displayMetrics.density
        val sx = if (info.minWidth / density > 200) 4 else 2
        val sy = if (info.minHeight / density > 220) 3 else 2
        if (layout.add(HomeItem("widget:$id", "widget", info.provider.flattenToString(), spanX = sx, spanY = sy, widgetId = id))) {
            repository.prefs.edit().remove("pending_widget").apply(); persist()
        } else { cancelPendingWidget(); notify("لا توجد مساحة للويدجت") }
    }
    private fun cancelPendingWidget() {
        val id = repository.prefs.getInt("pending_widget", -1)
        if (id >= 0) try { host.deleteAppWidgetId(id) } catch (_: Exception) {}
        repository.prefs.edit().remove("pending_widget").apply()
    }
    fun handleResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request == REQ_HOME) { notify(if (isDefaultHome()) "تم تعيين OClock كشاشة رئيسية" else "لم يتم تغيير الشاشة الرئيسية"); return true }
        if (request != REQ_BIND && request != REQ_CONFIGURE) return false
        val id = repository.prefs.getInt("pending_widget", -1)
        val returned = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id) ?: id
        if (result != Activity.RESULT_OK || id < 0 || returned != id) { cancelPendingWidget(); return true }
        if (request == REQ_BIND) configureWidget(id) else finishWidget(id)
        return true
    }
    fun widgetView(item: HomeItem): AppWidgetHostView? = try {
        val info = widgets.getAppWidgetInfo(item.widgetId)
        if (info != null) host.createView(activity, item.widgetId, info).apply { setAppWidget(item.widgetId, info) } else null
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
        closed = true; visible = false; try { host.stopListening() } catch (_: Exception) {}
        try { launcherApps.unregisterCallback(packageCallback) } catch (_: Exception) {}
        executor.shutdownNow(); main.removeCallbacksAndMessages(null)
    }
}
