package dev.qlipbod.app.android

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
 *
 * The probe briefly takes focus, which would cancel a password manager's system biometric prompt.
 * Copy probes therefore settle for a moment and wait out any credential prompt before launching;
 * clicks labelled as password copies are never probed during the auth flow.
 */
class ClipboardCopyAccessibilityService : AccessibilityService() {
    private var clipboard: ClipboardManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingProbe: Runnable? = null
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
        val pkg = event.packageName?.toString().orEmpty()
        val label = listOfNotNull(event.contentDescription?.toString(), event.text?.joinToString(" "))
            .joinToString(" ")
        val keyword = (label.contains("copy", ignoreCase = true) ||
            label.contains("clipboard", ignoreCase = true) || label.contains("copied", ignoreCase = true) ||
            label.contains("复制", ignoreCase = true) || label.contains("粘贴", ignoreCase = true))
        val type = event.eventType
        val interesting = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
            (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                (pkg == "com.android.systemui" || pkg.contains("samsung") || pkg.contains("honeyboard") || keyword))
        if (interesting) {
            val descLen = event.contentDescription?.length ?: 0
            val textLen = event.text?.joinToString("")?.length ?: 0
            val viewId = runCatching { event.source?.viewIdResourceName }.getOrNull() ?: "-"
            Log.d(TAG, "evt type=$type pkg=$pkg class=${event.className ?: "-"} interactive=$interactive copyUi=$copyUi keyword=$keyword descLen=$descLen textLen=$textLen viewId=$viewId")
        }
        if (copyUi) probe("copy ui", credentialHint = isCredentialLabel(label))
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        pendingProbe?.let { handler.removeCallbacks(it) }
        pendingProbe = null
        clipboard?.removePrimaryClipChangedListener(clipboardListener)
        clipboard = null
        super.onDestroy()
    }

    private fun isInteractive(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) power.isInteractive else @Suppress("DEPRECATION") power.isScreenOn
    }

    private fun probe(source: String, credentialHint: Boolean = false) {
        if (ForegroundTracker.appVisible || ClipboardProbeActivity.isRunning) {
            Log.d(TAG, "probe suppressed source=$source appVisible=${ForegroundTracker.appVisible} running=${ClipboardProbeActivity.isRunning}")
            return
        }
        if (!isInteractive()) return
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastProbeAt < PROBE_DEBOUNCE_MS) {
                Log.d(TAG, "probe debounced source=$source")
                return
            }
            lastProbeAt = now
        }
        Log.d(TAG, "copy event from $source; scheduling probe hint=$credentialHint")
        scheduleProbe(
            source = source,
            credentialHint = credentialHint,
            credentialGated = credentialHint,
            credentialSeen = false,
            quietSince = 0L,
            appearDeadline = if (credentialHint) now + CREDENTIAL_APPEAR_MS else now,
            dropAt = now + CREDENTIAL_MAX_WAIT_MS,
            delayMs = PROBE_SETTLE_MS,
        )
    }

    private fun scheduleProbe(
        source: String,
        credentialHint: Boolean,
        credentialGated: Boolean,
        credentialSeen: Boolean,
        quietSince: Long,
        appearDeadline: Long,
        dropAt: Long,
        delayMs: Long,
    ) {
        pendingProbe?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            attemptProbe(source, credentialHint, credentialGated, credentialSeen, quietSince, appearDeadline, dropAt)
        }
        pendingProbe = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun attemptProbe(
        source: String,
        credentialHint: Boolean,
        credentialGated: Boolean,
        credentialSeen: Boolean,
        quietSince: Long,
        appearDeadline: Long,
        dropAt: Long,
    ) {
        pendingProbe = null
        if (ForegroundTracker.appVisible || ClipboardProbeActivity.isRunning) {
            Log.d(TAG, "probe suppressed source=$source appVisible=${ForegroundTracker.appVisible} running=${ClipboardProbeActivity.isRunning}")
            return
        }
        if (!isInteractive()) return
        val now = SystemClock.elapsedRealtime()
        val credentialWindows = credentialWindows(treatSettingsAsCredential = credentialHint || credentialSeen)
        Log.d(
            TAG,
            "probe check source=$source hint=$credentialHint gated=$credentialGated seen=$credentialSeen " +
                "quiet=${if (quietSince == 0L) 0 else now - quietSince} credential=${credentialWindows.active} " +
                "windows=${credentialWindows.summary}",
        )
        if (credentialWindows.active) {
            if (now >= dropAt) {
                Log.d(TAG, "probe dropped: credential prompt stayed active source=$source")
                return
            }
            scheduleProbe(
                source, credentialHint, credentialGated = true, credentialSeen = true, quietSince = 0L,
                appearDeadline, dropAt, CREDENTIAL_POLL_MS,
            )
            return
        }
        if (credentialHint && !credentialSeen) {
            if (now < appearDeadline) {
                scheduleProbe(
                    source, credentialHint, credentialGated = true, credentialSeen = false, quietSince = 0L,
                    appearDeadline, dropAt, CREDENTIAL_POLL_MS,
                )
            } else {
                Log.d(TAG, "probe dropped: password-labelled copy saw no credential prompt source=$source")
            }
            return
        }
        // Returning from the credential dialog to the password manager is asynchronous; probing
        // the instant the prompt closes steals focus before the app writes the copied password.
        if (credentialSeen) {
            if (quietSince == 0L) {
                scheduleProbe(
                    source, credentialHint, credentialGated = true, credentialSeen = true, quietSince = now,
                    appearDeadline, dropAt, CREDENTIAL_POLL_MS,
                )
                return
            }
            if (now - quietSince < CREDENTIAL_SETTLE_MS) {
                scheduleProbe(
                    source, credentialHint, credentialGated = true, credentialSeen = true, quietSince = quietSince,
                    appearDeadline, dropAt, CREDENTIAL_POLL_MS,
                )
                return
            }
        }
        Log.d(TAG, "launching probe source=$source gated=$credentialGated")
        ClipboardProbeActivity.start(source, credentialGated, this)
    }

    private data class CredentialWindows(val active: Boolean, val summary: String)

    private fun credentialWindows(treatSettingsAsCredential: Boolean): CredentialWindows {
        val list = runCatching { windows }.getOrNull().orEmpty()
        val parts = ArrayList<String>(list.size)
        var active = false
        for (window in list) {
            val root = runCatching { window.root }.getOrNull()
            val pkg = root?.packageName?.toString().orEmpty()
            val cls = root?.className?.toString().orEmpty()
            val title = runCatching { window.title?.toString().orEmpty() }.getOrDefault("")
            val titleMatch = title.contains("ConfirmDeviceCredential", ignoreCase = true) ||
                title.contains("BiometricPrompt", ignoreCase = true) ||
                title.contains("Biometric", ignoreCase = true)
            val classMatch = cls.contains("ConfirmDeviceCredential", ignoreCase = true) ||
                cls.contains("BiometricPrompt", ignoreCase = true) ||
                (pkg == "com.android.settings" && cls.contains("password", ignoreCase = true))
            val credential = pkg == "com.samsung.android.biometrics.app.setting" ||
                (treatSettingsAsCredential && pkg == "com.android.settings") ||
                classMatch || titleMatch
            if (credential) active = true
            parts += "t${window.type}:${pkg.ifEmpty { "?" }}/${cls.substringAfterLast('.')}:cred=$credential"
        }
        return CredentialWindows(active, parts.joinToString(";").take(360))
    }

    private fun isCredentialLabel(label: String): Boolean =
        CREDENTIAL_LABELS.any { label.contains(it, ignoreCase = true) }

    companion object {
        private const val TAG = "QlipbodA11y"
        private const val PROBE_DEBOUNCE_MS = 1_500L
        private const val PROBE_SETTLE_MS = 650L
        private const val CREDENTIAL_POLL_MS = 350L
        private const val CREDENTIAL_APPEAR_MS = 2_500L
        private const val CREDENTIAL_SETTLE_MS = 3_000L
        private const val CREDENTIAL_MAX_WAIT_MS = 30_000L
        private val CREDENTIAL_LABELS = listOf("password", "passcode", "credential", "密码")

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
