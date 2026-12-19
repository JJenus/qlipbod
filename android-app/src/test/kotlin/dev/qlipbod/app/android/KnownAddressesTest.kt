package dev.qlipbod.app.android

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KnownAddressesTest {
    private val fpA = "a".repeat(64)
    private val fpB = "b".repeat(64)

    private fun store(): Pair<KnownAddresses, File> {
        val file = File(createTempDirectory("qlipbod-known").toFile(), "known-addresses")
        return KnownAddresses(file) to file
    }

    @Test
    fun `remembered addresses survive a reload`() {
        val (known, file) = store()
        known.remember(fpA, "192.168.1.20", 4343)
        known.remember(fpB, "10.0.0.5", 4400)
        assertEquals(
            listOf(KnownAddresses.Entry(fpA, "192.168.1.20", 4343), KnownAddresses.Entry(fpB, "10.0.0.5", 4400)),
            KnownAddresses(file).all(),
        )
    }

    @Test
    fun `remembering the same device again replaces its old address`() {
        val (known, _) = store()
        known.remember(fpA, "192.168.1.20", 4343)
        known.remember(fpA, "192.168.1.77", 4343)
        assertEquals(listOf(KnownAddresses.Entry(fpA, "192.168.1.77", 4343)), known.all())
    }

    @Test
    fun `forget removes only that device`() {
        val (known, _) = store()
        known.remember(fpA, "192.168.1.20", 4343)
        known.remember(fpB, "10.0.0.5", 4400)
        known.forget(fpA)
        assertEquals(listOf(KnownAddresses.Entry(fpB, "10.0.0.5", 4400)), known.all())
    }

    @Test
    fun `malformed lines are skipped and a missing file is empty`() {
        val (known, file) = store()
        assertTrue(known.all().isEmpty())
        file.writeText("garbage\n$fpA=host-without-port\n$fpA=192.168.1.20:99999\n$fpB=10.0.0.5:4400\n")
        assertEquals(listOf(KnownAddresses.Entry(fpB, "10.0.0.5", 4400)), KnownAddresses(file).all())
    }

    @Test
    fun `the store is bounded`() {
        val (known, _) = store()
        repeat(40) { i -> known.remember(i.toString().padStart(64, '0'), "10.0.0.$i", 4343) }
        assertEquals(32, known.all().size)
        assertEquals("10.0.0.39", known.all().last().host)
    }
}
