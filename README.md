# Qlipbod — LAN Clipboard Sync

Text clipboard sharing over a local network. The Linux JVM daemon and an Android phone
client are implemented: copy text on either device and the other clipboard is updated
automatically over a paired LAN connection. An opt-in browser companion supports
manual phone↔desktop text sharing without a phone app. Design authority:
[`clipboard-sync-plan.md`](clipboard-sync-plan.md).

## Status

| Area | State |
| --- | --- |
| Shared Kotlin engine | Implemented; JVM + Android targets, shared JVM/Android source set |
| Secure sync transport | Protocol **v2**, pinned mutual TLS; no plaintext fallback |
| Pairing | BouncyCastle NIST-3072 J-PAKE, mandatory key confirmation, HKDF-derived identity MAC key |
| Ordering | Lamport `(sequence, device ID)`; counter persisted independently of history |
| Linux X11 | CLIPBOARD only; native XFixes notifications, bounded `xclip` subprocess I/O |
| Linux Wayland | `wl-clipboard`, event-driven where compositor data-control permits; not real-device verified |
| Discovery/recovery | JmDNS, manual IP fallback, bounded reconnect/backoff/jitter, session deduplication |
| CLI/packaging | Pairing listener, devices, unpair, pause/resume, state summary + live connection health, doctor, systemd user unit |
| Browser companion | Foreground/manual text sharing; separate LAN HTTPS, single-use QR invites, revocable sessions |
| Tests | **145 core + 134 Linux + 25 Android unit**; latest run: no failures or skips |
| Android app | Auto sync via copy-event focus probe + foreground service; scan-to-pair QR, `qlipbod://pair` link, mDNS (NSD) auto-reconnect and remembered addresses; sensitive clips never sync; `Manual sync` is the only explicit resend; Clipboard tab shows persisted local history with search, Text/Code/Protected filters, masked sensitive previews, per-item delete, confirmation before clear-all, and a retention selector (`7 days`, `30 days`, `90 days`, `Forever`) in Settings; technical details (fingerprints, ports, live log, manual connect, network probe, diagnostics share) live behind the off-by-default `Engineering mode` switch in Settings; builds and unit-tests in CI, on-device runbook in `docs/seamless-sync-plan.md` |

**Compatibility:** v2 is a wire-breaking security and ordering upgrade. Upgrade both
peers together. Existing certificates/fingerprint pins survive; new pairings also bind
the peer's device ID. Re-pair legacy entries to establish that binding. A public
certificate is not an identity proof: TLS must prove possession of its private key.

## Build and run

Requires **JDK 21**. The wrapper pins Gradle 9.7.1 and its SHA-256 checksum; Kotlin is
2.4.20. The first build downloads Gradle/dependencies. `--offline` avoids dependency
resolution downloads only once the wrapper distribution and dependencies are cached.

```bash
./gradlew :sync-core:jvmTest :linux-app:test
./gradlew build :linux-app:installDist
./gradlew :sync-core:coverageReport :linux-app:jacocoTestReport
linux-app/build/install/linux-app/bin/linux-app help
linux-app/build/install/linux-app/bin/linux-app doctor
```

There is no installed `qlipbod` alias by default; examples below use that name for
the distribution launcher. See [`linux-app/packaging/README.md`](linux-app/packaging/README.md)
for installation and service configuration.

### Pair, then sync

### Scan to pair (phone)

No IP, port or PIN is typed. The daemon can keep running while you pair.

```bash
qlipbod start                 # once; stays running
qlipbod pair --listen         # prints a QR code and a qlipbod://pair link, valid 120 seconds
```

In the Android app tap **Scan QR to pair**. The scan pairs both devices (the link carries the
one-time secret and the computer's fingerprint, and the phone checks it paired with that
fingerprint), the phone dials the computer straight away, and from then on both reconnect on
their own through mDNS, falling back to the last address that worked. Without a camera, open
the printed link on the phone (the app asks before pairing), or over adb on a debug build (full test guide: `docs/android-device-testing.md`):
`scripts/adb/qlipbod-adb.sh pair '<link>'`. See `docs/seamless-sync-plan.md` for the design,
the wireless-adb test runbook, and how to collect diagnostics.

### Typed PIN (no camera, or two computers)

On the phone, `qlipbod pair --listen --no-qr` shows up under **Pair with a nearby computer** and asks only for the
PIN. A running daemon hosts the window, so nothing has to be stopped for that path.

Stop the daemon on both devices before changing trust in this mode. Each data directory has an
exclusive owner lock; two processes must not allocate sequences or overwrite trust
from the same state concurrently.

