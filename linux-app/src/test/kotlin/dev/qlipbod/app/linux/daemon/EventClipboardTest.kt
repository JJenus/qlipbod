package dev.qlipbod.app.linux.daemon

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.clipboard.ClipboardWatch
import dev.qlipbod.sync.daemon.DaemonRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Native notifications should replace periodic clipboard subprocesses (plan §8). */
class EventClipboardTest {
    @Test
    fun `runtime subscribes to clipboard changes and closes its subscription`() {
        var notify: (() -> Unit)? = null
        var stopped = false
        val clipboard = object : ClipboardAdapter {
            var value = "boot"
            override fun read() = value
            override fun write(text: String) { value = text }
            override fun watch(onChange: () -> Unit): ClipboardWatch {
                notify = onChange
                return object : ClipboardWatch {
                    override val active get() = !stopped
                    override fun close() { stopped = true }
                }
            }
        }
        val daemon = newTestDaemon("alpha", clipboard, trustFor("alpha"))
        DaemonRuntime(daemon, FakeDiscovery(), port = 0).use { runtime ->
            runtime.start()
            await { notify != null }
            clipboard.value = "event driven"
            notify!!()
            await { daemon.broadcastLog.size == 1 }
            assertEquals("event driven", daemon.broadcastLog.single().payload)
        }
        assertTrue(stopped)
    }
}
