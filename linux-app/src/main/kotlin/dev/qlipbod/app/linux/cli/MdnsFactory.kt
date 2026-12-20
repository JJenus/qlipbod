package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.pairing.LanAddresses
import java.net.InetAddress
import javax.jmdns.JmDNS

/**
 * Creates the JmDNS instance bound to the LAN IPv4 address. `JmDNS.create()` may pick an IPv6 link-local address as
 * the host identity, which made the desktop's advert carry no A record: phones skip non-IPv4 services, so
 * auto-reconnect and the nearby list never saw the computer (device run 2026-12-20, Bug 2).
 */
internal object MdnsFactory {
    fun create(lanAddresses: List<String> = LanAddresses.ipv4()): JmDNS {
        val ipv4 = lanAddresses.firstNotNullOfOrNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        return if (ipv4 != null) JmDNS.create(ipv4) else JmDNS.create()
    }
}
