package dev.skyfall.access

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.skyfall.core.UiNode
import dev.skyfall.core.WifiQuestion

/** One local snapshot per explicit question. No scans, listeners, network probes or Wi-Fi changes. */
object WifiStatus {
    fun answer(context: Context, nodes: List<UiNode>): String = WifiQuestion.answer(nodes, active(context))

    private fun active(context: Context): WifiQuestion.Connection? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            val network = manager.activeNetwork ?: return null
            val caps = manager.getNetworkCapabilities(network) ?: return null
            if (manager.activeNetwork != network) return null
            WifiQuestion.Connection(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            )
        } catch (_: SecurityException) {
            null
        }
    }
}
