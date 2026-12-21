package dev.qlipbod.app.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import dev.qlipbod.sync.discovery.ClipboardService
import dev.qlipbod.sync.discovery.DiscoveredDevice
import dev.qlipbod.sync.discovery.DiscoveryListener
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.identity.LocalIdentity
import java.net.Inet4Address

/**
 * mDNS/DNS-SD on Android through [NsdManager] (plan §3: same `_clipsync._tcp` service type and TXT model as the
 * Linux JmDNS side). Advertising makes the phone dialable by the desktop; browsing feeds the core `AutoConnect`,
 * which only ever dials fingerprints already in the trust store, so discovery stays a hint and the handshake the
 * verdict (§4/§5).
 *
 * NsdManager allows one resolve at a time, so found services are resolved from a queue. A default-network change
 * (joining Wi-Fi, switching to a hotspot) re-registers and re-browses after a short debounce (§3).
 */
class NsdDiscovery(context: Context) : DiscoveryService {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var identity: LocalIdentity? = null
    private var port = 0
    private var listener: DiscoveryListener? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var sawInitialNetwork = false
    private var closed = false
    private var resolving = false
    private var resolveGeneration = 0
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val found = HashMap<String, DiscoveredDevice>()
    private var ownName: String? = null

    private val restartTask = Runnable { restart() }

    override fun advertise(identity: LocalIdentity, port: Int) {
        synchronized(lock) {
            this.identity = identity
            this.port = port
            ownName = ClipboardService.instanceName(identity.deviceId.value)
        }
        register()
    }

    override fun browse(listener: DiscoveryListener) {
        synchronized(lock) { this.listener = listener }
        startBrowse()
        watchNetwork()
    }

    override fun close() {
        synchronized(lock) { closed = true }
        handler.removeCallbacksAndMessages(null)
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
        unregister()
        stopBrowse()
    }

