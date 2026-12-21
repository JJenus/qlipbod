package dev.qlipbod.sync.protocol

import dev.qlipbod.sync.identity.DeviceId

/**
 * Liveness signal without a wire change: an ordinary framed event with sequence 0 and an empty payload. Sequence 0 is
 * outside the valid clip range, so a peer that predates heartbeats rejects it as an invalid event (a diagnostic notice,
 * nothing applied, the connection untouched), while a peer that understands it only records "the other side is alive".
 *
 * A TCP connection can look open for minutes after the other side vanished (laptop suspended, Wi-Fi switched without a
 * FIN). Peers that exchange heartbeats close a connection that goes silent so discovery can reconnect it.
 */
object Heartbeat {
    fun event(origin: DeviceId): SyncEvent = SyncEvent(origin = origin, sequence = 0, payload = "")

    fun isHeartbeat(event: SyncEvent): Boolean = event.sequence == 0L && event.payload.isEmpty() && !event.sensitive
}
