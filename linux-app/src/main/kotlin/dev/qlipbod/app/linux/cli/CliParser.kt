package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.QlipbodDefaults
import java.io.File
import dev.qlipbod.sync.crypto.Fingerprint

/**
 * A parsed, validated invocation of the `qlipbod` command. Parsing is pure and
 * side-effect free so every branch can be unit-tested without touching sockets.
 */
sealed interface CliCommand {
    /** Run the daemon: poll clipboard, accept dials, advertise + browse, auto-connect. */
    data class Start(
        val syncPort: Int = QlipbodDefaults.SYNC_PORT,
        val pairingPort: Int = QlipbodDefaults.PAIRING_PORT,
        val pollIntervalMs: Long = 500,
        val dataDir: File = defaultDataDir(),
        /** Manual "add by IP" fallback (plan §9): dial this host once at startup. */
        val connect: HostAndPort? = null,
        val webPort: Int? = null,
        val webBind: String = "127.0.0.1",
        val webHost: String? = null,
    ) : CliCommand

    /** Pair with a device at [host] using the same PIN shown on both sides (§4, §9). */
    data class Pair(
        val host: String,
        /** null means "prompt on the terminal" (or fail when there is no terminal). */
        val pin: String? = null,
        val pairingPort: Int = QlipbodDefaults.PAIRING_PORT,
        val dataDir: File = defaultDataDir(),
    ) : CliCommand

    /** Explicit, time-limited pairing consent on the receiving device (§4). */
    data class PairListen(
        val pin: String?,
        val pairingPort: Int,
        val dataDir: File,
        /** Sync port written into the scan-to-pair link so the phone can connect right after pairing. */
        val syncPort: Int = QlipbodDefaults.SYNC_PORT,
        /** Scan-to-pair QR + link (default). An explicit --pin or --no-qr keeps the typed-PIN flow. */
        val qr: Boolean = true,
        /** IPv4 addresses to put in the scan-to-pair link instead of the detected LAN ones (several NICs, VPNs, emulators). */
        val addresses: List<String> = emptyList(),
        /** Port of the HTTP join page shown while a pairing window is open (0 turns it off). */
        val joinPort: Int = QlipbodDefaults.JOIN_PORT,
    ) : CliCommand

    data class BrowserInit(val hosts: List<String>, val dataDir: File) : CliCommand

    data class Control(val action: String, val dataDir: File, val fingerprint: Fingerprint? = null) : CliCommand

    /** Pair with a phone that issued an invite: `qlipbod join <link>`. [allowLoopback] exists for tests and the emulator. */
    data class Join(val link: String, val dataDir: File, val allowLoopback: Boolean) : CliCommand

    /** Show or change a setting. `value` is null for a read-only query; `setting` is null to list all. */
    data class Settings(val setting: String?, val value: String?, val dataDir: File) : CliCommand

    /** Show usage, or the command was invoked with no arguments. */
    data object Help : CliCommand

    /** Unparseable invocation; [message] is shown before the usage text. */
    data class Error(val message: String) : CliCommand
}

/** A host and port pair, e.g. from `--connect 192.168.1.20:4343`. */
data class HostAndPort(val host: String, val port: Int)

/** XDG-style default state directory: `~/.local/share/qlipbod`. */
fun defaultDataDir(): File = File(System.getProperty("user.home", "."), ".local/share/qlipbod")

/** Parse [args] into a [CliCommand]; never throws — every failure is an [CliCommand.Error]. */
fun parseCli(args: Array<String>): CliCommand = try {
    when {
        args.isEmpty() -> CliCommand.Help
        args[0] == "help" || args[0] == "--help" || args[0] == "-h" -> CliCommand.Help
        args[0] == "start" -> parseStart(args.drop(1))
        args[0] == "pair" -> parsePair(args.drop(1))
        args[0] == "browser-init" -> parseBrowserInit(args.drop(1))
        args[0] in setOf("status", "devices", "unpair", "pause", "resume", "doctor") -> parseControl(args.toList())
        args[0] == "settings" -> parseSettings(args.toList())
        args[0] == "join" -> parseJoin(args.toList())
        else -> throw CliError("unknown command '${args[0]}'")
    }
} catch (e: CliError) {
    CliCommand.Error(e.message ?: "invalid arguments")
}

private class CliError(message: String) : Exception(message)

