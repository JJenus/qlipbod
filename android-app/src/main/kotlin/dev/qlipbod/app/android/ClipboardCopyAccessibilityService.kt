package dev.qlipbod.app.android

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Listens for real copy events (plan §8/§13/§14). The OS clipboard listener fires even while
 * another app is foreground; Android 10+ blocks the subsequent read from this service, so the
 * service launches [ClipboardProbeActivity] to read with focus and hand the text to the daemon.
 * Explicit copy buttons are a fallback for apps whose clipboard listener is silent.
 *
 * Only explicit copy affordances are listened to: text-selection/window-content events fire
 * constantly on OEM skins and caused repeated focus probes. This service never reads, logs, or
 * forwards screen text and never probes while the screen is off or for its own clipboard writes.
 */
class ClipboardCopyAccessibilityService : AccessibilityService() {
    private var clipboard: ClipboardManager? = null
    private var lastProbeAt = 0L
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        val suppressed = ClipboardEchoGuard.isSuppressed()
        Log.d(TAG, "clipboard change suppressed=$suppressed")
        if (!suppressed) probe("clipboard change")
    }

    override fun onServiceConnected() {
        clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.addPrimaryClipChangedListener(clipboardListener)
        Log.d(TAG, "connected; clipboard listener=${clipboard != null}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() == packageName) return
        val interactive = isInteractive()
        val copyUi = interactive && ClipboardProbeActivity.isCopyUiEvent(event)
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED) {
            val descLen = event.contentDescription?.length ?: 0
            val textLen = event.text?.joinToString("")?.length ?: 0
            Log.d(TAG, "click pkg=${event.packageName} type=${event.eventType} interactive=$interactive copyUi=$copyUi descLen=$descLen textLen=$textLen")
        }
        if (copyUi) probe("copy ui")
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        clipboard?.removePrimaryClipChangedListener(clipboardListener)
        clipboard = null
        super.onDestroy()
    }

    private fun isInteractive(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) power.isInteractive else @Suppress("DEPRECATION") power.isScreenOn
    }

    private fun probe(source: String) {
        if (ForegroundTracker.appVisible || ClipboardProbeActivity.isRunning) {
            Log.d(TAG, "probe suppressed source=$source appVisible=${ForegroundTracker.appVisible} running=${ClipboardProbeActivity.isRunning}")
            return
        }
        if (!isInteractive()) return
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastProbeAt < PROBE_DEBOUNCE_MS) {
                Log.d(TAG, "probe debounced source=$source")
                return
            }
            lastProbeAt = now
        }
        Log.d(TAG, "copy event from $source; launching probe")
        ClipboardProbeActivity.start(source, this)
    }

    companion object {
        private const val TAG = "QlipbodA11y"
        private const val PROBE_DEBOUNCE_MS = 1_500L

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
