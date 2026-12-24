package dev.qlipbod.app.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Keeps this app's sockets on the Wi-Fi network (plan §8, docs/seamless-sync-plan.md S9).
 *
 * When a router or hotspot has no internet, Android keeps mobile data as the default network, so a connection to a
 * LAN address like 192.168.x.y would leave over the cellular interface and fail. The request below deliberately
 * asks for any Wi-Fi network without requiring internet or validation, and binds the process to it while it exists.
 * The app only ever talks to LAN peers, so nothing it does needs the default route. It unbinds when Wi-Fi goes away
 * or on [close], leaving normal routing untouched. When the phone is itself the hotspot there is no Wi-Fi client
 * network to bind, and the default routing already reaches the connected computers.
 */
class WifiBinder(
    context: Context,
    private val onAvailable: () -> Unit = {},
    private val onLost: () -> Unit = {},
) : AutoCloseable {
    private val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start() {
        if (callback != null) return
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val bound = runCatching { connectivity.bindProcessToNetwork(network) }.getOrDefault(false)
                AppLog.i("net:bind-wifi", "bound=$bound")
                runCatching { onAvailable() }
            }

            override fun onLost(network: Network) {
                runCatching { connectivity.bindProcessToNetwork(null) }
                AppLog.i("net:unbind-wifi")
                runCatching { onLost() }
            }
        }
        try {
            connectivity.requestNetwork(request, networkCallback)
            callback = networkCallback
        } catch (error: Exception) {
            AppLog.w("net:bind-error", error.javaClass.simpleName)
        }
    }

    @Synchronized
    override fun close() {
        val current = callback ?: return
        callback = null
        runCatching { connectivity.unregisterNetworkCallback(current) }
        runCatching { connectivity.bindProcessToNetwork(null) }
    }
}
