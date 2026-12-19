package dev.qlipbod.app.android

import java.util.concurrent.atomic.AtomicLong

/**
 * Marks clipboard writes made by the sync engine so the accessibility listener does not launch
 * a focus probe for an echo of a clip we just applied (plan §8/§9). Short-lived and process-local;
 * ordering/echo suppression still belongs to the shared engine, this only prevents UI flashes.
 */
object ClipboardEchoGuard {
    private val suppressedUntil = AtomicLong(0L)

    fun suppressFor(ms: Long = ECHO_WINDOW_MS) {
        suppressedUntil.set(System.currentTimeMillis() + ms)
    }

    fun isSuppressed(): Boolean = System.currentTimeMillis() < suppressedUntil.get()

    private const val ECHO_WINDOW_MS = 1_200L
}