private fun parseStart(args: List<String>): CliCommand {
    var syncPort = QlipbodDefaults.SYNC_PORT
    var pairingPort = QlipbodDefaults.PAIRING_PORT
    var pollMs = 500L
    var dataDir = defaultDataDir()
    var connect: HostAndPort? = null
    var webPort: Int? = null
    var webBind = "127.0.0.1"
    var webHost: String? = null
    val tokens = args.iterator()
    while (tokens.hasNext()) {
        when (val flag = tokens.next()) {
            "--port" -> syncPort = requirePort(tokens, flag)
            "--pairing-port" -> pairingPort = requirePort(tokens, flag)
            "--poll-ms" -> pollMs = requirePositiveLong(tokens, flag)
            "--data-dir" -> dataDir = File(requireValue(tokens, flag))
            "--connect" -> connect = requireHostAndPort(requireValue(tokens, flag))
            "--web" -> if (webPort == null) webPort = 4848
            "--web-port" -> webPort = requirePort(tokens, flag)
            "--web-bind" -> webBind = requireValue(tokens, flag)
            "--web-host" -> webHost = requireValue(tokens, flag)
            else -> throw CliError("start: unknown option '$flag'")
        }
    }
    if (webPort == null && (webBind != "127.0.0.1" || webHost != null)) {
        throw CliError("--web-bind/--web-host require --web or --web-port")
    }
    return CliCommand.Start(syncPort, pairingPort, pollMs, dataDir, connect, webPort, webBind, webHost)
}

private fun parseBrowserInit(args: List<String>): CliCommand {
    val hosts = mutableListOf<String>()
    var dataDir = defaultDataDir()
    val tokens = args.iterator()
    while (tokens.hasNext()) {
        when (val flag = tokens.next()) {
            "--host" -> hosts += requireValue(tokens, flag)
            "--data-dir" -> dataDir = File(requireValue(tokens, flag))
            else -> throw CliError("browser-init: unknown option '$flag'")
        }
    }
    if (hosts.isEmpty()) throw CliError("browser-init requires --host <LAN IP or DNS name>")
    return CliCommand.BrowserInit(hosts, dataDir)
}

private fun parsePair(args: List<String>): CliCommand {
    val listen = args.firstOrNull() == "--listen"
    val host = if (listen) null else (args.firstOrNull()?.takeUnless { it.startsWith("--") }
        ?: throw CliError("pair expects a host address, e.g. 'pair 192.168.1.20'"))
    var pin: String? = null
    var pairingPort = QlipbodDefaults.PAIRING_PORT
    var syncPort = QlipbodDefaults.SYNC_PORT
    var qr = true
    var joinPort = QlipbodDefaults.JOIN_PORT
    val addresses = mutableListOf<String>()
    var dataDir = defaultDataDir()
    val tokens = args.drop(1).iterator()
    while (tokens.hasNext()) {
        when (val flag = tokens.next()) {
            "--pin" -> pin = requireValue(tokens, flag)
            "--pairing-port" -> pairingPort = requirePort(tokens, flag)
            "--sync-port" -> syncPort = requirePort(tokens, flag)
            "--no-qr" -> qr = false
            "--address" -> addresses += requireValue(tokens, flag)
            "--join-port" -> joinPort = requireValue(tokens, flag).toIntOrNull()?.takeIf { it in 0..65535 }
                ?: throw CliError("pair: --join-port expects a port from 0 to 65535 (0 turns the join page off)")
            "--data-dir" -> dataDir = File(requireValue(tokens, flag))
            else -> throw CliError("pair: unknown option '$flag'")
        }
    }
    if (!listen && (!qr || syncPort != QlipbodDefaults.SYNC_PORT || addresses.isNotEmpty() || joinPort != QlipbodDefaults.JOIN_PORT)) {
        throw CliError("pair: --no-qr, --sync-port, --address and --join-port only apply to 'pair --listen'")
    }
    return if (listen) CliCommand.PairListen(pin, pairingPort, dataDir, syncPort, qr, addresses.toList(), joinPort)
        else CliCommand.Pair(checkNotNull(host), pin, pairingPort, dataDir)
}

private fun parseControl(args: List<String>): CliCommand {
    val action = args.first()
    val fingerprint = if (action == "unpair") {
        val value = args.getOrNull(1) ?: throw CliError("unpair expects a full fingerprint")
        try { Fingerprint(value) } catch (_: IllegalArgumentException) { throw CliError("invalid fingerprint") }
    } else null
    var dataDir = defaultDataDir()
    val tokens = args.drop(if (fingerprint != null) 2 else 1).iterator()
    while (tokens.hasNext()) {
        val flag = tokens.next()
        if (flag != "--data-dir") throw CliError("$action: unknown option '$flag'")
        dataDir = File(requireValue(tokens, flag))
    }
    return CliCommand.Control(action, dataDir, fingerprint)
}

private fun parseJoin(args: List<String>): CliCommand {
    var dataDir = defaultDataDir()
    var allowLoopback = false
    var link: String? = null
    val tokens = args.drop(1).iterator()
    while (tokens.hasNext()) {
        val token = tokens.next()
        when {
            token == "--data-dir" -> dataDir = File(requireValue(tokens, token))
            token == "--allow-loopback" -> allowLoopback = true
            token.startsWith("--") -> throw CliError("join: unknown option '$token'")
            link == null -> link = token
            else -> throw CliError("join: expected one link")
        }
    }
    return CliCommand.Join(link ?: throw CliError("join: pass the link shown on the phone (qlipbod join '<link>')"), dataDir, allowLoopback)
}

