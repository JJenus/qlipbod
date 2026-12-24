package dev.qlipbod.sync.daemon

import dev.qlipbod.sync.storage.SecureFiles
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One authenticated session as seen by the daemon at heartbeat time. Timestamps are
 * wall-clock *display/audit* state — they say that something crossed and roughly when,
 * never *what*, and never participate in ordering (which stays Lamport §7).
 */
@Serializable
data class LiveConnection(
    val fingerprint: String,
    val connectedSinceEpochMillis: Long,
    /** Last time any clip crossed this session in either direction (back-compat aggregate). */
    val lastActivityEpochMillis: Long? = null,
    /** When the last clip was accepted from this peer (local wall clock). */
    val lastReceivedAtEpochMillis: Long? = null,
    /** When the last clip was handed to this peer's transport (local wall clock). */
    val lastSentAtEpochMillis: Long? = null,
)

/**
 * What `qlipbod status` may claim about a *running* daemon (plan §13). A separate
 * `status` process cannot ask the daemon anything without opening a control channel, so
 * the daemon publishes this instead: which paired fingerprints are connected right now,
 * which port it bound, and when it last proved it was alive.
 *
 * Deliberately payload-free: fingerprint hex, counters, and wall-clock stamps used for
 * *display only* — never for ordering, which stays Lamport-monotonic (§7).
 */
@Serializable
data class LiveStatus(
    val daemonFingerprint: String,
    val syncPort: Int,
    val paused: Boolean,
    val connections: List<LiveConnection>,
    val heartbeatEpochMillis: Long,
) {
    /** Never negative: a clock that stepped backwards must not look like a fresh heartbeat. */
    fun ageMs(nowEpochMillis: Long): Long = (nowEpochMillis - heartbeatEpochMillis).coerceAtLeast(0)

    fun isStale(nowEpochMillis: Long): Boolean = ageMs(nowEpochMillis) > STALE_AFTER_MS

    companion object {
        /** Three missed heartbeats at the default interval: slow enough not to flake, fast enough to matter. */
        const val STALE_AFTER_MS = 15_000L
    }
}

/**
 * The `runtime-status.json` file beside the lock. Unlike trust/history it is derived
 * state, so an unreadable copy is simply ignored — never quarantined, never restored.
 */
class LiveStatusStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val path: File get() = file

    fun write(status: LiveStatus) = SecureFiles.write(file, json.encodeToString(LiveStatus.serializer(), status))

    fun read(): LiveStatus? =
        if (!file.isFile) null
        else runCatching { json.decodeFromString(LiveStatus.serializer(), file.readText()) }.getOrNull()

    fun delete() {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }
}

/**
 * Writes [LiveStatus] on start and then every [intervalMs] on its own daemon thread, so a
 * stalled clipboard poll can never make the daemon look dead — or alive. [close] removes
 * the file: a clean shutdown must leave no heartbeat behind that `status` might trust.
 */
class LiveStatusWriter(
    private val store: LiveStatusStore,
    private val intervalMs: Long = HEARTBEAT_INTERVAL_MS,
    private val sample: () -> LiveStatus,
) : AutoCloseable {

    @Volatile private var closed = false
    private var thread: Thread? = null

    fun start(): LiveStatusWriter {
        writeNow()
        thread = thread(name = "qlipbod-live-status", isDaemon = true) {
            while (!closed) {
                try {
                    Thread.sleep(intervalMs)
                } catch (_: InterruptedException) {
                    break
                }
                if (!closed) writeNow()
            }
        }
        return this
    }

    /** One atomic heartbeat; also the unit of behavior under test. */
    fun writeNow() {
        val status = runCatching(sample).getOrNull() ?: return
        runCatching { store.write(status) }
    }

    override fun close() {
        if (closed) return
        closed = true
        thread?.interrupt()
        thread?.let { runCatching { it.join(2_000) } }
        thread = null
        store.delete()
    }

    companion object {
        const val HEARTBEAT_INTERVAL_MS = 5_000L
    }
}
