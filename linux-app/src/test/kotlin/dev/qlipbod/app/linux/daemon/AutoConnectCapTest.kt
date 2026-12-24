package dev.qlipbod.app.linux.daemon

import dev.qlipbod.sync.daemon.AutoConnect
import dev.qlipbod.sync.daemon.DaemonRuntime
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertTrue

class AutoConnectCapTest {
    @Test
    fun `a remembered address that never answers is given up after its failure cap and can be re-armed`() {
        val id = wireIdentity("cap-a")
        val daemon = newWireDaemon(id, FakeClipboard(), wireTrust())
        val dead = ServerSocket(0).use { DaemonRuntime.HostPort("127.0.0.1", it.localPort) } // nothing listens here now
        val gaveUp = AtomicInteger(0)
        val failures = AtomicInteger(0)
        AutoConnect(daemon, FakeDiscovery()).use { auto ->
            auto.connectManual(dead, { failures.incrementAndGet() }, maxFailures = 2) { gaveUp.incrementAndGet() }
            await(10_000) { gaveUp.get() == 1 }
            assertTrue(failures.get() == 2, "exactly the capped number of failures, got ${failures.get()}")
            Thread.sleep(1_500)
            assertTrue(failures.get() == 2 && gaveUp.get() == 1, "no further attempts after giving up")

            auto.connectManual(dead, { failures.incrementAndGet() }, maxFailures = 2) { gaveUp.incrementAndGet() }
            await(10_000) { gaveUp.get() == 2 }
        }
        daemon.close()
    }
}
