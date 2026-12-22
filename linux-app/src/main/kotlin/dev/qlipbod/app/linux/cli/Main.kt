package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.clipboard.linuxClipboard
import dev.qlipbod.app.linux.clipboard.linuxDiagnostics
import dev.qlipbod.sync.discovery.DiscoveryListener
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.discovery.JmDnsDiscovery
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.app.linux.pairing.PairingAdvertiser
import dev.qlipbod.sync.discovery.ClipboardService
import dev.qlipbod.app.linux.pairing.LanAddresses
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.system.exitProcess

/**
 * Real (non-test) platform bindings for QlipbodCli: the X11 clipboard via `xclip` and
 * mDNS discovery via JmDNS. If mDNS cannot start (for example a host with no multicast
 * interface), discovery degrades to [NoopDiscovery] — the daemon still polls the
 * clipboard and accepts inbound dials, and the `--connect` manual fallback still works.
 */
fun main(args: Array<String>) {
    val platform = object : QlipbodPlatform {
        private var warnedAboutMdns = false

        override fun newClipboard() = linuxClipboard()

        override fun diagnostics() = linuxDiagnostics()

        /** One mDNS discovery per private IPv4 address, rebuilt when the machine changes network. */
        override fun newDiscovery(): DiscoveryService = ResilientDiscovery(
            addresses = { LanAddresses.ipv4() },
            create = { address ->
                try {
                    jmdnsDiscoveryFor(address)
                } catch (e: Exception) {
                    if (!warnedAboutMdns) {
                        warnedAboutMdns = true
                        System.err.println("qlipbod: mDNS unavailable (${e.message}); will keep retrying, --connect still works")
                    }
                    throw e
                }
            },
        )

        /** A typed-PIN window advertises itself only while it is open, on its own short-lived JmDNS. */
        override fun newPairingAdvertiser() = PairingAdvertiser { identity, port ->
            val mdns = MdnsFactory.create()
            val info = ServiceInfo.create(
                ClipboardService.PAIR_TYPE,
                ClipboardService.instanceName(identity.deviceId.value),
                port, 0, 0,
                ClipboardService.txt(identity.deviceId.value, identity.fingerprint.hex),
            )
            mdns.registerService(info)
            AutoCloseable {
                runCatching { mdns.unregisterService(info) }
                runCatching { mdns.close() }
            }
        }

        override fun close() = Unit
    }
    exitProcess(
        QlipbodCli.run(args, platform).also { System.out.flush() }, // stdout to a pipe/file is buffered; don't drop banners
    )
}

/** Discovery that does nothing — used when mDNS is unavailable (headless/no multicast). */
object NoopDiscovery : DiscoveryService {
    override fun advertise(identity: LocalIdentity, port: Int) = Unit
    override fun browse(listener: DiscoveryListener) = Unit
    override fun close() = Unit
}

/** A discovery bound to [address] that also closes its JmDNS (whose threads are non-daemon) when closed. */
private fun jmdnsDiscoveryFor(address: String?): DiscoveryService {
    val mdns: JmDNS = MdnsFactory.create(listOfNotNull(address))
    val discovery = JmDnsDiscovery(mdns)
    return object : DiscoveryService by discovery {
        override fun close() {
            runCatching { discovery.close() }
            runCatching { mdns.close() }
        }
    }
}
