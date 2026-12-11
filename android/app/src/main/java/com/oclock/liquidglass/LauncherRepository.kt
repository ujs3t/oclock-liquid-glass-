package com.oclock.liquidglass

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class LaunchableApp(val component: ComponentName, val label: String, val icon: Drawable, val colorIcon: Drawable = icon) {
    val key get() = component.flattenToString()
    fun iconFor(mode: HomeIconMode): Drawable = if(mode==HomeIconMode.ORIGINAL) colorIcon else icon
}

internal class LauncherRepository(private val context: Context) {
    val prefs = context.getSharedPreferences("glass_home_v1", Context.MODE_PRIVATE)
    fun load(): LauncherLayout = try {
        val array = JSONArray(prefs.getString("layout", "[]"))
        val items = mutableListOf<HomeItem>()
        for (i in 0 until minOf(array.length(), 1000)) {
            val j = array.getJSONObject(i)
            val kind = j.getString("kind")
            if (kind !in listOf("app", "folder", "calendar", "clock", "battery", "year", "music", "widget")) continue
            items.add(HomeItem(j.getString("id"), kind, j.optString("target"), j.optInt("page"), j.optInt("cell"),
                j.optInt("sx", 1), j.optInt("sy", 1), j.optInt("widgetId", -1),
                j.optString("title", ""), j.optInt("titleColor", 0)))
        }
        LauncherLayout(items).also { it.normalize() }
    } catch (_: Exception) { LauncherLayout() }
    fun save(layout: LauncherLayout) {
        val array = JSONArray()
        layout.items.forEach { item -> array.put(JSONObject().apply {
            put("id", item.id); put("kind", item.kind); put("target", item.target)
            put("page", item.page); put("cell", item.cell); put("sx", item.spanX); put("sy", item.spanY); put("widgetId", item.widgetId)
            if (item.customTitle.isNotEmpty()) put("title", item.customTitle)
            if (item.titleColor != 0) put("titleColor", item.titleColor)
        }) }
        prefs.edit().putString("layout", array.toString()).apply()
    }
    private val iconDir = File(context.cacheDir,"home_glyphs_v7").apply { mkdirs() }
    private val indexFile get() = AtomicFile(File(iconDir,"catalog.json"))
    fun cachedCatalog(): List<LaunchableApp> = try {
        val entries=JSONArray(indexFile.openRead().bufferedReader().use { it.readText() })
        (0 until minOf(entries.length(),1000)).mapNotNull { i -> runCatching {
            val j=entries.getJSONObject(i); val file=j.getString("file")
            require(file.matches(Regex("[a-f0-9]{64}\\.png")))
            val colorFile=j.getString("colorFile")
            require(colorFile.matches(Regex("[a-f0-9]{64}_color\\.png")))
            val bitmap=BitmapFactory.decodeFile(File(iconDir,file).path) ?: return@runCatching null
            val color=BitmapFactory.decodeFile(File(iconDir,colorFile).path) ?: return@runCatching null
            val component=ComponentName.unflattenFromString(j.getString("key")) ?: return@runCatching null
            LaunchableApp(component,j.getString("label"),android.graphics.drawable.BitmapDrawable(context.resources,bitmap),android.graphics.drawable.BitmapDrawable(context.resources,color))
        }.getOrNull() }
    } catch (_: Exception) { emptyList() }
    @Suppress("DEPRECATION")
    fun discover(onBatch: ((List<LaunchableApp>) -> Unit)? = null, priority: Set<String> = emptySet()): List<LaunchableApp> {
        val records=JSONArray(); val found=mutableListOf<LaunchableApp>(); val retained=mutableSetOf<String>()
        val activities=context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
            .filter { it.activityInfo.packageName!=context.packageName && it.activityInfo.exported }
            .distinctBy { it.activityInfo.packageName+"/"+it.activityInfo.name }
            .sortedBy { if(ComponentName(it.activityInfo.packageName,it.activityInfo.name).flattenToString() in priority) 0 else 1 }
        for(info in activities) runCatching {
            val component=ComponentName(info.activityInfo.packageName,info.activityInfo.name)
            val stamp=info.activityInfo.applicationInfo.sourceDir?.let { File(it).lastModified() } ?: 0L
            val key=component.flattenToString()
            val hash=MessageDigest.getInstance("SHA-256").digest((key+stamp+"smooth-distance-light-v7").toByteArray()).joinToString("") { "%02x".format(it) }
            val file=File(iconDir,"$hash.png"); val colorFile=File(iconDir,"${hash}_color.png")
            retained.add(file.name); retained.add(colorFile.name)
            val cached=if(file.exists()) BitmapFactory.decodeFile(file.path) else null
            val cachedColor=if(colorFile.exists()) BitmapFactory.decodeFile(colorFile.path) else null
            val original=if(cached==null || cachedColor==null) info.loadIcon(context.packageManager) else null
            val icon=if(cached!=null) android.graphics.drawable.BitmapDrawable(context.resources,cached)
                else LauncherIconStyler.create(context.resources,original!!).also { drawable ->
                    runCatching { file.outputStream().use { drawable.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } }
                }
            val colorIcon=if(cachedColor!=null) android.graphics.drawable.BitmapDrawable(context.resources,cachedColor)
                else LauncherIconStyler.original(context.resources,original!!).also { drawable ->
                    runCatching { colorFile.outputStream().use { drawable.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } }
                }
            val label=info.loadLabel(context.packageManager).toString()
            found.add(LaunchableApp(component,label,icon,colorIcon))
            records.put(JSONObject().apply { put("key",key); put("label",label); put("file",file.name); put("colorFile",colorFile.name) })
            if(found.size == 1 || found.size % 4 == 0) onBatch?.invoke(found.toList())
        }
        val sorted=found.sortedBy { it.label.lowercase() }
        var stream: java.io.FileOutputStream?=null
        try { stream=indexFile.startWrite(); stream.write(records.toString().toByteArray()); indexFile.finishWrite(stream) }
        catch (_: Exception) { stream?.let { indexFile.failWrite(it) } }
        iconDir.listFiles()?.filter { it.extension=="png" && it.name !in retained }?.forEach { it.delete() }
        return sorted
    }
    fun seed(layout: LauncherLayout, apps: List<LaunchableApp>) {
        if (!prefs.getBoolean("seeded", false)) {
            layout.add(HomeItem("builtin-calendar", "calendar", spanX = 2, spanY = 2))
            layout.add(HomeItem("builtin-clock", "clock", spanX = 2, spanY = 2))
            layout.add(HomeItem("builtin-year", "year", spanX = 4, spanY = 1))
            // Prefer resolved default handlers, not a hard-coded vendor/package inventory.
            val intents = listOf(Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")),
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING), Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            for (intent in intents) {
                val match = context.packageManager.resolveActivity(intent, 0)?.activityInfo
                val app = apps.find { it.component.packageName == match?.packageName } ?: continue
                if (layout.items.none { it.id == app.key }) {
                    val slot = (0..3).firstOrNull { n -> layout.items.none { it.page == -1 && it.cell == n } } ?: break
                    layout.items.add(HomeItem(app.key, "app", app.key, -1, slot))
                }
            }
            prefs.edit().putBoolean("seeded", true).apply()
        }
        // Only newly installed activities auto-appear. User-removed shortcuts stay removed.
        val known = prefs.getStringSet("known_apps", emptySet()) ?: emptySet()
        val first = !prefs.getBoolean("apps_seeded", false)
        val folderMembers=layout.items.filter { it.kind=="folder" }.flatMap { it.target.split('\n') }.toSet()
        apps.forEach { app -> if ((first || app.key !in known) && app.key !in folderMembers && layout.items.none { it.id == app.key }) layout.add(HomeItem(app.key, "app", app.key)) }
        if (apps.isNotEmpty()) {
            val available = apps.map { it.key }.toSet()
            layout.items.removeAll { it.kind == "app" && it.target !in available }
        }
        if (apps.isNotEmpty()) prefs.edit().putBoolean("apps_seeded", true).putStringSet("known_apps", apps.map { it.key }.toSet()).apply()
        save(layout)
    }
}
