package com.oclock.liquidglass

/** Plans a wallpaper change without touching the current configuration or image files. */
enum class WallpaperDestination { LOCK, HOME, BOTH }

data class WallpaperDestinationPlan(
    val changeLock: Boolean,
    val changeHome: Boolean,
    val preserveSharedHome: Boolean,
    val shareAfter: Boolean
) {
    /** The Android Recents background uses the system home wallpaper, so mirror explicit Home/Both choices there too. */
    val mirrorToAndroidHome: Boolean get() = changeHome

    fun applyTo(cfg: LockConfig, wallId: String) {
        if (preserveSharedHome) {
            cfg.homeWall = cfg.wall
            if (cfg.wall == "custom") cfg.hasCustomHomeWall = true
        }
        if (changeHome && !shareAfter) {
            cfg.homeWall = wallId
            if (wallId == "custom") cfg.hasCustomHomeWall = true
        }
        cfg.homeWallpaperShared = shareAfter
        if (changeLock) {
            cfg.wall = wallId
            if (wallId == "custom") cfg.hasCustomWall = true
            cfg.depth = false
            cfg.hasCustomSubject = false
        }
    }

    companion object {
        fun forChoice(destination: WallpaperDestination, sharedBefore: Boolean): WallpaperDestinationPlan = when (destination) {
            WallpaperDestination.LOCK -> WallpaperDestinationPlan(true, false, sharedBefore, false)
            WallpaperDestination.HOME -> WallpaperDestinationPlan(false, true, false, false)
            WallpaperDestination.BOTH -> WallpaperDestinationPlan(true, true, false, true)
        }
    }
}
