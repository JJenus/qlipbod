package dev.qlipbod.app.linux.clipboard

import dev.qlipbod.sync.clipboard.ClipboardAdapter
import java.io.File

internal fun hasCommand(command: String): Boolean = System.getenv("PATH").orEmpty()
    .split(File.pathSeparator).any { File(it, command).let { file -> file.isFile && file.canExecute() } }

/** Never silently fall back to Xwayland, which sees only a subset of the user's copies (§8). */
internal fun linuxClipboard(
    environment: Map<String, String> = System.getenv(),
    available: (String) -> Boolean = ::hasCommand,
): ClipboardAdapter = if (!environment["WAYLAND_DISPLAY"].isNullOrBlank()) {
    check(available("wl-paste") && available("wl-copy")) { "Wayland requires wl-clipboard (wl-paste and wl-copy)" }
    WlClipboard()
} else {
    check(!environment["DISPLAY"].isNullOrBlank()) { "X11 DISPLAY is missing; import DISPLAY and XAUTHORITY into the user service" }
    check(available("xclip")) { "X11 requires xclip" }
    XClipClipboard()
}

internal fun linuxDiagnostics(): List<String> {
    val wayland = !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
    val tools = if (wayland) listOf("wl-paste", "wl-copy") else listOf("xclip")
    return listOf(
        "clipboard session: ${if (wayland) "Wayland (compositor-dependent data-control)" else "X11 (CLIPBOARD only)"}",
        "clipboard tools: ${tools.joinToString { "$it=${if (hasCommand(it)) "present" else "MISSING"}" }}",
        "discovery: mDNS UDP 5353; sync TCP 4343; pairing TCP 4344 during explicit consent only",
        "discovery fallback: --connect HOST[:PORT]; direct-IP cannot bypass client/AP isolation",
        "privacy: clips marked secret by a password manager (x-kde-passwordManagerHint) stay local unless `qlipbod settings sync-sensitive on`; other secrets are not detectable, so pause before copying them",
        "Wayland: GNOME/KDE background access may be restricted; no permission bypass is attempted",
        "diagnostics are local prerequisite checks, not a network connectivity test",
    )
}
