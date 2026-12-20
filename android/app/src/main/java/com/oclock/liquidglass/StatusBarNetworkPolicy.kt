package com.oclock.liquidglass

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build

internal data class StatusBarNetworkSnapshot(
    val label: String,
    val isWifi: Boolean,
    val hasInternet: Boolean,
    val signalLevel: Int
)

/** Read live network state without polling or requesting location/phone-state permissions. */
internal object StatusBarNetworkPolicy {
    fun read(context: Context): StatusBarNetworkSnapshot {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return disconnected()
        val network = runCatching { manager.activeNetwork }.getOrNull() ?: return disconnected()
        val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return disconnected()
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val signal = when {
            wifi -> wifiSignalLevel(context)
            cellular -> cellularSignalLevel(caps)
            else -> 4
        }
        val label = when {
            !validated -> "لا إنترنت"
            wifi -> "Wi-Fi"
            cellular -> "خلوي"
            else -> "متصل"
        }
        return StatusBarNetworkSnapshot(label, wifi, validated, signal)
    }

    internal fun wifiSignalLevel(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -75 -> 2
        rssi >= -85 -> 1
        else -> 0
    }

    internal fun cellularSignalLevel(dbm: Int): Int = when {
        dbm >= -75 -> 4
        dbm >= -90 -> 3
        dbm >= -105 -> 2
        dbm >= -115 -> 1
        else -> 0
    }

    @Suppress("DEPRECATION")
    private fun wifiSignalLevel(context: Context): Int {
        val rssi = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.connectionInfo?.rssi ?: -127
        }.getOrDefault(-127)
        return if (rssi == -127) 3 else wifiSignalLevel(rssi)
    }

    private fun cellularSignalLevel(caps: NetworkCapabilities): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 3
        val dbm = runCatching { caps.signalStrength }.getOrDefault(NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED)
        return if (dbm == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 3 else cellularSignalLevel(dbm)
    }

    private fun disconnected() = StatusBarNetworkSnapshot("غير متصل", false, false, 0)
}