private fun parseSettings(args: List<String>): CliCommand {
    var dataDir = defaultDataDir()
    val positional = mutableListOf<String>()
    val tokens = args.drop(1).iterator()
    while (tokens.hasNext()) {
        val token = tokens.next()
        when {
            token == "--data-dir" -> dataDir = File(requireValue(tokens, token))
            token.startsWith("--") -> throw CliError("settings: unknown option '$token'")
            else -> positional += token
        }
    }
    if (positional.size > 2) throw CliError("settings: too many arguments")
    val setting = positional.getOrNull(0)
    if (setting != null && setting != "sync-sensitive") throw CliError("settings: unknown setting '$setting' (known: sync-sensitive)")
    val value = positional.getOrNull(1)
    if (value != null && value != "on" && value != "off") throw CliError("settings: sync-sensitive expects on or off, got '$value'")
    return CliCommand.Settings(setting, value, dataDir)
}

private fun requireValue(tokens: Iterator<String>, flag: String): String {
    if (!tokens.hasNext()) throw CliError("$flag needs a value")
    return tokens.next()
}

private fun requirePort(tokens: Iterator<String>, flag: String): Int {
    val raw = requireValue(tokens, flag)
    val port = raw.toIntOrNull()
    if (port == null || port !in 1..65535) throw CliError("$flag expects a port 1-65535, got '$raw'")
    return port
}

private fun requirePositiveLong(tokens: Iterator<String>, flag: String): Long {
    val raw = requireValue(tokens, flag)
    val value = raw.toLongOrNull()
    if (value == null || value <= 0) throw CliError("$flag expects a positive number, got '$raw'")
    return value
}

private fun requireHostAndPort(raw: String): HostAndPort {
    if (raw.isBlank()) throw CliError("--connect expects HOST or HOST:PORT")
    val colon = raw.lastIndexOf(':')
    if (colon >= 0) {
        val host = raw.substring(0, colon)
        val port = raw.substring(colon + 1).toIntOrNull()
        if (host.isNotEmpty() && port != null && port in 1..65535) return HostAndPort(host, port)
        throw CliError("--connect expects HOST or HOST:PORT, got '$raw'")
    }
    return HostAndPort(raw, QlipbodDefaults.SYNC_PORT)
}

val CliUsage = """
qlipbod — LAN clipboard sync daemon

usage:
  qlipbod start [--port N] [--pairing-port N] [--poll-ms N] [--data-dir DIR]
                [--connect HOST[:PORT]] [--web] [--web-port N] [--web-bind ADDRESS] [--web-host NAME]
  qlipbod pair <HOST> [--pin PIN] [--pairing-port N] [--data-dir DIR]
  qlipbod pair --listen [--pin PIN | --no-qr] [--pairing-port N] [--sync-port N] [--join-port N] [--address IP]... [--data-dir DIR]
  qlipbod status|devices|pause|resume|doctor [--data-dir DIR]
  qlipbod unpair <FINGERPRINT> [--data-dir DIR]
  qlipbod join '<link from the phone>' [--data-dir DIR]
  qlipbod settings [sync-sensitive on|off] [--data-dir DIR]
  qlipbod browser-init --host <LAN IP or DNS name> [--host NAME] [--data-dir DIR]
  qlipbod help

commands:
  start    Run the daemon: watch the clipboard, accept paired connections,
           advertise + browse mDNS, and auto-connect paired devices found on
           the network. --connect dials one specific host at boot instead —
           the plan §9 "add by IP" fallback when mDNS is blocked.
  pair     Pair with a device at HOST using the same PIN shown on both sides.
            The confirmed fingerprint is pinned in the trust store.
            --listen opens a 120-second pairing window and shows a QR code and link for the phone
            app to scan: nothing to type, and it works while the daemon is running. With --pin or
            --no-qr it instead allows one attempt with a typed PIN (daemon must be stopped).
  status   Show persisted state, plus live connections while the daemon runs.
  devices  List paired fingerprints; unpair removes one (stop the daemon first).
  pause    Disable sends and incoming clipboard writes until resume.
  doctor   Show platform prerequisites and limitations without network probes.
  browser-init  Create a separate browser HTTPS certificate and public CA for explicit phone trust.
  help     Show this help.

options:
  --port N           Sync data port (default ${QlipbodDefaults.SYNC_PORT})
  --pairing-port N   One-time pairing port (default ${QlipbodDefaults.PAIRING_PORT})
  --poll-ms N        Clipboard poll interval in ms (default 500)
  --data-dir DIR     State: identity, trust store, history (default ~/.local/share/qlipbod)
  --connect HOST[:PORT]  Dial HOST once at startup (manual add-by-IP)
  --pin PIN          Pairing PIN (omit to be prompted)
  --web              Opt-in browser controls on localhost port 4848 (off by default)
  --web-port N       Set browser port and enable the browser companion
  --web-bind ADDRESS Bind browser listener (default 127.0.0.1); LAN requires configured HTTPS
  --web-host NAME    Browser HTTPS hostname/IP covered by browser-init's certificate
""".trimIndent()
