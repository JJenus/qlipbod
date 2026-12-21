package dev.qlipbod.app.linux.clipboard

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.clipboard.ClipboardWatch

/**
 * X11 CLIPBOARD buffer via the `xclip` CLI (plan §8: X11 first, CLIPBOARD only — never
 * PRIMARY, or every text selection would get synced).
 *
 * A read is a short `xclip -o` invocation; `xclip` exits non-zero when the clipboard is
 * empty or there is no X server, which maps to null. A write pipes stdin into
 * `xclip -i`, which owns the selection and serves it to other clients.
 */
class XClipClipboard internal constructor(
    private val runCommand: (List<String>, String?) -> String? = { args, input -> ClipboardProcess.run(args, input) },
) : ClipboardAdapter {

    override fun read(): String? = runCatching {
        runCommand(listOf("xclip", "-selection", "clipboard", "-o"), null)
    }.getOrNull()

    override fun write(text: String) {
        runCommand(listOf("xclip", "-selection", "clipboard", "-i"), text)
    }

    /** Password managers tag their clip with `x-kde-passwordManagerHint=secret`; see [PasswordManagerHint]. */
    override fun isSensitive(): Boolean = PasswordManagerHint.isSecret(
        listTargets = { runCommand(listOf("xclip", "-selection", "clipboard", "-o", "-t", "TARGETS"), null) },
        readHint = { runCommand(listOf("xclip", "-selection", "clipboard", "-o", "-t", PasswordManagerHint.TARGET), null) },
    )

    override fun watch(onChange: () -> Unit): ClipboardWatch? = runCatching { XFixesWatch(onChange) }.getOrNull()
}
