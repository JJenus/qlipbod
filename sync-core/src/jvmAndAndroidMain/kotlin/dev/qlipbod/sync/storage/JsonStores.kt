package dev.qlipbod.sync.storage

import dev.qlipbod.sync.history.HistoryStorage
import dev.qlipbod.sync.protocol.SyncEvent
import dev.qlipbod.sync.trust.TrustedPeer
import dev.qlipbod.sync.trust.TrustStorage
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * JSON-file-backed persistence. A corrupt or missing file degrades to an empty store
 * rather than crashing the daemon — losing your trust store on a bad write is bad,
 * but not boot-looping is worse; the peer simply re-pairs. The unreadable file is
 * moved aside first ([StateQuarantine]) so the next save cannot destroy it, and
 * [onQuarantine] lets the owner-facing CLI say what happened.
 */
private val json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

private val trustListSerializer = ListSerializer(TrustedPeer.serializer())
private val eventListSerializer = ListSerializer(SyncEvent.serializer())

private fun <T> decodeOrQuarantine(
    file: File,
    onQuarantine: (QuarantinedState) -> Unit,
    decode: (String) -> T,
): T? = try {
    decode(file.readText())
} catch (error: Exception) {
    StateQuarantine.quarantine(file, error)?.let(onQuarantine)
    null
}

class JsonTrustStorage(
    private val file: File,
    private val onQuarantine: (QuarantinedState) -> Unit = {},
) : TrustStorage {

    override fun load(): List<TrustedPeer> =
        decodeOrQuarantine(file, onQuarantine) { json.decodeFromString(trustListSerializer, it) }
            ?: emptyList()

    override fun save(peers: List<TrustedPeer>) {
        SecureFiles.write(file, json.encodeToString(trustListSerializer, peers))
    }
}

class JsonHistoryStorage(
    private val file: File,
    private val onQuarantine: (QuarantinedState) -> Unit = {},
) : HistoryStorage {

    override fun load(): List<SyncEvent> =
        decodeOrQuarantine(file, onQuarantine) { json.decodeFromString(eventListSerializer, it) }
            ?: emptyList()

    override fun save(events: List<SyncEvent>) {
        SecureFiles.write(file, json.encodeToString(eventListSerializer, events))
    }
}
