package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.QlipbodDefaults
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The pure argument grammar of the `qlipbod` CLI — every branch, no sockets. */
class CliParserTest {

    @Test
    fun `browser support is opt in and has explicit LAN certificate setup`() {
        assertNull(assertIs<CliCommand.Start>(parseCli(arrayOf("start"))).webPort)
        val start = assertIs<CliCommand.Start>(parseCli(arrayOf("start", "--web-port", "4848", "--web-bind", "0.0.0.0", "--web-host", "192.168.1.20")))
        assertEquals(4848, start.webPort)
        assertEquals("0.0.0.0", start.webBind)
        assertEquals("192.168.1.20", start.webHost)
        kotlin.test.assertFalse(parseCli(arrayOf("browser-init", "--host", "192.168.1.20")) is CliCommand.Error)
        assertIs<CliCommand.Error>(parseCli(arrayOf("start", "--web-bind", "0.0.0.0")))
    }

    @Test
    fun `operational commands and explicit pairing listener parse`() {
        listOf("status", "devices", "doctor", "pause", "resume").forEach { action ->
            kotlin.test.assertFalse(parseCli(arrayOf(action, "--data-dir", "/tmp/state")) is CliCommand.Error)
        }
        kotlin.test.assertFalse(parseCli(arrayOf("unpair", "ab".repeat(32))) is CliCommand.Error)
        kotlin.test.assertFalse(parseCli(arrayOf("pair", "--listen", "--pin", "2468")) is CliCommand.Error)
        kotlin.test.assertTrue(parseCli(arrayOf("unpair", "not-a-fingerprint")) is CliCommand.Error)
    }

