# Testing Qlipbod on your Android phone (wireless adb)

Everything needed to run the seamless-pairing tests end to end: set up, connect, pair, what you should see, what to
do when it does not work, and what to send back. The design and priorities are in `docs/seamless-sync-plan.md`.

## 0. What you need

- Linux computer and the phone on the **same Wi-Fi** (a phone hotspot also works; see T8 if tests fail on a router).
- Android platform-tools (`adb`) on the computer, Java 21, and the Android SDK (`ANDROID_HOME` set) to build the app.
- Phone: Android 11+ for wireless debugging (your Android 13 phone qualifies); Google Play services for the QR scanner.
- Firewall on the computer: allow TCP 4343 (sync), TCP 4344 (pairing) and UDP 5353 (mDNS). With ufw:
  `sudo ufw allow 4343/tcp && sudo ufw allow 4344/tcp && sudo ufw allow 5353/udp`

## 1. One-time setup

```bash
git fetch && git checkout seamless-pairing
./gradlew :linux-app:installDist
# Rebuild after every pull: a stale build/install makes `pair --listen` ignore a running daemon.
# The CLI is built to linux-app/build/install/linux-app/bin/linux-app. Give it the name used in this guide:
alias qlipbod="$PWD/linux-app/build/install/linux-app/bin/linux-app"
qlipbod doctor      # lists missing prerequisites (xclip, multicast, ...)
```

Wireless adb (phone: Settings > Developer options > Wireless debugging):

```bash
adb pair <phone-ip>:<pairing-port>      # "Pair device with pairing code"; type the 6-digit code shown on the phone
adb connect <phone-ip>:<port>           # the IP and port shown on the main Wireless debugging screen
adb devices -l                          # must list the phone as "device"
export ANDROID_SERIAL=<phone-ip>:<port> # only needed when several devices are attached
```

If `adb` is not on your PATH (for example `~/Android/Sdk/platform-tools/adb`), run `export ADB=~/Android/Sdk/platform-tools/adb`;
the script honours it.

Build and install the app, then check it:

```bash
scripts/adb/qlipbod-adb.sh install      # gradle installDebug + starts the foreground service
scripts/adb/qlipbod-adb.sh status       # expect: android 13, app version, a pid, a ServiceRecord, wifi ip
```

First launch on the phone: allow notifications, turn on the app's copy listening (accessibility) once, and exempt the app
from battery optimization (otherwise T9 can fail). `status` shows whether the exemption is set.

## 2. Pair (pick one way)

Leave the daemon running in one terminal: `qlipbod start`. Then, in a second terminal:

**A. Scan (default).** `qlipbod pair --listen` prints a QR code, a `qlipbod://pair?...` link and
`pairing on <your IPs> port 4344; waiting for the phone...`. In the app tap **Scan QR to pair**.

**B. No taps, over adb (debug build).** Copy the printed link and run
`scripts/adb/qlipbod-adb.sh pair '<link>'` (keep the quotes).

**C. No camera.** `qlipbod pair --listen --no-qr` prints `pairing port 4344; PIN 123456; one attempt...`. In the app tap
**No camera? Pair with a nearby computer (PIN)**, choose your computer, type the PIN.

The link and QR contain a one-time secret valid for 120 seconds. Do not paste them anywhere.

## 3. What you should see

On success the desktop terminal prints `paired with <device-id> (<fingerprint>); the phone connects on its own`, and the
daemon terminal prints `qlipbod: pairing window open on port 4344 ...` and then `qlipbod: paired with ...`.
The phone shows `paired <name>; connecting`, and `qlipbod status` on the computer lists the phone as connected.

Phone log (`scripts/adb/qlipbod-adb.sh logs`), roughly in this order:

