package dev.qlipbod.app.android

import dev.qlipbod.sync.storage.SecureFiles
import java.io.File

/**
 * The last address that worked for each paired device (fingerprint -> host:port), used to dial remembered
 * devices straight away when mDNS is slow or filtered (plan §5/§9, docs/seamless-sync-plan.md S5). It is a hint
 * only: trust is still decided by the fingerprint-pinned handshake, so a stale or spoofed address just fails.
 */
class KnownAddresses(private val file: File) {
    private val lock = Any()

    data class Entry(val fingerprintHex: String, val host: String, val port: Int)

    fun all(): List<Entry> = synchronized(lock) { load() }

    fun remember(fingerprintHex: String, host: String, port: Int) {
        synchronized(lock) {
            val next = load().filterNot { it.fingerprintHex == fingerprintHex } + Entry(fingerprintHex, host, port)
            save(next.takeLast(MAX_ENTRIES))
        }
    }

    fun forget(fingerprintHex: String) {
        synchronized(lock) { save(load().filterNot { it.fingerprintHex == fingerprintHex }) }
    }

    private fun load(): List<Entry> = runCatching {
        if (!file.isFile) return@runCatching emptyList<Entry>()
        file.readLines().mapNotNull { line ->
            val eq = line.indexOf('=')
            val colon = line.lastIndexOf(':')
            if (eq <= 0 || colon <= eq) return@mapNotNull null
            val port = line.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
            Entry(line.substring(0, eq), line.substring(eq + 1, colon), port)
        }
    }.getOrDefault(emptyList())

    private fun save(entries: List<Entry>) {
        runCatching {
            SecureFiles.write(file, entries.joinToString("") { "${it.fingerprintHex}=${it.host}:${it.port}\n" })
        }
    }

    private companion object {
        const val MAX_ENTRIES = 32
    }
}
