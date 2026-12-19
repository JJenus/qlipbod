package dev.qlipbod.app.linux.pairing

import kotlin.test.Test
import kotlin.test.assertTrue

class LanAddressesTest {
    @Test
    fun `reported addresses are private dotted IPv4 and never loopback or link local`() {
        val addresses = LanAddresses.ipv4()
        assertTrue(addresses.size <= 8)
        assertTrue(addresses.all { a -> a.split('.').size == 4 && a.split('.').all { it.toInt() in 0..255 } })
        assertTrue(addresses.none { it.startsWith("127.") || it.startsWith("169.254.") })
        assertTrue(addresses.all { it.startsWith("10.") || it.startsWith("192.168.") || Regex("172\\.(1[6-9]|2\\d|3[01])\\..*").matches(it) })
        assertTrue(addresses.distinct() == addresses)
    }
}
