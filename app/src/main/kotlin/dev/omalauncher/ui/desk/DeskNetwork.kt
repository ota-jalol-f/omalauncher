package dev.omalauncher.ui.desk

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager

class DeskNetwork(
    context: Context,
    private val changed: () -> Unit,
) {
    enum class Kind { NONE, WIFI, MOBILE, WIRED }

    class Now(
        val kind: Kind,
        val level: Float,
        val name: String,
    )

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val phone = context.getSystemService(TelephonyManager::class.java)

    var now = Now(Kind.NONE, 0f, "")
        private set

    init {
        connectivity.registerDefaultNetworkCallback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Watch(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) else Watch(),
            Handler(Looper.getMainLooper()),
        )
    }

    private inner class Watch : ConnectivityManager.NetworkCallback {
        constructor() : super()

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
        constructor(flags: Int) : super(flags)

        override fun onCapabilitiesChanged(
            network: Network,
            caps: NetworkCapabilities,
        ) = publish(read(caps))

        override fun onLost(network: Network) = publish(Now(Kind.NONE, 0f, ""))
    }

    private fun publish(next: Now) {
        now = next
        changed()
    }

    private fun wifiLevel(rssi: Int): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return (wifi.calculateSignalLevel(rssi) + 1f) / (wifi.maxSignalLevel + 1f)
        @Suppress("DEPRECATION")
        return (WifiManager.calculateSignalLevel(rssi, 5) + 1f) / 5f
    }

    private fun read(caps: NetworkCapabilities): Now {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return Now(Kind.NONE, 0f, "")
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val info = caps.transportInfo as? WifiInfo
                val rssi = info?.rssi ?: caps.signalStrength
                val level = if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 1f else wifiLevel(rssi)
                Now(Kind.WIFI, level, info?.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != WifiManager.UNKNOWN_SSID }.orEmpty())
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val bars = runCatching { phone.signalStrength?.level }.getOrNull()
                Now(Kind.MOBILE, if (bars == null) 1f else (bars + 1f) / 5f, runCatching { phone.networkOperatorName }.getOrNull().orEmpty())
            }
            else -> Now(Kind.WIRED, 1f, "")
        }
    }
}
