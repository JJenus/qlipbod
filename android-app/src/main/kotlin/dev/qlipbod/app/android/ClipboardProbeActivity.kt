package dev.qlipbod.app.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Brief, invisible focus probe (plan §8/§13/§14). Android 10+ denies clipboard reads to an
 * unfocused app, so [ClipboardCopyAccessibilityService] starts this activity on a real copy
 * event; while it is focused we read once, hand the value to the daemon, and finish.
 * No UI and no send action: the copy itself is the only trigger.
 */
class ClipboardProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!running.compareAndSet(false, true)) {
            finish()
            return
        }
        window.decorView.postDelayed({
            try {
                val credentialGated = intent.getBooleanExtra(EXTRA_CREDENTIAL_GATED, false)
                val text = AndroidClipboard.readNow(this)
                val sensitive = AndroidClipboard.isSensitiveNow(this)
                Log.d(
                    TAG,
                    "probe source=${intent.getStringExtra(EXTRA_SOURCE) ?: "?"} text=${text?.length ?: 0} " +
                        "sensitive=$sensitive gated=$credentialGated",
                )
                val force = intent.getBooleanExtra(EXTRA_FORCE, false)
                when {
                    // An explicit "send now" (notification action, tile) re-sends even an unchanged clip, but a secret still needs the opt-in.
                    force && sensitive && !QlipbodRuntime.syncSensitive(this) -> QlipbodRuntime.noteSkippedSensitive()
                    force -> QlipbodRuntime.manualSync(text)
                    credentialGated && !sensitive -> {
                        Log.d(TAG, "probe skipped credential-gated non-sensitive clip")
                        QlipbodRuntime.noteSkippedCredentialCopy()
                    }
                    else -> QlipbodRuntime.acceptObservedClipboard(text, sensitive)
                }
            } finally {
                running.set(false)
                finish()
            }
        }, PROBE_DELAY_MS)
    }

    override fun onResume() {
        super.onResume()
        ForegroundTracker.resumedActivities++
    }

    override fun onPause() {
        ForegroundTracker.resumedActivities = (ForegroundTracker.resumedActivities - 1).coerceAtLeast(0)
        super.onPause()
    }

    override fun onDestroy() {
        running.set(false)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "QlipbodProbe"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_CREDENTIAL_GATED = "credentialGated"
        private const val EXTRA_FORCE = "force"
        private const val PROBE_DELAY_MS = 60L
        private val running = AtomicBoolean(false)

        fun start(source: String, credentialGated: Boolean, context: android.content.Context) {
            val intent = Intent(context, ClipboardProbeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_CREDENTIAL_GATED, credentialGated)
            }
            runCatching { context.startActivity(intent) }
                .onFailure { Log.w(TAG, "probe launch failed: ${it.javaClass.simpleName}") }
        }

        /** An intent that reads the clipboard under focus and sends it even if unchanged (notification action, tile). */
        fun sendNowIntent(context: android.content.Context, source: String): Intent =
            Intent(context, ClipboardProbeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_FORCE, true)
            }

        /** Only explicit copy affordances trigger the fallback probe; OEM content-change spam does not. */
        fun isCopyUiEvent(event: AccessibilityEvent): Boolean {
            if (event.packageName?.toString() == BuildConfigLocal.PACKAGE) return false
            return when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED,
                AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED -> {
                    val label = listOfNotNull(event.text.toString(), event.contentDescription?.toString())
                        .joinToString(" ").lowercase()
                    COPY_LABELS.any { label.contains(it) }
                }
                else -> false
            }
        }

        val isRunning: Boolean get() = running.get()

        private val COPY_LABELS = listOf("copy", "copied", "copy link", "复制链接", "copiar")
    }
}

/** Avoids a BuildConfig import in the probe; the app id is fixed in Gradle. */
private object BuildConfigLocal {
    const val PACKAGE = "dev.qlipbod.app.android"
}
