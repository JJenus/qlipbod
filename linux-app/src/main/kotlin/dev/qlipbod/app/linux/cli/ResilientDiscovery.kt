package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.discovery.DiscoveryListener
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.identity.LocalIdentity
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * mDNS that follows the machine's network (docs/seamless-sync-plan.md): one discovery per private IPv4 address, rebuilt when
 * the set of addresses changes. A single JmDNS bound once at start goes quiet when a laptop joins another Wi-Fi, and only
 * ever covers one of several network cards, so the phone would stop finding the computer until the daemon restarted.
 *
 * Advertising and browsing are applied to every discovery that appears, exactly once each. If creating a discovery fails
 * (no multicast yet), the next poll tries again.
 */
internal class ResilientDiscovery(
    private val addresses: () -> List<String>,
    private val create: (address: String?) -> DiscoveryService,
    private val pollMillis: Long = 10_000,
    private val maxInterfaces: Int = 3,
) : DiscoveryService {
    private val lock = Any()
    private val active = LinkedHashMap<String, DiscoveryService>()
    private val advertised = HashSet<String>()
    private val browsing = HashSet<String>()
    private var identity: LocalIdentity? = null
    private var port = 0
    private var listener: DiscoveryListener? = null
    private var timer: ScheduledExecutorService? = null
    private var closed = false

    override fun advertise(identity: LocalIdentity, port: Int) {
        synchronized(lock) {
            this.identity = identity
            this.port = port
        }
        startTimer()
        reconcile()
    }

    override fun browse(listener: DiscoveryListener) {
        synchronized(lock) { this.listener = listener }
        startTimer()
        reconcile()
    }

    private fun startTimer() {
        synchronized(lock) {
            if (timer != null || closed) return
            timer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "qlipbod-mdns-watch").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay({ runCatching { reconcile() } }, pollMillis, pollMillis, TimeUnit.MILLISECONDS) }
        }
    }

    private fun reconcile() {
        val (gone, fresh) = synchronized(lock) {
            if (closed) return
            val wanted = addresses().take(maxInterfaces).ifEmpty { listOf(DEFAULT) }
            val removed = active.keys.filter { it !in wanted }.map { key ->
                advertised.remove(key)
                browsing.remove(key)
                active.remove(key)!!
            }
            removed to wanted.filter { it !in active }
        }
        gone.forEach { runCatching { it.close() } }
        for (key in fresh) {
            val service = runCatching { create(if (key == DEFAULT) null else key) }.getOrNull() ?: continue
            val keep = synchronized(lock) { if (closed) false else { active[key] = service; true } }
            if (!keep) runCatching { service.close() }
        }
        applyToAll()
    }

    /** Idempotent: advertises and browses each discovery once, as soon as the daemon has asked for either. */
    private fun applyToAll() {
        val todo = synchronized(lock) {
            active.entries.map { (key, service) ->
                val doAdvertise = identity != null && advertised.add(key)
                val doBrowse = listener != null && browsing.add(key)
                Triple(service, if (doAdvertise) identity to port else null, if (doBrowse) listener else null)
            }
        }
        for ((service, advert, browse) in todo) {
            advert?.let { (id, p) -> runCatching { service.advertise(id!!, p) } }
            browse?.let { runCatching { service.browse(it) } }
        }
    }

    override fun close() {
        val services = synchronized(lock) {
            closed = true
            timer?.shutdownNow()
            active.values.toList().also { active.clear() }
        }
        services.forEach { runCatching { it.close() } }
    }

    private companion object {
        const val DEFAULT = "default"
    }
}
