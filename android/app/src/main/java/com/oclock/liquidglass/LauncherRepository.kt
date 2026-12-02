package com.oclock.liquidglass

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import org.json.JSONArray
import org.json.JSONObject

internal data class LaunchableApp(val component: ComponentName, val label: String, val icon: Drawable) {
    val key get() = component.flattenToString()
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
                j.optInt("sx", 1), j.optInt("sy", 1), j.optInt("widgetId", -1)))
        }
        LauncherLayout(items).also { it.normalize() }
    } catch (_: Exception) { LauncherLayout() }
    fun save(layout: LauncherLayout) {
        val array = JSONArray()
        layout.items.forEach { item -> array.put(JSONObject().apply {
            put("id", item.id); put("kind", item.kind); put("target", item.target)
            put("page", item.page); put("cell", item.cell); put("sx", item.spanX); put("sy", item.spanY); put("widgetId", item.widgetId)
        }) }
        prefs.edit().putString("layout", array.toString()).apply()
    }
    @Suppress("DEPRECATION")
    fun discover(): List<LaunchableApp> = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != context.packageName && it.activityInfo.exported }
        .mapNotNull { info -> runCatching {
            LaunchableApp(ComponentName(info.activityInfo.packageName, info.activityInfo.name),
                info.loadLabel(context.packageManager).toString(), boundedIcon(info.loadIcon(context.packageManager)))
        }.getOrNull() }.distinctBy { it.key }.sortedBy { it.label.lowercase() }

    private fun boundedIcon(original: Drawable): Drawable {
        val size = 160
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        original.setBounds(0, 0, size, size)
        original.draw(android.graphics.Canvas(bitmap))
        return android.graphics.drawable.BitmapDrawable(context.resources, bitmap)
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
        apps.forEach { app -> if ((first || app.key !in known) && layout.items.none { it.id == app.key }) layout.add(HomeItem(app.key, "app", app.key)) }
        if (apps.isNotEmpty()) {
            val available = apps.map { it.key }.toSet()
            layout.items.removeAll { it.kind == "app" && it.target !in available }
        }
        if (apps.isNotEmpty()) prefs.edit().putBoolean("apps_seeded", true).putStringSet("known_apps", apps.map { it.key }.toSet()).apply()
        save(layout)
    }
}
