package dev.qlipbod.app.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.clipboard.ClipboardWatch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Android clipboard adapter behind the shared [ClipboardAdapter] contract (plan §8/§13).
 *
 * Android 10+ only lets a focused app read the clipboard, so two things are separate:
 * native change notifications (this adapter's [watch], used while the app has focus) and a
 * [ClipboardCopyAccessibilityService]-driven focus probe for copies made in other apps.
 * A probe hands its observed text to [observeOnce], so the daemon still decides what is a
 * new user copy and still suppresses the echo of its own writes (§9/§14).
 */
class AndroidClipboard(context: Context) : ClipboardAdapter {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val observedOnce = AtomicReference<Observed?>(null)

    /** Sensitivity captured while the probe owns focus, before the daemon polls off-thread. */
    @Volatile private var readSensitive: Boolean? = null

    private data class Observed(val text: String, val sensitive: Boolean)

    private fun manager(): ClipboardManager? =
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /** Preload a value read while this process briefly owned window focus. */
    fun observeOnce(text: String?, sensitive: Boolean = false) {
        if (!text.isNullOrEmpty()) observedOnce.set(Observed(text, sensitive))
    }

    override fun read(): String? {
        observedOnce.getAndSet(null)?.let { observed ->
            readSensitive = observed.sensitive
            return observed.text
        }
        readSensitive = null
        return runOnMain { readNow(appContext) }
    }

    /**
     * Password managers and OTP fields flag their clips with `android.content.extra.IS_SENSITIVE`
     * (`ClipDescription.EXTRA_IS_SENSITIVE`, Android 13+). Reading the description needs no window focus,
     * so this also works for clips observed by the accessibility probe. Older Android never sets the flag.
     */
    override fun isSensitive(): Boolean = readSensitive ?: isSensitiveNow(appContext)

    override fun write(text: String) {
        ClipboardEchoGuard.suppressFor()
        val clip = ClipData.newPlainText("qlipbod", text)
        try {
            // setPrimaryClip is a binder call and safe off the main thread. Doing it here means a busy UI thread cannot
            // delay or fail a sync (emulator runs on Android 14/15 lost a received clip to a 2 s main-thread timeout).
            val cm = manager() ?: error("clipboard manager unavailable")
            cm.setPrimaryClip(clip)
        } catch (direct: Throwable) {
            AppLog.w("clip:write-direct-failed", "${direct.javaClass.simpleName}: ${direct.message.orEmpty().take(120)}")
            try {
                runOnMain { (manager() ?: error("clipboard manager unavailable")).setPrimaryClip(clip) }
            } catch (error: Throwable) {
                // Never the text: only why the OS refused.
                AppLog.w("clip:write-failed", "${error.javaClass.simpleName}: ${error.message.orEmpty().take(160)}")
                throw error
            }
        }
    }

    /** Native copy events. Reads in the callback may be denied when unfocused; the
     * accessibility service's focus probe covers that case (§8). */
    override fun watch(onChange: () -> Unit): ClipboardWatch {
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            AppLog.i("clip:watch-fired") // fires in the background only if Android allows it; see scripts/adb bgclip
            onChange()
        }
        val registered = AtomicReference(false)
        main.post {
            runCatching {
                manager()?.addPrimaryClipChangedListener(listener)
                registered.set(true)
            }
        }
        return object : ClipboardWatch {
            @Volatile override var active: Boolean = true

            override fun close() {
                if (!active) return
                active = false
                main.post {
                    if (registered.get()) runCatching { manager()?.removePrimaryClipChangedListener(listener) }
                }
            }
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
        if (!latch.await(5, TimeUnit.SECONDS)) error("clipboard main-thread timeout")
        err.get()?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return ref.get() as T
    }

    companion object {
        private const val SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"

        /** Direct read from a focused window (activity/probe or a main-thread callback). */
        fun readNow(context: Context): String? = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0).coerceToText(context)?.toString()
        }.getOrNull()

        /** Must be called while this process is focused (the probe) so the description is readable. */
        fun isSensitiveNow(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.primaryClipDescription?.extras?.getBoolean(SENSITIVE_EXTRA, false) ?: false
        }.getOrDefault(false)
    }
}
