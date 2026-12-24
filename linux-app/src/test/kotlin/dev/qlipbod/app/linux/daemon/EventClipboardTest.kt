package dev.qlipbod.app.linux.daemon

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.clipboard.ClipboardWatch
import dev.qlipbod.sync.daemon.DaemonRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Native notifications should replace periodic clipboard subprocesses (plan §8). */
class EventClipboardTest {
    @Test
    fun `runtime subscribes to clipboard changes and closes its subscription`() {
        val notify = AtomicReference<(() -> Unit)?>(null)
        val stopped = AtomicBoolean(false)
        val clipboard = object : ClipboardAdapter {
            @Volatile var value = "boot"
            override fun read() = value
            override fun write(text: String) { value = text }
            override fun watch(onChange: () -> Unit): ClipboardWatch {
                notify.set(onChange)
                return object : ClipboardWatch {
                    override val active get() = !stopped.get()
                    override fun close() { stopped.set(true) }
                }
            }
        }
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha"))
        DaemonRuntime(daemon, FakeDiscovery(), port = 0).use { runtime ->
            runtime.start()
            await { notify.get() != null }
            clipboard.value = "event driven"
            notify.get()!!()
            await { daemon.broadcastLog.size == 1 }
            assertEquals("event driven", daemon.broadcastLog.single().payload)
        }
        assertTrue(stopped.get())
    }
}
