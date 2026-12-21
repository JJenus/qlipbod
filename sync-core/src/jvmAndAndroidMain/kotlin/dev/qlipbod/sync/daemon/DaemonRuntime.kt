package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.QlipbodDefaults
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.discovery.DiscoveryStatus
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import dev.qlipbod.sync.clipboard.ClipboardWatch
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The long-running composition behind the `qlipbod start` command (plan §8). One thread
 * polls the clipboard, one thread accepts inbound verified connections on the sync port,
 * and discovery + [AutoConnect] dial paired devices as they appear. `--connect` dials are
 * [initialDials]: the manual "add by IP" fallback from plan §9, used when mDNS is blocked
 * (hotspot/guest network isolation).
 *
 * All loops stop and every resource is released on [close]; the accept loop stays blocked
 * in `accept()` until the server socket is closed, so shutdown never relies on timeouts.
 */
class DaemonRuntime(
    /** The daemon being driven; exposed so hosts can report identity in banners/status. */
    val daemon: SyncDaemon,
    private val discovery: DiscoveryService,
    port: Int = QlipbodDefaults.SYNC_PORT,
    private val pollIntervalMs: Long = 500,
    private val initialDials: List<HostPort> = emptyList(),
    /** Cap on consecutive failures for [initialDials] and [dial]; null (the default) retries forever. */
    private val dialMaxFailures: Int? = null,
    private val onDialGiveUp: (HostPort) -> Unit = {},
    private val onStatus: (DiscoveryStatus) -> Unit = {},
    private val onDialFailure: (HostPort, Throwable) -> Unit = { _, _ -> },
    private val onClose: () -> Unit = {},
    private val onClipboardMode: (Boolean) -> Unit = {},
    private val onStart: () -> Unit = {},
) : AutoCloseable {

    /** A concrete dial target for the manual add-by-IP fallback. */
    data class HostPort(val host: String, val port: Int)

    private val server = ServerSocket(port)
    private val threads = CopyOnWriteArrayList<Thread>()
    private val autoConnect = AutoConnect(daemon, discovery, onStatus)
    @Volatile private var closed = false
    @Volatile private var started = false
    private var clipboardWatch: ClipboardWatch? = null
    private val terminated = CountDownLatch(1)
    private val pending = ConcurrentHashMap.newKeySet<Socket>()
    private val handshakes = ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "qlipbod-handshake").apply { isDaemon = true } })

    /** The port actually bound (useful when constructed with port = 0). */
    val boundPort: Int get() = server.localPort

    init {
        try { discovery.advertise(daemon.identity, server.localPort) }
        catch (error: Exception) { server.close(); throw error }
    }

    /** Start all loops and begin browsing. Idempotent-guarded; safe to call once. */
    fun start() {
        check(!started) { "runtime already started" }
        started = true
        clipboardWatch = runCatching { daemon.watchClipboard() }.getOrNull()
        onClipboardMode(clipboardWatch?.active == true)
        // Cover changes between the boot snapshot and subscribing to native notifications.
        daemon.poll()
        threads += thread(name = "qlipbod-poll") { pollLoop() }
        threads += thread(name = "qlipbod-accept") { acceptLoop() }
        // Browsing must never block startup: the real binder (JmDNS) synchronously lists
        // pre-announced services, which can take seconds on a quiet network. It runs on
        // a daemon thread so a shutdown mid-listing is never held up either.
        threads += thread(name = "qlipbod-browse", isDaemon = true) { autoConnect.start() }
        initialDials.forEach { address ->
            autoConnect.connectManual(address, { error -> onDialFailure(address, error) }, dialMaxFailures) { onDialGiveUp(address) }
        }
        onStart()
    }

    /**
     * Dial [address] now and keep retrying with bounded backoff while the runtime is open. Used right after
     * scan-to-pair so the first sync needs no discovery, and for remembered last-known addresses (§9). The
     * connection is still fingerprint-verified by the handshake, so a stale address only fails.
     */
    fun dial(address: HostPort) {
        check(started) { "runtime not started" }
        autoConnect.connectManual(address, { error -> onDialFailure(address, error) }, dialMaxFailures) { onDialGiveUp(address) }
    }

    /** Block the calling thread until the runtime is closed (used by the real CLI main). */
    fun awaitTermination() {
        terminated.await()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { clipboardWatch?.close() }
        runCatching { autoConnect.close() }
        runCatching { server.close() } // unblocks the accept loop
        pending.forEach { runCatching { it.close() } }
        handshakes.shutdownNow()
        daemon.close()
        threads.forEach { it.interrupt() }
        threads.forEach { runCatching { it.join(2_000) } }
        threads.clear()
        try { onClose() } finally { terminated.countDown() }
    }

    private fun pollLoop() {
        while (!closed) {
            daemon.refreshPolicy()
            if (clipboardWatch?.active != true) runCatching { daemon.poll() }
            try {
                Thread.sleep(pollIntervalMs)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    private fun acceptLoop() {
        while (!closed) {
            try {
                val socket = server.accept()
                pending += socket
                if (closed) { socket.close(); pending -= socket; return }
                try {
                    handshakes.execute {
                        try { daemon.acceptSocket(socket) }
                        catch (_: Exception) { runCatching { socket.close() } }
                        finally { pending -= socket }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    pending -= socket
                    socket.close()
                }
            } catch (e: SocketException) {
                if (closed) return
                // Transient (e.g. an SYN-flood-ish reset); keep listening.
            } catch (e: Exception) {
                if (closed) return
                // A refused handshake (untrusted peer) must never kill the accept loop;
                // the reason is already recorded in the daemon's rejectedLog.
            }
        }
    }

}
