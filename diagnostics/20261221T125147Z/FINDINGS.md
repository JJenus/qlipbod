# Device-test findings — 2026-12-21 (WAT, snapshot 20261221T125147Z)

Branch: `seamless-pairing` rebased onto upstream `20b30ae` (includes the heartbeat/dead-peer
and CI diagnostics commits). The device-test run started at `ac57c09`; the T12 probe fix
(`e2525b3`) and the two unrelated test fixes (`dcaba63`, `d50f074`) were rebuilt and
installed on the phone during the run, and the current tree is `2ead538`.

Device matrix: Samsung SM-A326U (Galaxy A32 5G), Android 13 / SDK 33, app 0.1.0 debug.
Desktop: Linux, sync port 4343, LAN IP 192.168.0.5; phone 192.168.0.3.
State directory was fresh after reinstall; phone identity `a6fffc1b…` / fingerprint
`b67a696a…`; desktop identity `eff67c52…`.

## Test results

| Test | Result | Evidence |
| --- | --- | --- |
| T1 Pair (link over adb) | PASS | `pair:start` → `pair:ok fp=eff67c52d6d5 address=192.168.0.5:4343` → `conn:dial`; connected in ~1 s. |
| T2 Desktop → phone | PASS | Phone `status=received clip`; desktop daemon `sent`; verified again after Wi-Fi toggle. |
| T3 Phone → desktop | PARTIAL / unreliable | Automatic copy only fires for click events that expose a `copy` label. Verified successful copies: Notes (probe `text=9`, `seq=40`, 266 ms) and Brave (109 chars, `seq=41`, 165 ms). WhatsApp received-message copy also auto-synced per user observation, but WhatsApp own sent-message copy did not; TikTok and native selection popup menus (select/copy actions) did not. Manual sync works from the opened app. Earlier failure at 13:29: probe fired but read the previous 8-char clip from the last desktop sync, so the new text was treated as unchanged. Debug COPY action is not part of the real copy path. |
| T4 Daemon restart | PASS | Phone reconnected via mDNS 7 s after `qlipbod start` restart (`nsd:found` → `nsd:resolved` → `conn:discovered-paired`). |
| T5 Phone Wi-Fi off/on | FAIL (recovery timing) | Network transitions and sync work after reconnect, but reconnect stalled ~87 s; desktop still reported the old connection, and the first post-toggle desktop clip was lost. Second test succeeded both ways. |
| T6 `restart-service` | PASS | Script force-stopped/reopened the app; pid 14404 → 18469; foreground service returned and reconnected in 4 s. After reinstall pid 27766 also reconnected in ~1 s. |
| T7 Expired pairing link | PASS | Phone `pair:expired`; daemon printed `nothing was trusted`; trust store unchanged (3 entries). |
| T8 Router multicast block / client isolation | NOT RUN | Needs router-side multicast block or client isolation. |
| T9 Screen off 10 minutes | PASS | Screen off for 10 min; daemon still connected. |
| T10 Method C (nearby + PIN) | PASS | Nearby list showed `2439d034… (192.168.0.5)`; PIN accepted (`pair:ok fp=eff67c52d6d5 via=pin`); paired and connected. |
| T11 Wi-Fi without internet, mobile data on | NOT RUN | Needs a no-internet Wi-Fi network with mobile data enabled. |
| T12 Password-manager copy | PASS | Dummy sensitive-flagged password copied from Brave password manager. Credential UI `ConfirmDeviceCredentialActivity`/biometrics appeared, then the v2 probe waited for it to close plus a 3 s quiet settle and read `text=15 sensitive=true gated=true`; the clip was skipped. Desktop daemon received nothing after `seq=47` and desktop clipboard stayed byte-identical (`bytes=37`, sha256 `494ebf6b1b96d055…`). Caveat: `qlipbod-adb.sh dump` still showed `status=received clip` rather than a skip message, so skip status text on the phone UI is not proven — exclusion itself is proven at the probe/daemon/desktop level. |

Local JVM suites after the fixes in this run (including upstream heartbeat/AutoConnect tests):
`:sync-core:jvmTest` **131 tests**, `:linux-app:test` **126 tests**,
`:android-app:testDebugUnitTest` **5 tests** — 0 failures, 0 errors, 0 skips. Full
`./gradlew build --offline` passed (Android build/lint/tests and 80% line-coverage gates;
94.6% core, 89.3% Linux).

## Fixed bugs verified on device

- **Bug 1 — mDNS/JmDNS loop or OOM on desktop:** not reproduced. After 50+ minutes with
  pairing windows, mDNS discovery, Wi-Fi churn, reconnects and restarts, daemon RSS was
  ~214 MB, JmDNS thread parked, GC CPU minimal (~15 ms), 0 OOMs.