    @Test
    fun `pair listen defaults to scan to pair and honours no-qr, pin and sync-port`() {
        val default = parseCli(arrayOf("pair", "--listen"))
        assertIs<CliCommand.PairListen>(default)
        kotlin.test.assertTrue(default.qr)
        kotlin.test.assertEquals(null, default.pin)
        val typed = parseCli(arrayOf("pair", "--listen", "--no-qr", "--sync-port", "5000"))
        assertIs<CliCommand.PairListen>(typed)
        kotlin.test.assertFalse(typed.qr)
        kotlin.test.assertEquals(5000, typed.syncPort)
        assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "192.168.1.20", "--no-qr")))
    }

    @Test
    fun `pair listen accepts repeated --address overrides and rejects them elsewhere`() {
        val command = parseCli(arrayOf("pair", "--listen", "--address", "10.0.2.2", "--address", "192.168.1.5"))
        assertIs<CliCommand.PairListen>(command)
        kotlin.test.assertEquals(listOf("10.0.2.2", "192.168.1.5"), command.addresses)
        assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "192.168.1.20", "--address", "10.0.2.2")))
    }

    @Test
    fun `no arguments is help`() {
        assertIs<CliCommand.Help>(parseCli(arrayOf()))
    }

    @Test
    fun `help flags are help`() {
        assertIs<CliCommand.Help>(parseCli(arrayOf("help")))
        assertIs<CliCommand.Help>(parseCli(arrayOf("--help")))
        assertIs<CliCommand.Help>(parseCli(arrayOf("-h")))
    }

    @Test
    fun `unknown command is an error`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("frobnicate")))
        assertEquals("unknown command 'frobnicate'", error.message)
    }

    @Test
    fun `start uses wire defaults`() {
        val start = assertIs<CliCommand.Start>(parseCli(arrayOf("start")))
        assertEquals(QlipbodDefaults.SYNC_PORT, start.syncPort)
        assertEquals(QlipbodDefaults.PAIRING_PORT, start.pairingPort)
        assertEquals(500L, start.pollIntervalMs)
        assertEquals(File(System.getProperty("user.home"), ".local/share/qlipbod"), start.dataDir)
        assertNull(start.connect)
    }

    @Test
    fun `start parses every option`() {
        val start = assertIs<CliCommand.Start>(
            parseCli(
                arrayOf(
                    "start", "--port", "5000", "--pairing-port", "5100", "--poll-ms", "200",
                    "--data-dir", "/tmp/qlipbod-state", "--connect", "192.168.1.20:5555",
                ),
            ),
        )
        assertEquals(5000, start.syncPort)
        assertEquals(5100, start.pairingPort)
        assertEquals(200L, start.pollIntervalMs)
        assertEquals(File("/tmp/qlipbod-state"), start.dataDir)
        assertEquals(HostAndPort("192.168.1.20", 5555), start.connect)
    }

    @Test
    fun `connect without a port defaults to the sync port`() {
        val start = assertIs<CliCommand.Start>(parseCli(arrayOf("start", "--connect", "192.168.1.20")))
        assertEquals(HostAndPort("192.168.1.20", QlipbodDefaults.SYNC_PORT), start.connect)
    }

    @Test
    fun `start rejects a non-numeric port`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("start", "--port", "not-a-port")))
        assertEquals("--port expects a port 1-65535, got 'not-a-port'", error.message)
    }

    @Test
    fun `start rejects an out-of-range port`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("start", "--port", "70000")))
        assertEquals("--port expects a port 1-65535, got '70000'", error.message)
    }

    @Test
    fun `start rejects an option missing its value`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("start", "--data-dir")))
        assertEquals("--data-dir needs a value", error.message)
    }

    @Test
    fun `start rejects an unknown option`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("start", "--bogus")))
        assertEquals("start: unknown option '--bogus'", error.message)
    }

    @Test
    fun `pair parses host pin and pairing port`() {
        val pair = assertIs<CliCommand.Pair>(
            parseCli(arrayOf("pair", "192.168.1.20", "--pin", "2468", "--pairing-port", "6000")),
        )
        assertEquals("192.168.1.20", pair.host)
        assertEquals("2468", pair.pin)
        assertEquals(6000, pair.pairingPort)
    }

    @Test
    fun `pair without a pin means prompt`() {
        val pair = assertIs<CliCommand.Pair>(parseCli(arrayOf("pair", "192.168.1.20")))
        assertEquals("192.168.1.20", pair.host)
        assertNull(pair.pin)
    }

    @Test
    fun `pair rejects a missing host`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "--pin", "2468")))
        assertEquals("pair expects a host address, e.g. 'pair 192.168.1.20'", error.message)
    }

    @Test
    fun `pair rejects an unknown option`() {
        val error = assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "192.168.1.20", "--bogus")))
        assertEquals("pair: unknown option '--bogus'", error.message)
    }

    @Test
    fun `settings parses a query, a change and rejects unknown settings or values`() {
        val query = parseCli(arrayOf("settings"))
        assertIs<CliCommand.Settings>(query)
        kotlin.test.assertEquals(null, query.setting)
        val change = parseCli(arrayOf("settings", "sync-sensitive", "on", "--data-dir", "/tmp/x"))
        assertIs<CliCommand.Settings>(change)
        kotlin.test.assertEquals("on", change.value)
        assertIs<CliCommand.Error>(parseCli(arrayOf("settings", "nope", "on")))
        assertIs<CliCommand.Error>(parseCli(arrayOf("settings", "sync-sensitive", "maybe")))
        assertIs<CliCommand.Error>(parseCli(arrayOf("settings", "--wat")))
    }

    @Test
    fun `join-port is validated and only valid for pair listen`() {
        val off = parseCli(arrayOf("pair", "--listen", "--join-port", "0"))
        assertIs<CliCommand.PairListen>(off)
        kotlin.test.assertEquals(0, off.joinPort)
        assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "--listen", "--join-port", "70000")))
        assertIs<CliCommand.Error>(parseCli(arrayOf("pair", "192.168.1.20", "--join-port", "4400")))
    }

    @Test
    fun `join takes one link and the test-only loopback switch`() {
        val ok = parseCli(arrayOf("join", "qlipbod://pair?v=1", "--allow-loopback", "--data-dir", "/tmp/x"))
        assertIs<CliCommand.Join>(ok)
        kotlin.test.assertTrue(ok.allowLoopback)
        kotlin.test.assertFalse((parseCli(arrayOf("join", "x")) as CliCommand.Join).allowLoopback)
        assertIs<CliCommand.Error>(parseCli(arrayOf("join")))
        assertIs<CliCommand.Error>(parseCli(arrayOf("join", "a", "b")))
    }
}
