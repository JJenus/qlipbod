package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.pairing.LanAddresses
import java.net.Inet4Address
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

class MdnsFactoryTest {
    @Test
    fun `mDNS is bound to the LAN IPv4 address so adverts carry an A record`() {
        assumeTrue("needs a private IPv4 interface", LanAddresses.ipv4().isNotEmpty())
        val mdns = MdnsFactory.create()
        try {
            assertTrue(mdns.inetAddress is Inet4Address, "expected IPv4, got ${mdns.inetAddress}")
        } finally {
            mdns.close()
        }
    }
}
