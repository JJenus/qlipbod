package dev.qlipbod.sync.engine

import java.util.concurrent.atomic.AtomicLong
import java.io.File
import dev.qlipbod.sync.storage.SecureFiles

/**
 * Lamport time (plan §7). The optional high-water file is committed before a sequence
 * is returned, so even a crash before broadcast cannot cause sequence reuse.
 */
class SystemMonotonicClock private constructor(
    private val nextValue: AtomicLong,
    private val file: File?,
) : MonotonicClock {
    constructor(nextValue: AtomicLong = AtomicLong(1L)) : this(nextValue, null)

    constructor(file: File) : this(AtomicLong(load(file) + 1), file)

    @Synchronized
    override fun next(): Long {
        val value = nextValue.get()
        check(value in 1 until Long.MAX_VALUE) { "logical clock exhausted" }
        file?.let { SecureFiles.write(it, value.toString()) }
        nextValue.set(value + 1)
        return value
    }

    @Synchronized
    override fun observe(sequence: Long) {
        require(sequence in 1 until Long.MAX_VALUE) { "invalid logical sequence" }
        if (sequence < nextValue.get()) return
        file?.let { SecureFiles.write(it, sequence.toString()) }
        nextValue.set(sequence + 1)
    }

    companion object {
        private fun load(file: File): Long {
            if (!file.exists()) return 0
            val value = file.readText().trim().toLongOrNull()
            check(value != null && value in 0 until Long.MAX_VALUE) { "corrupt logical clock: ${file.name}" }
            return value
        }
    }
}
