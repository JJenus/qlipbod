package dev.qlipbod.sync.clipboard

/**
 * The platform clipboard plane (plan §8). Linux implements this with `xclip` over the
 * X11 CLIPBOARD buffer; Android will provide its own adapter behind the same interface.
 */
interface ClipboardAdapter {
    /** Current clipboard text, or null when empty or unavailable. Must not throw. */
    fun read(): String?

    /** Replace the clipboard with [text]. May throw when the platform refuses. */
    fun write(text: String)

    /**
     * True when the platform marks the current clip sensitive (Android's `EXTRA_IS_SENSITIVE`, set by password
     * managers and OTP fields). Sensitive clips never leave the device (§9/§10.4). Platforms that cannot tell
     * return false. Must not throw.
     */
    fun isSensitive(): Boolean = false

    /** Native change notifications when available; null requests the polling fallback (§8). */
    fun watch(onChange: () -> Unit): ClipboardWatch? = null
}

/** A failed native subscription reports inactive so the host can resume polling (§8). */
interface ClipboardWatch : AutoCloseable {
    val active: Boolean
}
