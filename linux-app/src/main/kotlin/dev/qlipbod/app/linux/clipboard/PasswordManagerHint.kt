package dev.qlipbod.app.linux.clipboard

/**
 * Detects clips that a password manager marked secret. KeePassXC, Bitwarden and others add the
 * `x-kde-passwordManagerHint` target with the value `secret` to the clipboard, on X11 and Wayland alike. Detection is
 * conservative: a clip that carries the hint but whose value cannot be read counts as secret, while a clip without the
 * hint, or a failed target listing, counts as ordinary (nothing marks it secret, so nothing can be said).
 */
internal object PasswordManagerHint {
    const val TARGET = "x-kde-passwordManagerHint"

    fun isSecret(listTargets: () -> String?, readHint: () -> String?): Boolean {
        val targets = runCatching(listTargets).getOrNull() ?: return false
        if (targets.lineSequence().none { it.trim() == TARGET }) return false
        val value = runCatching(readHint).getOrNull()?.trim()
        return value == null || value.equals("secret", ignoreCase = true)
    }
}