```bash
# Device A: explicit consent, one attempt, wait at most 120 seconds for a connection.
# Prints a fresh six-digit PIN. Only the user-initiated listener prints this secret.
qlipbod pair --listen --no-qr

# Device B: enter A's PIN at the terminal prompt.
qlipbod pair 192.168.1.20

# Start both devices after successful pairing.
qlipbod start
# If multicast discovery is blocked but direct TCP is allowed:
qlipbod start --connect 192.168.1.20
```

`--pin PIN` is useful for tests but exposes the PIN through process arguments/shell
history. Prefer the interactive prompt or generated listener PIN. Pairing port 4344
is opened only by `pair --listen`; sync uses port 4343.

### Passwords and other secret copies

Copies that a password manager marks secret (KeePassXC, Bitwarden and others on Linux; the "sensitive" flag on Android 13+) stay on
the device by default. To let them sync, opt in per device: `qlipbod settings sync-sensitive on` on the computer (takes effect
within a second, `off` to stop) and the switch **Also sync passwords and other secret copies** on the phone.

### Controls

```bash
qlipbod devices
qlipbod status                 # state + live connection health while the daemon runs
qlipbod doctor                 # local prerequisites/limitations, no network probes
qlipbod pause                  # blocks outgoing sync and incoming clipboard writes
qlipbod resume                 # resets baseline; paused clipboard content is not sent
qlipbod unpair FULL_FINGERPRINT # stop daemon first, then restart it
```

All commands accept `--data-dir DIR`. Default: `~/.local/share/qlipbod`.

### Use a phone browser instead of an app

```bash
# Local preview; open the private owner link printed in the terminal:
qlipbod start --web

# For a phone: stop the daemon, generate separate browser TLS material:
qlipbod browser-init --host 192.168.1.20
# Securely transfer/verify browser-ca.crt and explicitly trust it on your phone.
qlipbod start --web --web-bind 0.0.0.0 --web-host 192.168.1.20
```

Replace the IP with your desktop's LAN address. Open the local owner controls and
create a single-use QR invite. On the phone: **Paste → review → Send**, or view new
desktop text and tap **Copy**. No cloud account or dedicated phone app is required.
Browser permissions still apply: this is **not background clipboard synchronization**.
Web access is off by default; CA trust and firewall changes are never automatic.

See the [browser setup/security guide](docs/browser-companion.md) and
[verification evidence](docs/browser-verification.md). Real mobile CA installation,
clipboard prompts, and home-screen installation still need physical-device validation.

## Privacy and reliability boundaries

- LAN traffic is encrypted and mutually authenticated using the paired leaf fingerprint.
  Discovery labels, addresses, and advertised fingerprints are hints, never authorization.
- A short PIN is used through **PAKE**, not directly as a wire MAC key. Both sides
  confirm the fresh session key before authenticating the identity exchange.
- Sensitive-flagged clips are excluded by the engine, including incoming events.
  **Linux cannot reliably identify all password-manager/OTP copies. Pause before
  copying secrets.** Encryption alone does not decide which clips should be synced.
- Local history contains up to 50 **plaintext** clips in `history.json`; state files are
  owner-only on POSIX systems and replaced atomically, and there is no encryption at rest.
  Timestamped entries older than the retention window are pruned automatically (default
  **30 days**; Android Settings offers **7 days / 30 days / 90 days / Forever**, and the
  Linux daemon reads the same `settings.properties` key; entries without a timestamp are kept). The Android
  Clipboard tab can delete one item or clear all history after confirmation; sensitive
  previews are masked and hidden content is never matched by search. Linux has no history
  UI yet: to clear it, stop the daemon and remove only `history.json`; keep identity,
  trust, the sequence counter, and `winner.json`. Do not delete the whole state directory casually.
- Identity corruption fails explicitly instead of silently generating a new identity.
  Corrupt `trust.json`/`history.json` still loads empty so the daemon boots, but the
  unreadable file is moved to `<name>.corrupt-<epoch>` first — nothing is deleted, and
  the next save cannot overwrite the only copy. `status`, `devices`, and `doctor` name
  every kept copy, so recovering pairings is possible instead of silently losing them.
  The printed reason is the parser failure class only; clip content is never echoed.
- The logical high-water mark is committed before emission. A separate payload-free
  `winner.json` preserves conflict ordering even when the winning clip is evicted from
  history and the daemon restarts. Engine/clipboard/history transitions are serialized.
- Per-peer outbound queues, write/handshake deadlines, and bounded handshake workers
  keep a slow peer from blocking all clipboard processing. Live duplicate sessions are
  collapsed by fingerprint; simultaneous dials prefer a consistent direction.
