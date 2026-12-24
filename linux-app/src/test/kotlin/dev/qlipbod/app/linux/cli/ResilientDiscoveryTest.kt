package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.daemon.await
import dev.qlipbod.app.linux.daemon.wireIdentity
import dev.qlipbod.sync.discovery.DiscoveredDevice
import dev.qlipbod.sync.discovery.DiscoveryListener
import dev.qlipbod.sync.discovery.DiscoveryService
import dev.qlipbod.sync.identity.LocalIdentity
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResilientDiscoveryTest {
    private class Recorder(val address: String?, val events: MutableList<String>) : DiscoveryService {
        var listener: DiscoveryListener? = null
        override fun advertise(identity: LocalIdentity, port: Int) { events += "advertise:$address:$port" }
        override fun browse(listener: DiscoveryListener) { this.listener = listener; events += "browse:$address" }
        override fun close() { events += "close:$address" }
    }

    @Test
    fun `advertise and browse reach the discovery created for the current address exactly once`() {
        val events = CopyOnWriteArrayList<String>()
        val discovery = ResilientDiscovery({ listOf("10.0.0.5") }, { a -> events += "create:$a"; Recorder(a, events) }, pollMillis = 40)
        discovery.advertise(wireIdentity("mdns-a"), 4343)
        discovery.browse(object : DiscoveryListener {
            override fun onDeviceFound(device: DiscoveredDevice) = Unit
            override fun onDeviceLost(device: DiscoveredDevice) = Unit
        })
        Thread.sleep(300) // several polls must change nothing
        assertEquals(listOf("create:10.0.0.5", "advertise:10.0.0.5:4343", "browse:10.0.0.5"), events.toList())
        discovery.close()
        assertTrue(events.contains("close:10.0.0.5"))
    }

    @Test
    fun `a network change closes the old discovery and starts a new one with the same advert and browse`() {
        val events = CopyOnWriteArrayList<String>()
        val addresses = AtomicReference(listOf("10.0.0.5"))
        val discovery = ResilientDiscovery({ addresses.get() }, { a -> events += "create:$a"; Recorder(a, events) }, pollMillis = 40)
        discovery.advertise(wireIdentity("mdns-b"), 4343)
        discovery.browse(object : DiscoveryListener {
            override fun onDeviceFound(device: DiscoveredDevice) = Unit
            override fun onDeviceLost(device: DiscoveredDevice) = Unit
        })
        addresses.set(listOf("192.168.1.9")) // the laptop joined another network
        await(5_000) { events.contains("browse:192.168.1.9") }
        assertTrue(events.contains("close:10.0.0.5"))
        assertTrue(events.contains("advertise:192.168.1.9:4343"))
        discovery.close()
    }

    @Test
    fun `several network cards each get a discovery, capped, and a failed creation is retried`() {
        val events = CopyOnWriteArrayList<String>()
        val failures = AtomicInteger(2)
        val discovery = ResilientDiscovery(
            addresses = { listOf("10.0.0.5", "192.168.1.9", "172.20.0.2", "10.9.9.9") },
            create = { a -> if (failures.getAndDecrement() > 0) error("no multicast yet") else { events += "create:$a"; Recorder(a, events) } },
            pollMillis = 40,
        )
        discovery.advertise(wireIdentity("mdns-c"), 4343)
        await(5_000) { events.count { it.startsWith("create:") } == 3 }
        Thread.sleep(200)
        assertEquals(3, events.count { it.startsWith("create:") }, "capped at three interfaces")
        assertEquals(3, events.count { it.startsWith("advertise:") })
        discovery.close()
    }
}
