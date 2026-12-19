package dev.qlipbod.app.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Brief, invisible focus probe (plan §8/§13/§14). Android 10+ denies clipboard reads to an
 * unfocused app, so [ClipboardCopyAccessibilityService] starts this activity on a real copy
 * event; while it is focused we read once, hand the value to the daemon, and finish.
 * No UI and no send action: the copy itself is the only trigger.
 */
class ClipboardProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.postDelayed({
            val text = AndroidClipboard.readNow(this)
            Log.d(TAG, "probe source=${intent.getStringExtra(EXTRA_SOURCE) ?: "?"} text=${text?.length ?: 0}")
            QlipbodRuntime.acceptObservedClipboard(text)
            finish()
        }, PROBE_DELAY_MS)
    }

    companion object {
        private const val TAG = "QlipbodProbe"
        private const val EXTRA_SOURCE = "source"
        private const val PROBE_DELAY_MS = 60L

        fun start(source: String, context: android.content.Context) {
            val intent = Intent(context, ClipboardProbeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra(EXTRA_SOURCE, source)
            }
            runCatching { context.startActivity(intent) }
        }

        /** UI copy affordances are a fallback trigger; the primary source is the OS clipboard listener. */
        fun isCopyUiEvent(event: AccessibilityEvent): Boolean {
            if (event.packageName?.toString() == BuildConfigLocal.PACKAGE) return false
            return when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED,
                AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED -> {
                    val label = listOfNotNull(event.text.toString(), event.contentDescription?.toString())
                        .joinToString(" ").lowercase()
                    COPY_LABELS.any { label.contains(it) }
                }
                AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> event.text.isNotEmpty()
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                    event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0
                else -> false
            }
        }

        private val COPY_LABELS = listOf("copy", "copied", "copy link", "复制链接", "copiar")
    }
}

/** Avoids a BuildConfig import in the probe; the app id is fixed in Gradle. */
private object BuildConfigLocal {
    const val PACKAGE = "dev.qlipbod.app.android"
}
