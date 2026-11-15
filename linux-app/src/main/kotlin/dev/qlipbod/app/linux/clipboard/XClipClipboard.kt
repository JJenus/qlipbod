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
class XClipClipboard : ClipboardAdapter {

    override fun read(): String? = runCatching {
        ClipboardProcess.run(listOf("xclip", "-selection", "clipboard", "-o"))
    }.getOrNull()

    override fun write(text: String) {
        ClipboardProcess.run(listOf("xclip", "-selection", "clipboard", "-i"), text)
    }

    override fun watch(onChange: () -> Unit): ClipboardWatch? = runCatching { XFixesWatch(onChange) }.getOrNull()
}
