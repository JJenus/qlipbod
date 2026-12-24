package dev.qlipbod.app.linux.web

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class BrowserTlsTest {
    @Test
    fun `browser TLS creates a named server certificate but never persists a CA private key`() {
        val dir = createTempDirectory("qlipbod-browser-tls").toFile()
        try {
            BrowserTls.initialize(dir, listOf("192.168.1.20", "qlipbod.local"))
            val material = BrowserTls.load(dir)
            assertTrue("192.168.1.20" in material.hosts)
            assertTrue("localhost" in material.hosts)
            assertTrue("qlipbod.local" in material.hosts)
            assertEquals(-1, material.certificate.basicConstraints)
            material.certificate.verify(material.authority.publicKey)
            assertEquals(0, material.authority.basicConstraints)
            assertEquals(setOf("browser-ca.crt", "browser-tls.p12", "browser-tls.password"), dir.list()!!.toSet())
            assertFails { BrowserTls.initialize(dir, listOf("192.168.1.20")) }
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `invalid certificate hosts are rejected before creating files`() {
        val dir = createTempDirectory("qlipbod-browser-tls").toFile()
        try {
            listOf("https://evil.example", "host/path", "bad\nname", "*.local").forEach { host ->
                assertFails { BrowserTls.initialize(dir, listOf(host)) }
            }
            assertTrue(dir.list()!!.isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
