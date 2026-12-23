# Seamless pairing and sync plan (Android + Linux)

Status: S0-S10 implemented on branch `seamless-pairing` (based on `main`); CI green (builds and tests the Android module). On-device verification pending; see "Verification status". Design authority remains
`clipboard-sync-plan.md`; this file is the execution plan for §5 (auto-connect), §8 (Android) and §9
(manual fallback becomes the exception, not the path). Update the status column as slices land.

## Goal

After one scan, a device is paired and stays connected whenever both are on a shared network, with
no IP, port or PIN typed by anyone. Manual host/port stays only as a hidden fallback.

Definition of done:
1. Pairing: desktop shows a QR; phone scans it (or opens its `qlipbod://pair` link) and both sides end up
   trusting each other. Zero typed values.
2. Remembered devices reconnect on their own: reboot the daemon, toggle Wi-Fi, switch network, restart the
   Android service, and sync resumes without user action.
3. Everything above is drivable and observable over `adb` so it can be tested without touching the phone.

## Decisions

- **targetSdk stays 35, compileSdk 35, minSdk 26.** The OS on the test phone (Android 13) decides runtime
  behavior; `targetSdk` only opts an app *in* to newer enforcement. Lowering it to 31 would hide the Android 14/15
  rules (foreground-service types, the Android 15 `dataSync` timeout) that real users will hit, and Google Play
  rejects stale targets. Test on the Android 13 phone now; cover 14/15 with an emulator later.
- **No wire change.** Protocol v2, ports and framing are untouched. The invite is a local, out-of-band
  capability that carries the existing J-PAKE secret plus the host's fingerprint.
- **Pairing must not require stopping the daemon.** Today `pair --listen` takes the exclusive state lock. The
  daemon hosts the pairing window itself and the CLI/browser only ask for it (slice S3).

## Invite format

```
qlipbod://pair?v=1&id=<device-id>&fp=<64 hex fingerprint>&a=<ip>[,<ip>...]&sp=<sync port>&pp=<pairing port>&k=<secret>&x=<expiry epoch seconds>&n=<label>
```

- `k` is the J-PAKE secret (1-128 chars; QR windows use 20 random base32 chars). It is a bearer capability:
  never logged, never persisted, valid until `x` or first success.
- `fp` lets the scanner verify who it paired with (`peer.fingerprint == fp`); a mismatch discards the pairing.
- `a` carries every non-loopback IPv4 the desktop has; the phone tries them in order and keeps the one that worked.
- Parsing is strict: scheme/host, version 1, bounded lengths, port ranges, expiry, fingerprint shape.

## Flows

| Flow | Desktop | Phone |
| --- | --- | --- |
| Scan (default) | `qlipbod pair --listen` prints a terminal QR + the link | Scan button (Google code scanner) |
| Link / adb | same link text | `adb shell am start -a android.intent.action.VIEW -d '<link>'` |
| Remembered | `qlipbod start` | Foreground service, NSD advertise + browse |

After a successful pairing the phone immediately dials `a:sp`, so the first sync needs no discovery at all.
Later reconnects use mDNS (`_clipsync._tcp`) matched by advertised fingerprint, falling back to the last address
that worked (stored per peer) when multicast is filtered.

## Priorities and slices

| # | Slice | Why now | Status |
| --- | --- | --- | --- |
| S0 | CI builds Android; this plan; diagnostics scripts | Without a verified build nothing else can be trusted | done. Build and test failures are published to the `diagnostics` branch (`ci-<run>-build-<sha>/FAILURE.md`), replacing annotations |
| S1 | `PairingInvite` (core, TDD): build/parse/validate | Everything below depends on one tested format | done, CI green |
| S2 | Desktop: `pair --listen` QR in terminal + multi-attempt window for QR secrets | Removes typing on the desktop side | done, CI green |
| S3 | Daemon-hosted pairing window (control files) so pairing works while `start` is running | Otherwise "seamless" needs a daemon stop | done, CI green |
| S4 | Android: deep link + scanner + auto-pair + immediate connect + remembered address | Removes typing on the phone | done, builds in CI; needs the on-device run (T1) |
| S5 | Android: `NsdDiscovery` (advertise + browse), network-change re-browse (NsdManager needs no multicast lock) | Auto-reconnect to remembered devices | done, builds in CI; needs the on-device run (T4-T8) |
| S6 | Android: diagnostics log file + debug broadcasts (`DUMP`, `PAIR`) + `scripts/adb/qlipbod-adb.sh` | Debuggable over adb | done, builds in CI; script syntax-checked and redaction self-tested only |
| S7 | Reliability: `connectedDevice` foreground type instead of `dataSync` (no Android 15 cap), stop/start race fixed; `watch()` already landed on `main` | Prevents silent death | done, builds in CI; Android 14/15 behavior unverified (test phone is Android 13) |
| S8 | Sensitive-clip flag plumbed through `ClipboardAdapter` (`EXTRA_IS_SENSITIVE`, API 33+) | Password-manager copies must not sync | done, CI green (core); `EXTRA_IS_SENSITIVE` read and exclusion verified on-device (T12) |
| S9 | Wi-Fi binding (`requestNetwork` + `bindProcessToNetwork`) for routers/hotspots without internet | Plan §8 | done, builds in CI; unverified on device (test with Wi-Fi that has no internet) |
| S10 | Nearby-pair list: `pair --listen --no-qr` advertises the PIN window over mDNS (hosted by a running daemon); the phone lists computers and asks only for the 6-digit PIN | Camera-less fallback | done, CI green on desktop side, Android builds in CI; unverified on device (test T10) |

