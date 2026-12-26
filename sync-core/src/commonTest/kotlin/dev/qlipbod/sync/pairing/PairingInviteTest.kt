package dev.qlipbod.sync.pairing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PairingInviteTest {
    private val fp = "ab".repeat(32)

    private fun invite(
        addresses: List<String> = listOf("192.168.1.20", "10.0.0.5"),
        secret: String = "K7Q2M9XPD4RTW3HZ6VNB",
        label: String? = "Keres's laptop",
    ) = PairingInvite(
        deviceId = "dev-1_a",
        fingerprintHex = fp,
        addresses = addresses,
        syncPort = 4343,
        pairingPort = 4344,
        secret = secret,
        expiresAtEpochSeconds = 1_800_000_000L,
        label = label,
    )

    @Test
    fun `a link survives a build and parse round trip including an escaped label`() {
        val original = invite()
        assertEquals(original, PairingInvite.parse(original.toUri()))
    }

    @Test
    fun `the link starts with the qlipbod pair prefix and carries the secret only in k`() {
        val uri = invite().toUri()
        assertTrue(uri.startsWith("qlipbod://pair?v=1&"))
        assertEquals(1, Regex("K7Q2M9XPD4RTW3HZ6VNB").findAll(uri).count())
    }

    @Test
    fun `toString never reveals the secret`() {
        val text = invite().toString()
        assertFalse(text.contains("K7Q2M9XPD4RTW3HZ6VNB"))
        assertTrue(text.contains("<redacted>"))
    }

    @Test
    fun `surrounding whitespace from a copied link is ignored`() {
        val original = invite()
        assertEquals(original, PairingInvite.parse("  ${original.toUri()}\n"))
    }

    @Test
    fun `unknown extra keys are ignored for forward compatibility`() {
        assertEquals(invite(), PairingInvite.parse(invite().toUri() + "&future=1"))
    }

    @Test
    fun `expiry is inclusive of the deadline second`() {
        val invite = invite()
        assertFalse(invite.isExpired(1_799_999_999L))
        assertTrue(invite.isExpired(1_800_000_000L))
    }

    @Test
    fun `a wrong scheme or a wrong host is rejected`() {
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse("https://pair?v=1") }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri().replace("pair?", "other?")) }
    }

    @Test
    fun `an unsupported version is rejected`() {
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri().replace("v=1", "v=2")) }
    }

    @Test
    fun `a missing required key is rejected naming the key`() {
        val withoutSecret = invite().toUri().replace(Regex("&k=[^&]*"), "")
        val error = assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(withoutSecret) }
        assertTrue(error.message!!.contains("'k'"))
    }

    @Test
    fun `a duplicated key is rejected so a second secret cannot be smuggled in`() {
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri() + "&k=AAAAAAAAAA") }
    }

    @Test
    fun `bad fingerprints, addresses, ports and numbers are rejected`() {
        val uri = invite().toUri()
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace(fp, "xyz")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace("192.168.1.20", "999.1.1.1")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace("192.168.1.20", "example.com")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace("sp=4343", "sp=0")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace("pp=4344", "pp=70000")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(uri.replace("x=1800000000", "x=soon")) }
    }

    @Test
    fun `a short or non alphanumeric secret is rejected`() {
        assertFailsWith<IllegalArgumentException> { invite(secret = "12345") }
        assertFailsWith<IllegalArgumentException> { invite(secret = "abc def ghi") }
        assertFailsWith<IllegalArgumentException> { invite(secret = "a".repeat(65)) }
    }

    @Test
    fun `address count is bounded`() {
        assertFailsWith<IllegalArgumentException> { invite(addresses = emptyList()) }
        assertFailsWith<IllegalArgumentException> { invite(addresses = List(9) { "10.0.0.$it" }) }
    }

    @Test
    fun `oversized links and broken escapes are rejected without crashing`() {
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri() + "&pad=" + "a".repeat(1100)) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri().replace("Keres", "%G1")) }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse(invite().toUri() + "%") }
    }

    @Test
    fun `a label with spaces unicode and reserved characters round trips`() {
        val tricky = invite(label = "Café & Co = ü")
        assertEquals(tricky, PairingInvite.parse(tricky.toUri()))
    }

    @Test
    fun `clock skew tolerance keeps a fresh link valid on a phone whose clock is a few minutes off`() {
        val invite = invite()
        assertTrue(invite.isExpired(1_800_000_100L))
        assertFalse(invite.isExpired(1_800_000_100L, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS))
        assertTrue(invite.isExpired(1_800_000_000L + PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS, PairingInvite.CLOCK_SKEW_TOLERANCE_SECONDS))
    }

    @Test
    fun `a link cannot point the device at itself, a multicast range, or a metadata endpoint`() {
        val uri = invite().toUri()
        listOf("127.0.0.1", "0.0.0.0", "224.0.0.251", "255.255.255.255", "169.254.169.254").forEach { bad ->
            assertFailsWith<InvalidPairingInviteException>(bad) { PairingInvite.parse(uri.replace("192.168.1.20", bad)) }
        }
        PairingInvite.parse(uri.replace("192.168.1.20", "10.0.2.2")) // emulator host alias is a normal private address
        PairingInvite.parse(uri.replace("192.168.1.20", "203.0.113.9")) // public addresses on a LAN stay allowed
        PairingInvite.parse(uri.replace("192.168.1.20", "127.0.0.1"), allowLoopback = true)
    }

    @Test
    fun `a join page URL carries the same invite in its fragment and parses back to it`() {
        val original = invite()
        val url = original.toJoinUrl("192.168.1.20", 4345)
        assertTrue(url.startsWith("http://192.168.1.20:4345/join#v=1&"))
        assertEquals(original, PairingInvite.parse(url))
        assertEquals(original, PairingInvite.parse(url.replace("http://", "https://")))
    }

    @Test
    fun `a URL that is not a join link, or has no invite, is rejected`() {
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse("http://192.168.1.20:4345/other#v=1") }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse("http://192.168.1.20:4345/join") }
        assertFailsWith<InvalidPairingInviteException> { PairingInvite.parse("http://192.168.1.20:4345/join#v=1&id=x") }
    }
}
