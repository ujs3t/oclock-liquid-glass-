package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import java.util.IdentityHashMap

/** Shared in-process state used by the foreground launcher Activity and the overlay service. */
internal object OverlayRuntimeState {
    @Volatile private var lockConfig: LockConfig? = null
    @Volatile private var controlCenterConfig: ControlCenterConfig? = null

    val backdrop = LiquidGlassShaders.BackdropState()
    val controlBridgeState = ControlBridgeRuntimeState()

    @Volatile
    var flashOn: Boolean = false

    @Synchronized
    fun lockConfig(store: StateStore): LockConfig = lockConfig ?: store.load().also { lockConfig = it }

    @Synchronized
    fun controlCenterConfig(store: StateStore): ControlCenterConfig =
        controlCenterConfig ?: store.loadControlCenterConfig().also { controlCenterConfig = it }
}

/** Mutable device-session values shared by separate Activity and Service bridge instances. */
internal class ControlBridgeRuntimeState {
    @Volatile var sessionBrightness01: Float? = null
    @Volatile var torchLevel: Int = 3
    @Volatile var eyeComfortOn: Boolean = false
    @Volatile var eyeComfortStrength: Float = 0.42f
    @Volatile var keepScreenOn: Boolean = false

    @Volatile var airplaneOverride: Boolean? = null
    @Volatile var wifiOverride: Boolean? = null
    @Volatile var bluetoothOverride: Boolean? = null
    @Volatile var cellularOverride: Boolean? = null
    @Volatile var hotspotOverride: Boolean = false
    @Volatile var locationOverride: Boolean? = null
    @Volatile var darkModeOverride: Boolean? = null

    @Volatile var timerTotalSec: Int = 300
    @Volatile var timerRemainingSec: Int = 300
    @Volatile var timerRunning: Boolean = false
    @Volatile var timerEndUptimeMs: Long = 0L
}

/** Keeps the app player/session shared while MainActivity and the overlay FGS overlap. */
internal object MediaControllerPool {
    private var shared: MediaController? = null
    private val owners = IdentityHashMap<Any, Unit>()

    @Synchronized
    fun acquire(
        context: Context,
        owner: Any,
        listener: (TrackInfo, Bitmap?, Boolean, Double, Double) -> Unit
    ): MediaController {
        val controller = shared ?: MediaController(context.applicationContext).also { shared = it }
        owners[owner] = Unit
        controller.setStateListener(owner, listener)
        return controller
    }

    fun release(owner: Any, controller: MediaController) {
        val shouldShutdown = synchronized(this) {
            controller.removeStateListener(owner)
            controller.removeLibraryListener(owner)
            owners.remove(owner)
            if (owners.isEmpty() && shared === controller) {
                shared = null
                true
            } else {
                false
            }
        }
        if (shouldShutdown) controller.shutdown()
    }
}

/** One NotificationHub backs both the in-launcher and system-overlay notification views. */
internal object NotificationHubPool {
    private var shared: NotificationHub? = null
    private val owners = IdentityHashMap<Any, Unit>()

    @Synchronized
    fun acquire(context: Context, owner: Any): NotificationHub {
        val hub = shared ?: NotificationHub(context.applicationContext).also { shared = it }
        owners[owner] = Unit
        return hub
    }

    fun release(owner: Any, hub: NotificationHub) {
        val shouldShutdown = synchronized(this) {
            hub.removeListener(owner)
            owners.remove(owner)
            if (owners.isEmpty() && shared === hub) {
                shared = null
                true
            } else {
                false
            }
        }
        if (shouldShutdown) hub.shutdown()
    }
}
