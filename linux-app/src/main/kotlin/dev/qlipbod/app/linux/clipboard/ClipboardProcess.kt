package dev.qlipbod.app.linux.clipboard

import dev.qlipbod.sync.protocol.FrameCodec
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Bound subprocess I/O as well as process exit; a blocked stdout read must not defeat §9 limits. */
internal object ClipboardProcess {
    private val io = Executors.newCachedThreadPool { task ->
        Thread(task, "qlipbod-clipboard-io").apply { isDaemon = true }
    }

    fun run(command: List<String>, input: String? = null, timeoutMs: Long = 5_000): String? {
        val builder = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
        if (input != null) builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
        val process = builder.start()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val output = if (input == null) io.submit<String> {
            process.inputStream.use { stream ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    check(bytes.size() + count <= FrameCodec.DEFAULT_MAX_FRAME_BYTES) { "clipboard exceeds size cap" }
                    bytes.write(buffer, 0, count)
                }
                bytes.toString(Charsets.UTF_8)
            }
        } else io.submit<String> {
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(input) }
            ""
        }
        try {
            val result = output.get(timeoutMs, TimeUnit.MILLISECONDS)
            val remaining = maxOf(1L, deadline - System.nanoTime())
            check(process.waitFor(remaining, TimeUnit.NANOSECONDS)) { "clipboard command timed out" }
            check(process.exitValue() == 0) { "clipboard command failed" }
            return result.takeIf { it.isNotEmpty() }
        } finally {
            output.cancel(true)
            if (process.isAlive) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
            process.inputStream.close()
            process.outputStream.close()
            process.errorStream.close()
        }
    }
}
