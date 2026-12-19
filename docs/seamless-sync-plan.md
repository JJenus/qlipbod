# Seamless pairing and sync plan (Android + Linux)

Status: in progress on branch `seamless-pairing` (based on `main`). Design authority remains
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
| S0 | CI builds Android and surfaces compiler errors as annotations; this plan; diagnostics scripts | Without a verified build nothing else can be trusted | in progress |
| S1 | `PairingInvite` (core, TDD): build/parse/validate | Everything below depends on one tested format | |
| S2 | Desktop: `pair --listen` QR in terminal + multi-attempt window for QR secrets | Removes typing on the desktop side | |
| S3 | Daemon-hosted pairing window (control files) so pairing works while `start` is running | Otherwise "seamless" needs a daemon stop | |
| S4 | Android: deep link + scanner + auto-pair + immediate connect + remembered address | Removes typing on the phone | |
| S5 | Android: `NsdDiscovery` (advertise + browse), multicast lock, network-change re-browse | Auto-reconnect to remembered devices | |
| S6 | Android: diagnostics log file + debug broadcasts (`DUMP`, `PAIR`) | Debuggable over adb | |
| S7 | Reliability: Android 15 `dataSync` timeout handling, stop/start race, `watch()` + foreground-aware polling | Prevents silent death | |
| S8 | Sensitive-clip flag plumbed through `ClipboardAdapter` (`EXTRA_IS_SENSITIVE`, API 33+) | Password-manager copies must not sync | |
| S9 | Wi-Fi socket binding (`requestNetwork` + `bindSocket`) for hotspots without internet | Plan §8 | |
| S10 | Nearby-pair list (browse a pairing advert, tap, type nothing but confirm) | Camera-less fallback | |

## Wireless-adb test runbook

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
