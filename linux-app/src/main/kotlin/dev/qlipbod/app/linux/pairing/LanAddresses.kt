package dev.qlipbod.app.linux.pairing

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The private IPv4 addresses a phone on the same network could reach (plan §3/§9). Loopback, link-local,
 * and container/VM bridges are skipped because a phone can never use them; `192.168/16` sorts first since
 * home routers and phone hotspots hand those out.
 */
internal object LanAddresses {
    private val VIRTUAL_PREFIXES = listOf("docker", "br-", "veth", "virbr", "vmnet", "vboxnet", "tailscale", "zt", "lo")

    fun ipv4(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .filterNot { nic -> VIRTUAL_PREFIXES.any { nic.name.startsWith(it) } }
            .flatMap { nic -> nic.interfaceAddresses.map { it.address } }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
            .sortedBy { address -> if (address.startsWith("192.168.")) 0 else if (address.startsWith("10.")) 1 else 2 }
            .take(8)
    }.getOrDefault(emptyList())
}
