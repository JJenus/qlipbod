package dev.qlipbod.app.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.InetSocketAddress

/**
 * Explains a failed LAN connection in the app log (docs/android-device-testing.md): which network the process is bound to,
 * which networks exist, and whether each one can reach the target. The probe uses each network's own socket factory, so it
 * shows whether the process-wide Wi-Fi binding (WifiBinder) or the routing itself is why a connect fails instantly.
 * Logs addresses and error classes only, never clipboard text or secrets.
 */
object NetDiag {
    fun probe(context: Context, host: String, port: Int) {
        val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        AppLog.w(
            "netdiag:start",
            "target=$host:$port bound=${describe(connectivity, connectivity.boundNetworkForProcess)} active=${describe(connectivity, connectivity.activeNetwork)}",
        )
        for (network in connectivity.allNetworks) {
            val result = try {
                network.socketFactory.createSocket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), PROBE_TIMEOUT_MS)
                    "connected"
                }
            } catch (error: Exception) {
                "${error.javaClass.simpleName}: ${error.message.orEmpty().take(80)}"
            }
            AppLog.w("netdiag:network", "${describe(connectivity, network)} -> $result")
        }
    }

    private fun describe(connectivity: ConnectivityManager, network: Network?): String {
        if (network == null) return "none"
        val caps = connectivity.getNetworkCapabilities(network) ?: return "net${network.networkHandle}(no caps)"
        val transports = listOf(
            NetworkCapabilities.TRANSPORT_WIFI to "wifi",
            NetworkCapabilities.TRANSPORT_CELLULAR to "cellular",
            NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
            NetworkCapabilities.TRANSPORT_VPN to "vpn",
        ).filter { caps.hasTransport(it.first) }.joinToString("+") { it.second }.ifEmpty { "other" }
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return "net${network.networkHandle}($transports internet=$internet validated=$validated)"
    }

    private const val PROBE_TIMEOUT_MS = 1_500
}
