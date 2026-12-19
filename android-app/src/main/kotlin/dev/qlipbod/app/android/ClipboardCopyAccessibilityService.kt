package dev.qlipbod.app.android

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Listens for real copy events (plan §8/§13/§14). The OS clipboard listener fires even while
 * another app is foreground; Android 10+ blocks the subsequent read from this service, so the
 * service launches [ClipboardProbeActivity] to read with focus and hand the text to the daemon.
 * Accessibility UI copy events are a fallback for apps whose clipboard listener is silent.
 *
 * This service never reads, logs, or forwards screen text: it only observes event types and
 * labels to decide whether a probe is warranted.
 */
class ClipboardCopyAccessibilityService : AccessibilityService() {
    private var clipboard: ClipboardManager? = null
    private var lastProbeAt = 0L
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        probe("clipboard change")
    }

    override fun onServiceConnected() {
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.addPrimaryClipChangedListener(clipboardListener)
        Log.d(TAG, "connected; clipboard listener=${clipboard != null}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() == packageName) return
        if (ClipboardProbeActivity.isCopyUiEvent(event)) probe("copy ui")
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        clipboard?.removePrimaryClipChangedListener(clipboardListener)
        clipboard = null
        super.onDestroy()
    }

    private fun probe(source: String) {
        if (ForegroundTracker.appVisible) return // in-app copies are read by the daemon's own watch
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastProbeAt < PROBE_DEBOUNCE_MS) return
            lastProbeAt = now
        }
        Log.d(TAG, "copy event from $source; launching probe")
        ClipboardProbeActivity.start(source, this)
    }

    companion object {
        private const val TAG = "QlipbodA11y"
        private const val PROBE_DEBOUNCE_MS = 350L

        fun isEnabled(context: Context): Boolean {
            val enabled = runCatching {
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(false)
            val services = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrDefault(null) ?: return false
            return enabled && services.split(':').any { component ->
                component.contains(context.packageName) && component.contains(ClipboardCopyAccessibilityService::class.java.simpleName)
            }
        }

        fun settingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
