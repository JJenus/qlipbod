package dev.qlipbod.sync.discovery

import dev.qlipbod.sync.identity.LocalIdentity
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * mDNS/DNS-SD discovery on the JVM via JmDNS (plan §3; Avahi-free, pure multicast).
 * Translates the DNS-SD event model into the space-agnostic [DiscoveryService] contract:
 *
 * - [advertise] registers `_clipsync._tcp` with our label, protocol version, and
 *   fingerprint in TXT records — the identity *claim* used for the paired/unpaired badge;
 * - [browse] resolves every appearance to a [DiscoveredDevice] and reports it exactly
 *   once until the service disappears (re-announcements are deduped);
 * - [close] deregisters everything so the same instance can be restarted after a network
 *   change (plan §3).
 *
 * Trust is deliberately absent here: the caller classifies against its trust store, and
 * the connection handshake remains the gatekeeper (§4, §5).
 */
class JmDnsDiscovery(
    private val jmdns: JmDNS,
    private val serviceType: String = ClipboardService.TYPE,
) : DiscoveryService {

    private var advertisement: ServiceInfo? = null
    private var listener: ServiceListener? = null
    private var retries: ScheduledExecutorService? = null

    override fun advertise(identity: LocalIdentity, port: Int) {
        check(advertisement == null) { "already advertising on $serviceType" }
        val info = ServiceInfo.create(
            serviceType,
            ClipboardService.instanceName(identity.deviceId.value),
            port,
            0,
            0,
            ClipboardService.txt(identity.deviceId.value, identity.fingerprint.hex),
        )
        jmdns.registerService(info)
        advertisement = info
    }

    override fun browse(listener: DiscoveryListener) {
        check(this.listener == null) { "already browsing $serviceType" }
        val executor = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "qlipbod-mdns-retry").apply { isDaemon = true }
        }
        retries = executor
        val adapter = object : ServiceListener {
            /** Instance names already reported, so periodic re-announcements stay silent. */
            private val announced = mutableSetOf<String>()

            /** Names reported before their TXT arrived; reported again once TXT shows up. */
            private val announcedWithoutTxt = mutableSetOf<String>()

            private val tracker = ResolveRetryTracker(MAX_NO_TXT_RESOLVES)

            override fun serviceAdded(event: ServiceEvent) {
                // The full record is delivered via serviceResolved once requested.
                jmdns.requestServiceInfo(event.type, event.name, false)
            }

            override fun serviceResolved(event: ServiceEvent) {
                val info = event.info
                val txt = readTxt(info)

                // JmDNS can resolve a service before its TXT records have arrived (the DATA_PENDING resolve), and
                // without our TXT (label + fingerprint) the badge logic would mislabel it as unpaired (§4). Retry a
                // bounded number of times, never from inside this callback and never persistently: a synchronous,
                // persistent re-request re-drives this callback and, once the counter reset, spun forever until the
                // heap was exhausted (device run 2026-12-20, Bug 1).
                if (txt.isEmpty()) {
                    val attempt = tracker.nextAttempt(info.name)
                    if (attempt != null) {
                        runCatching {
                            executor.schedule(
                                Runnable { runCatching { jmdns.requestServiceInfo(event.type, event.name, false) } },
                                attempt * RETRY_STEP_MS,
                                TimeUnit.MILLISECONDS,
                            )
                        }
                        return
                    }
                    if (announced.add(info.name)) {
                        announcedWithoutTxt.add(info.name)
                        listener.onDeviceFound(info.toDiscoveredDevice(txt))
                    }
                    return
                }

                tracker.forget(info.name)
                if (announced.add(info.name) || announcedWithoutTxt.remove(info.name)) {
                    listener.onDeviceFound(info.toDiscoveredDevice(txt))
                }
            }

            override fun serviceRemoved(event: ServiceEvent) {
                listener.onDeviceLost(event.info.toDiscoveredDevice(readTxt(event.info)))
                announced.remove(event.info.name)
                announcedWithoutTxt.remove(event.info.name)
                tracker.forget(event.info.name)
            }
        }
        jmdns.addServiceListener(serviceType, adapter)
        jmdns.list(serviceType) // resolve anything already announced before we subscribed
        this.listener = adapter
    }

    override fun close() {
        listener?.let { runCatching { jmdns.removeServiceListener(serviceType, it) } }
        listener = null
        retries?.shutdownNow()
        retries = null
        advertisement?.let { runCatching { jmdns.unregisterService(it) } }
        advertisement = null
    }

    private companion object {
        /** Resolves JmDNS can deliver without TXT before we report a device anyway. */
        const val MAX_NO_TXT_RESOLVES = 5

        /** Back-off step between TXT retries: 300 ms, 600 ms, ... */
        const val RETRY_STEP_MS = 300L
    }
}

private fun readTxt(info: ServiceInfo): Map<String, String> =
    info.getPropertyNames().toList()
        .associate { name -> name.lowercase() to (info.getPropertyString(name) ?: "") }

private fun ServiceInfo.toDiscoveredDevice(txt: Map<String, String>): DiscoveredDevice {
    val address = inet4Addresses.firstOrNull()?.hostAddress
        ?: hostAddress
        ?: ""
    return DiscoveredDevice(
        label = txt[ClipboardService.TXT_LABEL]?.takeIf { it.isNotEmpty() } ?: name,
        address = address,
        port = port,
        fingerprintHex = txt[ClipboardService.TXT_FINGERPRINT]?.takeIf { it.isNotEmpty() },
        protocolVersion = txt[ClipboardService.TXT_VERSION]?.toIntOrNull()
            ?: ClipboardService.PROTOCOL_VERSION,
    )
}