## Wireless-adb test runbook

The complete step-by-step guide (setup, firewall, wireless adb, expected output, troubleshooting) is in
`docs/android-device-testing.md`. This section keeps the short form.

Setup (once per session):

```bash
adb devices -l                       # phone must show as "device"; reconnect with: adb connect <ip>:<port>
./gradlew :android-app:installDebug  # needs ANDROID_HOME; installs the debug build
scripts/adb/qlipbod-adb.sh status    # versions, battery-optimization state, service state
```

Run `qlipbod start` on the desktop (same Wi-Fi as the phone), then in a second terminal `qlipbod pair --listen`.

| ID | Action | Expected | Look at |
| --- | --- | --- | --- |
| T1 | `qlipbod pair --listen`, copy the printed link, `scripts/adb/qlipbod-adb.sh pair '<link>'` | Phone shows "paired", desktop prints "paired with ..." | app log `pair:` lines, desktop output |
| T2 | Copy text on the desktop | Appears on the phone clipboard within ~1 s | app log `recv`, `adb logcat -s Qlipbod` |
| T3 | Copy text on the phone (app focused) | Appears on the desktop | desktop `qlipbod status` last-clip time |
| T4 | Restart the desktop daemon | Reconnects without action within ~30 s | `connected` / `discovered` lines |
| T5 | Toggle phone Wi-Fi off/on | Reconnects without action | `network` + `connected` lines |
| T6 | `scripts/adb/qlipbod-adb.sh restart-service` | Service returns and reconnects | service + `connected` lines |
| T7 | Pair link with a wrong secret or past expiry | Clear failure, nothing trusted | `pair: failed` line |
| T8 | Block multicast (or phone on hotspot) | Falls back to last-known address | `fallback` lines |
| T9 | Leave idle 10 min with screen off | Service alive, still connected | `status`, notification |
| T10 | `qlipbod pair --listen --no-qr`, phone: "Pair with a nearby computer", pick it, type the PIN | Paired, then connects on its own | `nearby:` and `pair:` lines |
| T11 | Phone on Wi-Fi without internet (mobile data on), then T2/T3 | Sync still works | `net:bind-wifi` line |
| T12 | Copy a password from a password manager on the phone | It does NOT appear on the computer (default) | `skipped a clip ... sensitive` |
| T13 | Phone: Manage paired computers, Forget | Connection drops, syncing stops | `pair:unpaired` |
| T14 | Phone: turn on "Also sync passwords...", copy a password; then turn it off | Syncs while on, stops when off | `settings:sync-sensitive` |
| T15 | Linux: copy from KeePassXC; then `qlipbod settings sync-sensitive on`, then `off` | Stays local; syncs; stays local again | desktop notices |
| T16 | Reboot the paired phone | Service starts by itself and reconnects | `service:start` after boot |
| T17 | Suspend the laptop 2+ minutes while connected, resume | Reconnects within about a minute | `went silent` notice |
| T18 | Move the laptop to another Wi-Fi, or unplug Ethernet | Phone finds it again within about a minute | `conn:discovered-paired` |
| T19 | `pair --listen`, Ctrl-C, run it again at once | The second QR appears immediately | desktop output |
| T20 | Rotate the phone with a dialog open | Dialog stays, no crash | none |
| T21 | "Keep running in the background" button | Android asks; status turns to allowed | `batteryExempt=true` in `service:start` |

## Diagnostics: getting logs back

The app keeps a rolling, payload-free log (`files/qlipbod/logs/qlipbod.log`, never clipboard text, never secrets,
fingerprints cut to 12 chars) and mirrors it to logcat under the tag `Qlipbod`.