- **Bug 2 — IPv6-only mDNS advertisement:** fixed. `_clipsync._tcp` and
  `_clipsync-pair._tcp` advertise `192.168.0.5` / `192-168-0-5.local`; phone logs
  `nsd:resolved address=192.168.0.5:4343` and connects.
- **Bug 3 — `qlipbod-adb.sh restart-service` did not restart:** fixed; force-stops and
  reopens through the activity and the pid changes.
- **Bug 4 — credential probe raced the password fill (fixed in `e2525b3`):** the first fix
  launched the probe as soon as the credential window closed, and the probe stole focus before
  Brave resumed and wrote the dummy password, so it read stale text. v2 detects credential/
  biometric windows via accessibility windows, waits for them to close plus a 3 s quiet settle,
  and probes only then. A password-labelled copy click with no credential prompt within 2.5 s
  is dropped. Probe captures `EXTRA_IS_SENSITIVE` while focused and skips credential-gated
  non-sensitive clips without changing status.

Also fixed two unrelated build failures exposed during the run: `TestFakes`' broken
`allowSensitive`/heartbeat parameter wiring (`dcaba63`) and `JmDnsDiscoveryTest` picking up
the real phone's LAN advertisement instead of its own server (`d50f074`).

## Findings still open

### 1. Phone copy probe can miss or read stale content

User observation (2026-12-21, WAT):

- WhatsApp **received-message** copy auto-synced and briefly opened the Qlipbod probe; WhatsApp
  **own sent-message** copy did not.
- TikTok copies did not auto-sync (copy lives behind a dropdown/advanced popup menu/modal).
- Other apps using the native selection popup menu (select, copy, other actions) did not
  auto-sync. The working WhatsApp case had the copy icon in the same app view.

This matches the code/log evidence: only `TYPE_VIEW_CLICKED`/`TYPE_VIEW_CONTEXT_CLICKED`
events whose text/content-description matches the hard-coded `copy` label list launch the
focus probe. Android 10+ denies background clipboard reads and listener data, so missed
events are silently dropped; the newly built diagnostic instrumentation confirms clicks
arriving with `copyUi=false`. A working trigger needs to cover overlay/popup copy menus
(and/or detect the system clipboard preview) and re-read after the probe window actually
has focus, while still skipping sensitive clips.

Real accessibility copy path (the README marked it as unproven):

- At 13:38 a copy from Notes worked end-to-end: `copy event from copy ui; launching probe`,
  probe read 9 chars, daemon received it and desktop clipboard changed.
- At 13:51 a 109-char copy from Brave worked end-to-end (probe read 109 chars, daemon
  received `seq=41`, desktop clipboard changed).
- At 13:29 the probe fired from the Messages copy UI but read only 8 chars — the text
  already on the clipboard from the last desktop sync — instead of the newly copied
  message. `SyncDaemon.poll()` then correctly ignored it because `value == lastSeen`, and
  the phone status showed `copy observed` without sending. Re-copying that message after
  the rebuild succeeded.
- During the second copy attempt, the new click diagnostics showed click events from
  launcher and Brave that did not match the `copy` label filter, and the probe was not
  launched until the matching Brave copy button click. This suggests some copy UIs
  (notably selection toolbars/menu items) may not expose a `Copy`-labelled click event,
  or may fire before the clipboard is updated. The clipboard-change listener cannot
  compensate on Android 10+ because unfocused apps do not get clipboard data.

Next steps if this reproduces:

- Prefer reading after the probe window actually gains focus, and/or read again shortly
  after the first read if the clip still matches the daemon's last-seen value.
- Broaden copy-event detection (e.g., inspect `viewIdResourceName`/source metadata for
  platform copy actions) without probing on every click.

The diagnostics built in `ac57c09` log click package/type/label lengths, probe suppression
reasons, debounce skips, probe launch failures and probe text length — never clipboard
content.

### 2. T5 reconnect stall after Wi-Fi toggle

At 12:56:24 and 12:56:30 dial attempts failed with `SocketTimeoutException` while the
desktop still listed the old connection as connected (1018 s). Setting the desktop
clipboard at 12:57:54 caused the daemon to notice the stale socket and close it; the
phone connected 3 s later, but the first post-toggle desktop clip was lost. A second
copy then worked. Likely tied to `SyncDaemon.attach` preferring an existing `preferred`
connection whose socket is idle with no keepalive/read timeout. Needs repeatability
testing after user toggles Wi-Fi again.

## Diagnostics in this folder

- `device.txt`, `service.txt`, `accessibility.txt`, `battery-exemption.txt` — phone state
- `app.log`, `app.log.1`, `app-logcat.txt`, `probe-logcat.txt`, `logcat.txt` — phone logs
- `desktop-status.txt`, `desktop-doctor.txt`, `desktop-runtime-status.json`,
  `desktop-journal.txt`, `desktop-daemon-tail.txt` — desktop state/logs

No clipboard content, pairing secrets, public IPs, MACs or SSIDs are included.