- Clips copied while disconnected are **dropped**, not queued or replayed at reconnect.
  First connection establishment is asynchronous; discovery alone is not readiness.
- Native XFixes notifications replace periodic X11 clipboard subprocesses. If a watch
  cannot start or stops, the runtime uses the bounded polling fallback (`--poll-ms`).
- Wayland uses `wl-paste`/`wl-copy`; it does not secretly monitor Xwayland instead.
  GNOME/KDE may restrict background access. No permission bypass is attempted.
- Direct-IP fallback cannot bypass client/AP isolation that blocks device-to-device TCP.
- Production diagnostics do not retain clip payloads. Payload-bearing test diagnostics
  are opt-in and bounded.
- `status` reports live connections only when both hold: the data-directory owner lock is
  held and `runtime-status.json` has a heartbeat younger than 15 seconds. Otherwise it says
  the daemon is not running, or that live state is unavailable. That file carries
  fingerprints, port, pause flag, connect/last-clip timestamps, and a heartbeat — never
  clipboard content — and a clean shutdown deletes it. A daemon killed with SIGKILL
  therefore shows as "not running; last heartbeat Ns ago (stale)" instead of presenting a
  dead peer list as connected. Per-peer "last clip Ns ago" is wall-clock display state,
  never an ordering input.

## Repository structure

```text
sync-core/src/commonMain/         crypto primitives, protocol, pairing state, engine, trust/history
sync-core/src/jvmAndAndroidMain/  TLS/TCP, PAKE driver, daemon, persisted identity/clock/JSON
sync-core/src/jvmMain/            JmDNS platform adapter
sync-core/src/commonTest/         shared behavior contracts
sync-core/src/jvmTest/            JVM crypto, storage, pairing and socket integration tests
linux-app/src/main/              CLI, clipboard adapters, authenticated web server and bundled UI
linux-app/src/test/              CLI journeys, runtime/reconnect, clipboard integration tests
linux-app/packaging/             systemd user unit and NetworkManager instructions
android-app/src/main/            Android foreground service, copy-event probe, accessibility listener, UI
.github/workflows/build.yml      JDK 21 build/test/distribution smoke test
```

Android is an opt-in Gradle module gated on a local SDK (`local.properties`), so JVM builds
stay SDK-free. The phone app has no send button: a native clipboard change or an accessibility
copy event launches a brief focus probe, which hands the copied text to the shared daemon;
received clips are written straight to the phone clipboard. Enable **Qlipbod copy sync** once
in accessibility settings for copies made in other apps. `Manual sync` re-broadcasts the current
clipboard if an automatic copy was delayed or lost. Real-device validation is partial: on
Android 13, copies from Notes/Brave and sensitive-flag exclusion for password-manager copies
are verified, while popup/menu copy paths remain unreliable; Android 10+ background read
limits still make this the least reliable link.

## Verification and remaining work

Tests cover certificate replay refusal, real mutual TLS, matching/mismatched PINs,
PAKE wire initiation, clock persistence, alternating/concurrent copies, echo expiry,
native event subscriptions, subprocess deadlines, reconnect, handshake isolation, corrupt-state
quarantine/recovery reporting, live-status freshness/staleness, per-peer connect/last-clip stamps,
and clipboard history persistence/search/delete/clear/prune plus retention and Android
search/filter/masking/empty states. X11 and multicast integration tests are
environment-gated: always inspect skipped counts rather than treating a green build as
proof that hardware-dependent tests ran.

Coverage reports: `sync-core/build/reports/jacoco/coverageReport/` and
`linux-app/build/reports/jacoco/test/`. TDD evidence is recorded in
[`docs/hardening-verification.md`](docs/hardening-verification.md).
`build` enforces at least **80% line coverage** in each module. The core report
combines core and Linux integration execution data; measuring core tests alone would
incorrectly report the daemon/TLS code as untested. Latest full-run line coverage:
**94.6% core, 89.3% Linux**. Browser evidence is recorded in
[`docs/browser-verification.md`](docs/browser-verification.md). Branch coverage is lower;
see the evidence reports.

Remaining: real-device validation of the Android focus-probe copy path and battery-exemption
onboarding, real Wayland/compositor validation,
hotspot/suspend/network-change testing, and clean-machine validation of the systemd
package. `status` shows connect age and last clip time per peer, but not throughput,
history, or reconnect attempts; the browser companion has no live view of connections
yet. Rich media and off-LAN relay are deliberately deferred until text sync is dependable.