```bash
scripts/adb/qlipbod-adb.sh collect          # writes diagnostics/<timestamp>/ (redacted), prints the path
scripts/adb/qlipbod-adb.sh collect --push   # also commits it to the `diagnostics` branch and pushes
```

`collect` gathers: app log, filtered logcat, device/OS/app versions, service state, battery-optimization state, and
the desktop's `qlipbod status`/`doctor`/`runtime-status.json` when run on that machine. A redaction pass removes
pairing secrets, public IPs, MAC addresses and SSIDs, and the script refuses to write anything that still contains a
`k=` secret. The repository is public: review the folder before using `--push`, or paste the files into the chat
instead. Tell Claude the folder name and the test IDs that failed.


## Verification status (what has and has not been proven)

Proven by CI on every push: sync-core and Linux tests (pairing invite, terminal QR, pairing window, daemon hand-off, dial,
sensitive clips) and the full Android build, lint and Android unit tests (the module is part of `./gradlew build`).

Verified on the Android 13 test phone: pairing/deep link/NSD/reconnect (T1, T2, T4, T6, T7, T10)
and password-manager sensitive-flag exclusion (T12). Still unproven or unreliable: automatic copy
capture only fires for copy-labelled click events, so popup/selection menus and some app-specific
copy paths are missed (T3 partial); Wi-Fi toggle reconnect can stall (T5); multicast-block (T8),
10-minute screen-off soak (T9), and no-internet Wi-Fi with mobile data (T11) remain unrun.


## Hardening from the edge-case review (all implemented)

| Item | Status |
| --- | --- |
| Stale pairing request replayed by a later daemon | Fixed: requests carry an issue time (20 s limit), the CLI withdraws its own on timeout or Ctrl-C |
| Desktop password-manager copies reached the phone | Fixed: `x-kde-passwordManagerHint` detection on X11 and Wayland; optional `sync-sensitive` setting on both devices (off by default) |
| Scanning a QR paired silently | Fixed: every pairing asks first, with a warning |
| Half-open connections never noticed | Fixed: heartbeat with dead-peer close (no wire change); Android drops connections when Wi-Fi is lost |
| Clock skew rejected valid links | Fixed: 10 minutes of tolerance on the phone |
| NSD resolve could hang forever | Fixed: 10 s watchdog (discovery and nearby list) |
| Remembered addresses retried forever | Fixed: 20-failure cap, re-armed when Wi-Fi returns |
| No unpair on Android | Fixed: Manage paired computers, Forget |
| No start after reboot | Fixed: boot receiver, only when already paired |
| Desktop mDNS bound once to one interface | Fixed: one discovery per address, rebuilt on network change |
| First-launch key generation on the UI thread | Fixed: start runs off the main thread |
| Black-holed addresses stalled pairing | Fixed: parallel 1.5 s reachability probe |
| Terminal QR too tall | Improved: lower error correction, at most 3 addresses, row count printed |
| Invite could point the phone at itself or a metadata address | Fixed: rejected |
| Any LAN host could hold the pairing listener | Reduced: 10 s read timeout (still one listener at a time) |
| Concurrent pairings, dialog loss on rotation, vague errors | Fixed: busy guard, `configChanges`, actionable messages |
| Battery optimization onboarding | Added: status line and a button that asks Android for the exemption |

## Known limitations and accepted risks

- **Half-finished pairing.** The computer trusts the phone at the end of the key exchange, before the phone checks the computer's
  fingerprint against the link. A mismatch cannot happen with an honest computer; it would need an attacker who already holds the
  one-time secret. Closing this fully needs a confirmation step on the wire, which would be a protocol change.
- **Typed-PIN windows are one attempt.** Any host on the LAN can use that attempt up (the advert announces the window). Retry.
- **Clipboard overlay.** Android 13+ may show each received clip's text in the system overlay; not verified, not suppressed.
- **Wi-Fi without internet and mDNS.** Sockets are pinned to Wi-Fi, but whether Android browses mDNS on that network when mobile data
  is the default is unverified (T11 decides). Remembered addresses cover the gap.
- **Phone as hotspot.** mDNS browsing on a tethering interface may not work; remembered addresses are the fallback.
- **Wi-Fi power saving.** No Wi-Fi lock is held; the heartbeat reconnects dead links, but T9 decides whether a lock is needed.
- **Force-stopping the app turns copy listening off.** Android disables an app's accessibility service when the app is force-stopped,
  so the setup screen returns on the next launch until it is switched on again. (Found by the emulator test.)
- **Revocation shows as a failure.** If the other side unpairs this device, the next handshake is rejected and shows as a connection
  failure, not as "unpaired".
- **Linux password-manager detection** relies on the `x-kde-passwordManagerHint` convention. Managers that do not set it cannot be
  detected; pause before copying such secrets.
