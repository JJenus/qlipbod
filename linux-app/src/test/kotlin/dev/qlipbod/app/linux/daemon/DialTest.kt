package dev.qlipbod.app.linux.daemon

import dev.qlipbod.sync.daemon.DaemonRuntime
import kotlin.test.Test
import kotlin.test.assertFailsWith

class DialTest {
    @Test
    fun `dial connects a paired device after the runtime is already running`() {
        val a = wireIdentity("dial-a")
        val b = wireIdentity("dial-b")
        val daemonA = newWireDaemon(a, FakeClipboard(), wireTrust(b))
        val daemonB = newWireDaemon(b, FakeClipboard(), wireTrust(a))
        DaemonRuntime(daemonA, FakeDiscovery(), port = 0).use { runtimeA ->
            DaemonRuntime(daemonB, FakeDiscovery(), port = 0).use { runtimeB ->
                runtimeA.start()
                runtimeB.start()
                runtimeB.dial(DaemonRuntime.HostPort("127.0.0.1", runtimeA.boundPort))
                await(10_000) { daemonB.isConnected(a.fingerprint) && daemonA.isConnected(b.fingerprint) }
            }
        }
    }

    @Test
    fun `dial before start is a programming error`() {
        val a = wireIdentity("dial-c")
        DaemonRuntime(newWireDaemon(a, FakeClipboard(), wireTrust()), FakeDiscovery(), port = 0).use { runtime ->
            assertFailsWith<IllegalStateException> { runtime.dial(DaemonRuntime.HostPort("127.0.0.1", 1)) }
        }
    }
}