| Line | Meaning |
| --- | --- |
| `service:start`, `service:remembered`, `service:listening` | App and service came up; it knows its sync port |
| `nsd:registered` | The phone is advertising itself on the network |
| `net:bind-wifi bound=true` | Sockets pinned to Wi-Fi |
| `pair:start` then `pair:ok` | Scan/link pairing worked (`pair:failed <reason>` otherwise) |
| `conn:dial` | First connection attempt right after pairing |
| `nsd:found` then `nsd:resolved` then `conn:discovered-paired` | Reconnect via mDNS, as after a restart |
| `conn:dial-failed address=...` | A remembered address did not answer (harmless if mDNS then connects) |

## 4. Tests to run, in order

| ID | Action | Expect |
| --- | --- | --- |
| T1 | Pair with A or B | Success lines above |
| T2 | Copy text on the computer | Same text can be pasted on the phone within about a second |
| T3 | Copy text on the phone (app focused or copy listening on) | It arrives on the computer clipboard |
| T4 | Stop and restart `qlipbod start` | Reconnects by itself within about 30 s, no taps |
| T5 | Phone Wi-Fi off, then on | Reconnects by itself (`net:available changed`, `nsd:restart`) |
| T6 | `scripts/adb/qlipbod-adb.sh restart-service` | App is force-stopped and reopened (new pid), service returns and reconnects |
| T7 | Run `pair --listen`, wait 2+ minutes, then scan | Rejected as expired; nothing trusted |
| T8 | Router blocks multicast or isolates clients | Falls back to the last address (`conn:dial` lines) |
| T9 | Screen off 10 minutes | `status` still shows the service; still connected |
| T10 | Method C | Paired, then connects by itself |
| T11 | Join a Wi-Fi with no internet, mobile data on | T2/T3 still work; `net:bind-wifi` present |
| T12 | Copy a password from a password manager on the phone | It does NOT appear on the computer (default) |
| T13 | Phone: Manage paired computers, tap the computer, Forget | Connection drops and syncing stops (`pair:unpaired`) |
| T14 | Phone: turn on "Also sync passwords..." (confirm), copy a password; then turn it off | Syncs while on, stays local when off |
| T15 | Linux: copy from KeePassXC; then `qlipbod settings sync-sensitive on`, copy again, then `off` | Stays local; syncs; stays local again (`qlipbod status` shows the state) |
| T16 | Reboot the paired phone, do not open the app | Service starts by itself and reconnects (`service:start` after boot) |
| T17 | Suspend the laptop 2+ minutes while connected, then resume | Reconnects within about a minute |
| T18 | Move the laptop to another Wi-Fi, or unplug Ethernet | Phone finds it again within about a minute |
| T19 | `pair --listen`, Ctrl-C, run it again at once | Second QR appears immediately |
| T20 | Rotate the phone with a dialog open | Dialog stays, no crash |
| T21 | Tap "Keep running in the background" | Android asks; the status line turns to "allowed" |

## 5. When something fails

| Symptom | Likely cause and next step |
| --- | --- |
| `adb devices` shows nothing or `offline` | Re-run `adb connect`; wireless debugging port changes after toggling it |
| Pairing says `could not connect` | Wrong network, or firewall blocks TCP 4344; check the IPs printed by `pair --listen` |
| Pairing works but never connects | UDP 5353 blocked or client isolation; check `nsd:found`; see T8; `qlipbod doctor` |
| `pair: the running daemon did not answer` | The daemon is an older build; restart it from this branch |
| `pair:fingerprint-mismatch` | The link and the answering device differ; nothing was trusted. Re-run `pair --listen` |
| Service disappears after a while | Battery optimization; run `status` and exempt the app |
| Scan button fails | Google Play services missing or outdated; use B or C |

## 6. Sending results back

```bash
scripts/adb/qlipbod-adb.sh collect           # writes diagnostics/<timestamp>/, redacted
scripts/adb/qlipbod-adb.sh collect --push    # also pushes it to the `diagnostics` branch
```

It gathers the phone's app log, filtered logcat, versions, service and battery state, and the desktop's `status`, `doctor`
and journal. Pairing secrets, public IPs, MAC addresses and SSIDs are removed, and nothing is written if a secret survives.
The repository is public, so look through the folder first. Then tell me the folder name and which test IDs failed
(or paste the files into the chat).