    private fun register() {
        val id = synchronized(lock) { identity } ?: return
        val advertisedPort = synchronized(lock) { port }
        val info = NsdServiceInfo().apply {
            serviceName = ClipboardService.instanceName(id.deviceId.value)
            serviceType = SERVICE_TYPE
            setPort(advertisedPort)
            setAttribute(ClipboardService.TXT_LABEL, id.deviceId.value)
            setAttribute(ClipboardService.TXT_VERSION, ClipboardService.PROTOCOL_VERSION.toString())
            setAttribute(ClipboardService.TXT_FINGERPRINT, id.fingerprint.hex)
        }
        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                AppLog.i("nsd:registered", "name=${serviceInfo.serviceName} port=$advertisedPort")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w("nsd:register-failed", "code=$errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                AppLog.i("nsd:unregistered")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w("nsd:unregister-failed", "code=$errorCode")
            }
        }
        synchronized(lock) { registration = registrationListener }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (error: Exception) {
            AppLog.w("nsd:register-error", error.javaClass.simpleName)
        }
    }

    private fun unregister() {
        val current = synchronized(lock) { registration.also { registration = null } } ?: return
        runCatching { nsd.unregisterService(current) }
    }

    private fun startBrowse() {
        val browseListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                AppLog.i("nsd:browse-started", serviceType)
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.orEmpty().contains("_clipsync")) return
                if (serviceInfo.serviceName == synchronized(lock) { ownName }) return
                AppLog.i("nsd:found", "name=${serviceInfo.serviceName}")
                synchronized(lock) { queue.addLast(serviceInfo) }
                pump()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val gone = synchronized(lock) { found.remove(serviceInfo.serviceName) }
                AppLog.i("nsd:lost", "name=${serviceInfo.serviceName}")
                if (gone != null) synchronized(lock) { listener }?.onDeviceLost(gone)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                AppLog.i("nsd:browse-stopped")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w("nsd:browse-failed", "code=$errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w("nsd:browse-stop-failed", "code=$errorCode")
            }
        }
        synchronized(lock) { discovery = browseListener }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, browseListener)
        } catch (error: Exception) {
            AppLog.w("nsd:browse-error", error.javaClass.simpleName)
        }
    }

    private fun stopBrowse() {
        val current = synchronized(lock) {
            queue.clear()
            found.clear()
            resolving = false
            discovery.also { discovery = null }
        } ?: return
        runCatching { nsd.stopServiceDiscovery(current) }
    }

    /** NsdManager rejects concurrent resolves, so drain the queue one service at a time. */
    private fun pump() {
        val next = synchronized(lock) {
            if (closed || resolving || queue.isEmpty()) return
            resolving = true
            resolveGeneration++
            queue.removeFirst()
        }
        val generation = synchronized(lock) { resolveGeneration }
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                AppLog.w("nsd:resolve-failed", "name=${serviceInfo.serviceName} code=$errorCode")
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
                    AppLog.w("nsd:resolve-timeout", "name=${next.serviceName}")
                    pump()
                }
            }, RESOLVE_TIMEOUT_MS)
        } catch (error: Exception) {
            AppLog.w("nsd:resolve-error", error.javaClass.simpleName)
            synchronized(lock) { resolving = false }
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        val host = info.host
        if (host !is Inet4Address) {
            AppLog.w("nsd:skip-non-ipv4", "name=${info.serviceName}")
            return
        }
        fun attribute(key: String): String? = info.attributes[key]?.toString(Charsets.UTF_8)
        val device = DiscoveredDevice(
            label = attribute(ClipboardService.TXT_LABEL) ?: info.serviceName,
            address = host.hostAddress ?: return,
            port = info.port,
            fingerprintHex = attribute(ClipboardService.TXT_FINGERPRINT),
            protocolVersion = attribute(ClipboardService.TXT_VERSION)?.toIntOrNull() ?: ClipboardService.PROTOCOL_VERSION,
        )
        if (device.fingerprintHex != null && device.fingerprintHex == synchronized(lock) { identity }?.fingerprint?.hex) {
            AppLog.i("nsd:skip-self", "name=${info.serviceName}")
            return
        }
        synchronized(lock) { found[info.serviceName] = device }
        AppLog.i("nsd:resolved", "name=${info.serviceName} address=${device.address}:${device.port} fp=${AppLog.fp(device.fingerprintHex.orEmpty())}")
        synchronized(lock) { listener }?.onDeviceFound(device)
    }

    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // The default-network callback fires once on registration; only later changes need a restart.
                val initial = synchronized(lock) { !sawInitialNetwork.also { sawInitialNetwork = true } }
                AppLog.i("net:available", if (initial) "initial" else "changed")
                if (!initial) scheduleRestart()
            }

            override fun onLost(network: Network) {
                AppLog.i("net:lost")
            }
        }
        networkCallback = callback
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (error: Exception) {
            AppLog.w("net:watch-error", error.javaClass.simpleName)
        }
    }

    private fun scheduleRestart() {
        handler.removeCallbacks(restartTask)
        handler.postDelayed(restartTask, RESTART_DEBOUNCE_MS)
    }

    private fun restart() {
        if (synchronized(lock) { closed }) return
        AppLog.i("nsd:restart")
        unregister()
        stopBrowse()
        // Re-registering at once races the unregister and Android renames the service "(2)" (device run 2026-12-20),
        // which then shows up in our own browse. Give the unregister a moment first.
        handler.postDelayed({
            if (synchronized(lock) { closed }) return@postDelayed
            register()
            startBrowse()
        }, REREGISTER_DELAY_MS)
    }

    private companion object {
        const val RESOLVE_TIMEOUT_MS = 10_000L
        const val SERVICE_TYPE = "_clipsync._tcp"
        const val RESTART_DEBOUNCE_MS = 1_500L
        const val REREGISTER_DELAY_MS = 600L
    }
}
