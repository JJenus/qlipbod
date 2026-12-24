package dev.qlipbod.sync.engine

import dev.qlipbod.sync.history.ClipHistory
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.sync.trust.TrustStore

/**
 * Platform-independent sync logic: pairing trust, event origin, loop prevention,
 * conflict resolution (plan §7, §9, §10).
 *
 * Invariants:
 * - Only locally originated clips are broadcast; received clips are never rebroadcast.
 * - A returning event whose [SyncEvent.origin] is us is an echo: ignored.
 * - Sensitive clips never leave the device.
 * - Conflicts resolve by total order on (sequence, origin); the loser stays in history.
 * - Untrusted peers are refused before any state changes.
 *
 * The host drives this class with platform events (clipboard change, peer message);
 * transport, discovery, and clipboard hooks live outside it so the exact same logic
 * runs on Linux and Android.
 */
class SyncEngine(
    val identity: LocalIdentity,
    private val trustStore: TrustStore,
    private val clock: MonotonicClock,
    val history: ClipHistory,
    private val eventSink: EventSink,
    private val listener: EngineListener? = null,
    private val winnerStorage: WinnerStorage? = null,
    /** Wall-clock source for [SyncEvent.sentAtMillis] (display/audit only, never ordering). */
    private val nowMillis: () -> Long? = { null },
) {

    private val restoredWinner = history.recent().maxByOrNull { it.totalOrderKey() }
    private val storedWinnerKey = winnerStorage?.load()
    private var winnerKey = listOfNotNull(restoredWinner?.totalOrderKey(), storedWinnerKey).maxOrNull()

    /** The payload may no longer be in rolling history; its durable order is still retained (§7). */
    var appliedWinner: SyncEvent? = restoredWinner?.takeIf { it.totalOrderKey() == winnerKey }
        private set

    init {
        (history.recent().map { it.sequence } + listOfNotNull(storedWinnerKey?.take(20)?.toLongOrNull()))
            .filter { it in 1 until Long.MAX_VALUE }.maxOrNull()
            ?.let(clock::observe)
        winnerKey?.takeIf { it != storedWinnerKey }?.let { winnerStorage?.save(it) }
    }

    /**
     * Local clipboard changed on this device.
     *
     * @param fromNetwork true when the host is applying a clip the engine itself delivered;
     *   such events must never be rebroadcast (loop prevention, plan §7).
     * @param sensitive true for password-manager/OTP content: excluded from sync by default.
     */
    fun onLocalClipChanged(content: String, sensitive: Boolean = false, fromNetwork: Boolean = false) {
        if (fromNetwork) return // already recorded when it arrived from the peer
        if (sensitive) return   // sync policy: sensitive never leaves the device (§10.4)

        val event = SyncEvent(
            origin = identity.deviceId,
            sequence = clock.next(),
            payload = content,
            sentAtMillis = nowMillis(),
        )
        try {
            dev.qlipbod.sync.protocol.FrameCodec.encodeFrame(event)
        } catch (_: IllegalArgumentException) {
            listener?.onLocalRejected("clipboard exceeds the encoded frame size limit")
            return
        }
        history.record(event)
        if (winnerKey == null || event.totalOrderKey() > winnerKey!!) advanceWinner(event)
        listener?.onBroadcast(event)
        eventSink.send(event)
    }

    /** A framed [event] arrived over a connection authenticated as [peer]. */
    fun onPeerMessage(peer: TrustedPeer, event: SyncEvent) {
        if (!trustStore.isTrusted(peer.fingerprint)) {
            listener?.onRejected(peer, "untrusted fingerprint ${peer.fingerprint.hex.take(12)}…")
            return
        }
        if (event.sensitive || event.sequence !in 1 until Long.MAX_VALUE ||
            (peer.deviceId != null && peer.deviceId != event.origin)) {
            listener?.onRejected(peer, "invalid origin, sequence, or sensitive clip")
            return
        }
        if (event.origin == identity.deviceId) return // our own clip bounced back: ignore
        clock.observe(event.sequence)
        if (history.contains(event.origin, event.sequence)) return // already known: dedupe

        history.record(event)
        if (winnerKey == null || event.totalOrderKey() > winnerKey!!) {
            advanceWinner(event)
            listener?.onClipApplied(event)
        }
    }

    private fun advanceWinner(event: SyncEvent) {
        val key = event.totalOrderKey()
        winnerStorage?.save(key)
        winnerKey = key
        appliedWinner = event
    }
}
