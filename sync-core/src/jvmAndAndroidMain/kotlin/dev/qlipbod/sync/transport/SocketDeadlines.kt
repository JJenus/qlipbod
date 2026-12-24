package dev.qlipbod.sync.transport

import java.net.Socket
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A total deadline also stops peers that drip bytes just below the per-read timeout (§6/§9). */
internal object SocketDeadlines {
    private val timer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "qlipbod-socket-deadlines").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    fun closeAfter(socket: Socket, timeoutMs: Long) = timer.schedule({
        runCatching { socket.close() }
    }, timeoutMs, TimeUnit.MILLISECONDS)
}
