package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.discovery.*
import dev.qlipbod.sync.protocol.UnverifiedPeerException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Presence is a hint, TLS is the verdict (§4/§5). Remember paired endpoints and recover
 * broken sessions with bounded backoff+jitter, without blocking mDNS callbacks. There
 * are at most 32 targets, four concurrent dials, and one session per fingerprint.
 */
class AutoConnect(
    private val daemon: SyncDaemon,
    private val discovery: DiscoveryService,
    private val onStatus: (DiscoveryStatus) -> Unit = {},
) : AutoCloseable {
    private class Target(
        val address: DaemonRuntime.HostPort,
        @Volatile var fingerprint: Fingerprint?,
        val device: DiscoveredDevice? = null,
        val onFailure: (Throwable) -> Unit = {},
        /** Give up after this many consecutive failures (remembered addresses); null retries forever. */
        val maxFailures: Int? = null,
        val onGiveUp: () -> Unit = {},
    ) {
        val cancelled = AtomicBoolean(false)
        var failures = 0
        var consecutiveFailures = 0
    }

    private val closed = AtomicBoolean(false)
    private val targets = ConcurrentHashMap<String, Target>()
    private val timers = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "qlipbod-reconnect").apply { isDaemon = true }
    }
    private val dials = ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(32),
        { task -> Thread(task, "qlipbod-dial").apply { isDaemon = true } })

    private val listener = object : DiscoveryListener {
        override fun onDeviceFound(device: DiscoveredDevice) {
            if (closed.get() || device.fingerprintHex == daemon.identity.fingerprint.hex) return
            val status = classifyDiscovery(device, daemon.trustStore)
            onStatus(status)
            if (status !is DiscoveryStatus.Paired || device.protocolVersion != ClipboardService.PROTOCOL_VERSION) return
            register(status.peer.fingerprint.hex, Target(
                DaemonRuntime.HostPort(device.address, device.port), status.peer.fingerprint, device,
            ))
        }

        override fun onDeviceLost(device: DiscoveredDevice) {
            device.fingerprintHex?.let { targets.remove(it)?.cancelled?.set(true) }
        }
    }

    @Synchronized
    private fun register(key: String, target: Target, rearm: Boolean = false) {
        if (closed.get()) return
        val existing = targets[key]
        if (existing != null && existing.address == target.address && !(rearm && existing.cancelled.get())) return
        if (existing == null && targets.size >= 32) return
        existing?.cancelled?.set(true)
        targets[key] = target
        schedule(target, 0)
    }

    /**
     * Dial [address] and keep retrying with backoff. With [maxFailures] set, stop after that many consecutive failures and
     * call [onGiveUp]: a remembered address from another network must not be retried forever (battery, noise, and needless
     * knocking on hosts of a network we merely visited). Calling this again re-arms it.
     */
    fun connectManual(
        address: DaemonRuntime.HostPort,
        onFailure: (Throwable) -> Unit = {},
        maxFailures: Int? = null,
        onGiveUp: () -> Unit = {},
    ) {
        val key = "manual:${address.host}:${address.port}"
        register(key, Target(address, null, onFailure = onFailure, maxFailures = maxFailures, onGiveUp = onGiveUp), rearm = true)
    }

    private fun schedule(target: Target, delayMs: Long) {
        if (closed.get() || target.cancelled.get()) return
        runCatching {
            timers.schedule({
                if (!closed.get() && !target.cancelled.get()) {
                    runCatching { dials.execute { attempt(target) } }
                        .onFailure { schedule(target, 1_000) }
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun attempt(target: Target) {
        if (closed.get() || target.cancelled.get()) return
        val fingerprint = target.fingerprint
        if (fingerprint != null) {
            if (!daemon.trustStore.isTrusted(fingerprint)) { target.cancelled.set(true); return }
            if (daemon.isConnected(fingerprint)) { schedule(target, 1_000); return }
        }
        try {
            val connection = daemon.connectTo(target.address.host, target.address.port, fingerprint)
            target.fingerprint = connection.peer.fingerprint
            target.failures = 0
            target.consecutiveFailures = 0
            schedule(target, 1_000)
        } catch (error: Exception) {
            if (closed.get() || target.cancelled.get()) return
            if (error is UnverifiedPeerException) {
                target.device?.let { onStatus(DiscoveryStatus.Unpaired(it)) }
                target.cancelled.set(true)
                return
            }
            target.onFailure(error)
            target.failures = minOf(target.failures + 1, 7)
            target.consecutiveFailures++
            val cap = target.maxFailures
            if (cap != null && target.consecutiveFailures >= cap) {
                target.cancelled.set(true)
                targets.values.removeIf { it === target }
                target.onGiveUp()
                return
            }
            schedule(target, minOf(30_000L, 250L shl target.failures) + Random.nextLong(125))
        }
    }

    fun start() {
        check(!closed.get()) { "auto-connect is closed" }
        discovery.browse(listener)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        targets.values.forEach { it.cancelled.set(true) }
        targets.clear()
        timers.shutdownNow()
        dials.shutdownNow()
        discovery.close()
    }
}
