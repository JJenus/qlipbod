package dev.qlipbod.app.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.qlipbod.sync.discovery.ClipboardService
import java.net.Inet4Address

/**
 * Lists computers that currently have a typed-PIN pairing window open (`_clipsync-pair._tcp`, docs/seamless-sync-plan.md
 * S10), so the camera-less path needs only the PIN, never an IP or port. The advert carries no secret and its
 * fingerprint is only a hint: the J-PAKE exchange decides trust. Services are resolved one at a time because
 * NsdManager rejects concurrent resolves.
 */
class NsdPairBrowser(context: Context) {
    data class Nearby(val name: String, val label: String, val host: String, val port: Int, val fingerprintHex: String?)

    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var resolveGeneration = 0
    private val found = LinkedHashMap<String, Nearby>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var stopped = true
    private var listener: NsdManager.DiscoveryListener? = null
    private var onChange: (List<Nearby>) -> Unit = {}

    fun start(onChange: (List<Nearby>) -> Unit) {
        synchronized(lock) {
            if (!stopped) return
            stopped = false
            this.onChange = onChange
        }
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = AppLog.i("nearby:browse-started")

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.orEmpty().contains("_clipsync-pair")) return
                synchronized(lock) { queue.addLast(serviceInfo) }
                pump()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val snapshot = synchronized(lock) {
                    found.remove(serviceInfo.serviceName)
                    found.values.toList()
                }
                notifyChange(snapshot)
            }

            override fun onDiscoveryStopped(serviceType: String) = AppLog.i("nearby:browse-stopped")

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = AppLog.w("nearby:browse-failed", "code=$errorCode")

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = AppLog.w("nearby:browse-stop-failed", "code=$errorCode")
        }
        synchronized(lock) { listener = discovery }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        } catch (error: Exception) {
            AppLog.w("nearby:browse-error", error.javaClass.simpleName)
        }
    }

    fun stop() {
        val current = synchronized(lock) {
            stopped = true
            queue.clear()
            found.clear()
            resolving = false
            onChange = {}
            listener.also { listener = null }
        } ?: return
        runCatching { nsd.stopServiceDiscovery(current) }
    }

    private fun pump() {
        val next = synchronized(lock) {
            if (stopped || resolving || queue.isEmpty()) return
            resolving = true
            resolveGeneration++
            queue.removeFirst()
        }
        val generation = synchronized(lock) { resolveGeneration }
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w("nearby:resolve-failed", "code=$errorCode")
                synchronized(lock) { if (generation == resolveGeneration) resolving = false }
                pump()
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                try {
                    handleResolved(serviceInfo)
                } finally {
                    synchronized(lock) { if (generation == resolveGeneration) resolving = false }
                    pump()
                }
            }
        }
        try {
            nsd.resolveService(next, resolveListener)
            // NsdManager sometimes never answers a resolve; without this the whole queue would stall for good.
            handler.postDelayed({
                val stuck = synchronized(lock) { (resolving && generation == resolveGeneration).also { if (it) resolving = false } }
                if (stuck) {
                    AppLog.w("nearby:resolve-timeout", "name=${next.serviceName}")
                    pump()
                }
            }, RESOLVE_TIMEOUT_MS)
        } catch (error: Exception) {
            AppLog.w("nearby:resolve-error", error.javaClass.simpleName)
            synchronized(lock) { resolving = false }
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        val host = info.host as? Inet4Address ?: return
        fun attribute(key: String): String? = info.attributes[key]?.toString(Charsets.UTF_8)
        val nearby = Nearby(
            name = info.serviceName,
            label = attribute(ClipboardService.TXT_LABEL) ?: info.serviceName,
            host = host.hostAddress ?: return,
            port = info.port,
            fingerprintHex = attribute(ClipboardService.TXT_FINGERPRINT),
        )
        AppLog.i("nearby:found", "label=${nearby.label.take(32)} fp=${AppLog.fp(nearby.fingerprintHex.orEmpty())}")
        val snapshot = synchronized(lock) {
            if (stopped) return
            found[info.serviceName] = nearby
            found.values.toList()
        }
        notifyChange(snapshot)
    }

    private fun notifyChange(snapshot: List<Nearby>) {
        val callback = synchronized(lock) { onChange }
        callback(snapshot)
    }

    private companion object {
        const val RESOLVE_TIMEOUT_MS = 10_000L
        const val SERVICE_TYPE = "_clipsync-pair._tcp"
    }
}
