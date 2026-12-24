package dev.qlipbod.sync.transport

import dev.qlipbod.sync.protocol.FrameCodec
import dev.qlipbod.sync.protocol.FrameDecoder
import dev.qlipbod.sync.protocol.SyncEvent
import java.io.BufferedInputStream
import java.io.OutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ArrayBlockingQueue

/**
 * Blocking TCP channel with length-prefixed framing. One daemon reader thread per
 * connection. Bounded queues isolate slow peers from the engine; a write deadline closes
 * stalled sockets. Production attaches only sockets authenticated by pinned TLS (§6/§9).
 */
class TcpMessageChannel private constructor(
    private val socket: Socket,
    private val receiver: (SyncEvent) -> Unit,
    private val input: InputStream = BufferedInputStream(socket.getInputStream(), 8192),
) : AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val outbound = ArrayBlockingQueue<ByteArray>(16)
    private val output: OutputStream = socket.getOutputStream()
    val isOpen: Boolean get() = !closed.get()

    @Volatile private var lastReadNanos = System.nanoTime()

    /** Milliseconds since any bytes last arrived from the peer. */
    fun idleMillis(): Long = (System.nanoTime() - lastReadNanos) / 1_000_000

    private val writer = Thread({ writeLoop() }, "qlipbod-sync-writer").apply { isDaemon = true }

    init {
        writer.start()
        Thread({ readLoop() }, "qlipbod-sync-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop() {
        try {
            val decoder = FrameDecoder()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                lastReadNanos = System.nanoTime()
                decoder.push(buffer.copyOf(n)).forEach(receiver)
            }
            decoder.finish().forEach(receiver)
        } catch (_: Exception) {
            // Connection reset or malformed frame kills this channel only; the daemon
            // layer decides whether to reconnect. Framing defects are already rejected.
        } finally {
            closeInternal()
        }
    }

    fun send(event: SyncEvent) {
        check(!closed.get()) { "channel is closed" }
        val frame = FrameCodec.encodeFrame(event)
        if (!outbound.offer(frame)) {
            closeInternal()
            error("peer outbound queue is full")
        }
    }

    private fun writeLoop() {
        try {
            while (!closed.get()) {
                val frame = outbound.take()
                val deadline = SocketDeadlines.closeAfter(socket, 5_000)
                try {
                    output.write(frame)
                    output.flush()
                } finally {
                    deadline.cancel(false)
                }
            }
        } catch (_: Exception) {
            // A disconnected or slow peer is isolated; discovery will reconnect it.
        } finally {
            closeInternal()
        }
    }

    override fun close() = closeInternal()

    private fun closeInternal() {
        if (closed.compareAndSet(false, true)) {
            runCatching { socket.close() }
            writer.interrupt()
            outbound.clear()
        }
    }

    companion object {
        /** Blocks until a peer connects (run on a dedicated thread). */
        fun accept(serverSocket: ServerSocket, receiver: (SyncEvent) -> Unit): TcpMessageChannel =
            TcpMessageChannel(serverSocket.accept(), receiver)

        fun connect(host: String, port: Int, receiver: (SyncEvent) -> Unit = {}): TcpMessageChannel =
            TcpMessageChannel(Socket(host, port), receiver)

        /** Wrap an already-connected socket — used after a successful handshake. */
        fun attach(socket: Socket, receiver: (SyncEvent) -> Unit): TcpMessageChannel =
            TcpMessageChannel(socket, receiver)

        internal fun attach(socket: Socket, input: InputStream, receiver: (SyncEvent) -> Unit): TcpMessageChannel =
            TcpMessageChannel(socket, receiver, input)
    }
}
