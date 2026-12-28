package dev.qlipbod.sync.net

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The private IPv4 addresses another device on the same network could reach (plan §3/§9), shared by the computer and the
 * phone. Loopback, link-local, container/VM bridges and mobile-data interfaces are skipped because a peer can never use them;
 * `192.168/16` sorts first since home routers and phone hotspots hand those out.
 */
object LanAddresses {
    private val VIRTUAL_PREFIXES = listOf(
        "docker", "br-", "veth", "virbr", "vmnet", "vboxnet", "tailscale", "zt", "lo",
        "rmnet", "ccmni", "v4-", "dummy", "tun",
    )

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
