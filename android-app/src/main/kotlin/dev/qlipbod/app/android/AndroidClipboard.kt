package dev.qlipbod.app.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.qlipbod.sync.clipboard.ClipboardAdapter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Android clipboard adapter. Reads are best-effort: Android 10+ blocks background reads,
 * so automatic polling is unreliable outside the foreground. The measurable MVP path is
 * explicit send via [dev.qlipbod.sync.daemon.SyncDaemon.publishManualClip].
 */
class AndroidClipboard(context: Context) : ClipboardAdapter {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private fun manager(): ClipboardManager? =
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    override fun read(): String? = runOnMain {
        runCatching {
            val clip = manager()?.primaryClip ?: return@runCatching null
            if (clip.itemCount <= 0) return@runCatching null
            clip.getItemAt(0).coerceToText(appContext)?.toString()
        }.getOrNull()
    }

    override fun write(text: String) {
        runOnMain {
            runCatching {
                manager()?.setPrimaryClip(ClipData.newPlainText("qlipbod", text))
            }.getOrThrow()
        }
    }

    private fun <T> runOnMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ref = AtomicReference<T?>()
        val err = AtomicReference<Throwable?>()
        val latch = CountDownLatch(1)
        val posted = main.post {
            try {
                ref.set(block())
            } catch (t: Throwable) {
                err.set(t)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return block()
        if (!latch.await(2, TimeUnit.SECONDS)) error("clipboard main-thread timeout")
        err.get()?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return ref.get() as T
    }
}
