package dev.qlipbod.app.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * "Share > Qlipbod" from any app's selection menu. The most reliable way to send from the phone: Android hands the text to
 * this activity directly, so no background clipboard read is needed, and it works in apps whose Copy button the
 * accessibility listener cannot see. The share is an explicit action, so it is sent as is.
 */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val message = when {
            !Requirements.allMet(this) -> "Open Qlipbod and finish setup first"
            text.isNullOrBlank() -> "Nothing to send"
            else -> {
                QlipbodRuntime.sendText(this, text)
                "Sent to your computers"
            }
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
