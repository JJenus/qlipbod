package dev.qlipbod.app.linux.discovery

import dev.qlipbod.app.linux.daemon.*
import dev.qlipbod.sync.daemon.AutoConnect
import dev.qlipbod.sync.discovery.DiscoveredDevice
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals

/** A closed session must recover without requiring another mDNS announcement (plan §5). */
class ReconnectTest {
    @Test
    fun `a disconnected discovered peer is redialed without another discovery event`() {
        val a = wireIdentity("alpha")
        val b = wireIdentity("beta")
        val laptop = newWireDaemon(a, FakeClipboard(), wireTrust(a, b))
        val phone = newWireDaemon(b, FakeClipboard(), wireTrust(a, b))
        val discovery = FakeDiscovery()
        val connections = AtomicInteger()
        ServerSocket(0).use { server ->
            val accept = thread(name = "test-reconnect-accept", isDaemon = true) {
                runCatching {
                    phone.acceptOn(server).close()
                    connections.incrementAndGet()
                    phone.acceptOn(server)
                    connections.incrementAndGet()
                }
            }
            try {
                AutoConnect(laptop, discovery).use { auto ->
                    auto.start()
                    discovery.find(DiscoveredDevice("phone", "127.0.0.1", server.localPort, b.fingerprint.hex))
                    await(10_000) { connections.get() == 2 }
                    await { laptop.isConnected(b.fingerprint) }
                    assertTrue(laptop.isConnected(b.fingerprint))
                    assertEquals(2, connections.get())
                }
            } finally {
                server.close()
                laptop.close()
                phone.close()
                accept.join(2_000)
            }
        }
    }
}
