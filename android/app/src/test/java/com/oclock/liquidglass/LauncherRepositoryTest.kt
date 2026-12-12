package com.oclock.liquidglass

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest = Config.NONE)
class LauncherRepositoryTest {
    @Test fun initialCatalogSeedDoesNotRecreateStandaloneShortcutsForFolderMembers() {
        val ac=Robolectric.buildActivity(Activity::class.java).setup(); val activity=ac.get()
        try {
            val repo=LauncherRepository(activity); repo.prefs.edit().clear().commit()
            val a=LaunchableApp(ComponentName("pkg","A"),"A",ColorDrawable(Color.WHITE))
            val b=LaunchableApp(ComponentName("pkg","B"),"B",ColorDrawable(Color.WHITE))
            val layout=LauncherLayout(mutableListOf(HomeItem("f","folder",a.key+"\n"+b.key)))
            repo.seed(layout,listOf(a,b))
            assertNotNull(layout.items.find { it.id=="f" })
            assertFalse(layout.items.any { it.kind=="app" && it.target in setOf(a.key,b.key) })
        } finally { ac.pause().stop().destroy() }
    }
    @Test fun roundTripRetainsPagesDockFoldersSpansAndWidgetIds() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup(); val activity=controller.get()
        try {
            val repo=LauncherRepository(activity); repo.prefs.edit().clear().commit()
            val layout=LauncherLayout(mutableListOf(HomeItem("a","app","pkg/Activity",-1,3),
                HomeItem("f","folder","pkg/A\npkg/B",2,0), HomeItem("w","widget","pkg/Provider",2,4,4,2,29)))
            repo.save(layout)
            assertEquals(layout.items,repo.load().items)
            repo.prefs.edit().putString("layout","{broken").commit()
            assertTrue(repo.load().items.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun seedingDoesNotResurrectRemovedShortcutsAndAddsOnlyNewApps() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup(); val activity=controller.get()
        try {
            val repo=LauncherRepository(activity); repo.prefs.edit().clear().commit()
            fun app(name:String)=LaunchableApp(ComponentName("package.$name","package.$name.Main"),name,ColorDrawable(Color.WHITE))
            val a=app("a"); val b=app("b"); val layout=LauncherLayout()
            repo.seed(layout,listOf(a)); assertNotNull(layout.items.find { it.id==a.key })
            layout.items.removeAll { it.id==a.key || it.id=="builtin-clock" }; repo.save(layout)
            repo.seed(layout,listOf(a,b))
            assertNull(layout.items.find { it.id==a.key }); assertNull(layout.items.find { it.id=="builtin-clock" })
            assertNotNull(layout.items.find { it.id==b.key })
            repo.seed(layout,listOf(a)); assertNull(layout.items.find { it.id==b.key })
            assertEquals(layout.items,repo.load().items)
        } finally { controller.pause().stop().destroy() }
    }
}
