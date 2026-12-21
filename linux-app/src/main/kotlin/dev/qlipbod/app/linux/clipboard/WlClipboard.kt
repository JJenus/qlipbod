package dev.qlipbod.app.linux.clipboard

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import dev.qlipbod.sync.clipboard.ClipboardWatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** wl-clipboard uses compositor data-control when available; it does not bypass Wayland policy (§8). */
class WlClipboard internal constructor(
    private val runCommand: (List<String>, String?) -> String? = { args, input -> ClipboardProcess.run(args, input) },
    private val startWatch: () -> Process = {
        ProcessBuilder("wl-paste", "--type", "text", "--watch", "sh", "-c",
            "cat >/dev/null; printf '.'").redirectError(ProcessBuilder.Redirect.DISCARD).start()
    },
) : ClipboardAdapter {
    override fun read(): String? = runCatching {
        runCommand(listOf("wl-paste", "--no-newline", "--type", "text"), null)
    }.getOrNull()

    /** Password managers tag their clip with `x-kde-passwordManagerHint=secret`; see [PasswordManagerHint]. */
    override fun isSensitive(): Boolean = PasswordManagerHint.isSecret(
        listTargets = { runCommand(listOf("wl-paste", "--list-types"), null) },
        readHint = { runCommand(listOf("wl-paste", "--no-newline", "--type", PasswordManagerHint.TARGET), null) },
    )

    override fun write(text: String) {
        runCommand(listOf("wl-copy", "--type", "text/plain;charset=utf-8"), text)
    }

    override fun watch(onChange: () -> Unit): ClipboardWatch? = runCatching {
        // The fixed helper discards clip bytes and emits only a marker. Payloads never
        // enter command arguments, shell source, logs, or the notification stream.
        val process = startWatch()
        val running = AtomicBoolean(true)
        val worker = thread(name = "qlipbod-wayland-watch", isDaemon = true) {
            try {
                process.inputStream.use { stream ->
                    while (running.get() && stream.read() != -1) onChange()
                }
            } finally {
                running.set(false)
                if (process.isAlive) {
                    process.descendants().forEach { it.destroyForcibly() }
                    process.destroyForcibly()
                }
            }
        }
        object : ClipboardWatch {
            override val active get() = running.get() && process.isAlive
            override fun close() {
                running.set(false)
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
                worker.join(2_000)
            }
        }
    }.getOrNull()
}
