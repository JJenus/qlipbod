# Android device test run — findings and observations

- Date: 2026-12-20
- Repo commit: `fa2dcec` (`seamless-pairing`, working tree otherwise clean)
- Phone: Samsung SM-A326U (Galaxy A32 5G), Android 13 (SDK 33)
- App: `dev.qlipbod.app.android` debug build, versionName `0.1.0`, versionCode 1, installed 14:56 local
- Desktop: Linux, Java 21 (Temurin), `wlo1` 192.168.0.5; phone 192.168.0.2
- Connection: wireless adb over Wi-Fi; test guide `docs/android-device-testing.md`

## Setup observations

1. **adb was not on `PATH` and `ANDROID_HOME` was unset.**
   adb lives at `~/Android/Sdk/platform-tools/adb`. Scripts honour `ADB` and `ANDROID_SERIAL`; I ran with
   `PATH="$HOME/Android/Sdk/platform-tools:$PATH"` and `ADB=…/platform-tools/adb`.

2. **Initial wireless adb connect was rejected** (`failed to connect to 192.168.0.2:37045`; TLS handshake
   closed by the phone). Re-pairing with a fresh pairing code fixed it. The phone's first pairing from an
   earlier session was gone.

3. **`linux-app` `installDist` output on disk was stale** (built Dec 19, before the daemon-hosted pairing
   commits). `qlipbod pair --listen` with the daemon running failed with
   `qlipbod: data directory is in use or cannot be locked`, because the old CLI tried to acquire the state
   lock itself instead of asking the daemon. Rebuilding `./gradlew :linux-app:installDist` fixed it. The guide
   does list `installDist` in one-time setup; just noting that a stale `build/install` looks like a bug.

4. **`qlipbod-adb.sh install` exits non-zero after installing the APK.**
   Its `am start-foreground-service -n dev.qlipbod.app.android/.SyncService` step is refused:
   `Error: Requires permission not exported from uid 10489` (the service is `android:exported="false"`).
   The APK installs fine; the service does not start from the script. Launching `MainActivity`
   (`am start -n dev.qlipbod.app.android/.MainActivity`) starts it (it calls `SyncService.start`), and the
   app then ran as a foreground service (`isForeground=true`, id 4343).

5. Notification permission (`POST_NOTIFICATIONS`) and battery exemption were granted via adb for testing
   (`pm grant …`, `dumpsys deviceidle whitelist +dev.qlipbod.app.android`).

6. Fast build note: `dl.google.com` DNS was briefly unavailable; after it came back the build succeeded with
   `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true` (only IPv6 answers were failing).

## Test results (T1–T12)

| ID | Result | Notes / evidence |
| --- | --- | --- |
| T1 | PASS | Method B (link over adb). Phone: `pair:start`, `pair:ok fp=eff67c52d6d5 address=192.168.0.5:4343`, `conn:dial`. Desktop: `paired with 5e657df5… (243e1d5f…)`; `status` shows 1 connected. |
| T2 | PASS | Desktop clipboard → phone. Phone dump showed `status=received`; daemon status showed `sent`. |
| T3 | PASS | Phone → desktop. App focused; text entered in the app's own field, selected, **Copy** tapped. Desktop clipboard updated to the exact text. |
| T4 | PASS (remembered address) | Daemon stopped/restarted; phone reconnected in ~11 s via the remembered `192.168.0.5:4343`. **mDNS path did not work**: phone logged `nsd:found` then `nsd:skip-non-ipv4`; never `conn:discovered-paired` (see Bug 2). |
| T5 | PARTIAL / blocked by Bug 1 | Phone side behaved correctly: `net:unbind-wifi` → `net:lost` (15:04:14), then `net:bind-wifi bound=true`, `net:available changed`, `nsd:restart`, `nsd:unregistered`, `nsd:browse-started`, `nsd:registered` (15:04:18–20). Reconnect attempts then failed with `HandshakeException` because the **desktop daemon was OOM/thrashing** (Bug 1). After killing and restarting the daemon, the phone reconnected in ~32 s. Wireless debugging also stopped advertising after the Wi-Fi toggle and had to be toggled/reopened on the phone. |
| T6 | FAIL (script) | `qlipbod-adb.sh restart-service` prints `Error stopping service` then `Requires permission not exported from uid 10489`; the service was **not** restarted (same connection stayed up). Equivalent test with `am force-stop dev.qlipbod.app.android` followed by launching `MainActivity` worked: new service pid, reconnected in ~8 s. |
| T7 | PASS | Opened `pair --listen`, waited 125 s, then sent the expired link via adb. Phone: `pair:start` → `pair:expired` (15:12:02). Daemon: `pairing window expired; nothing was trusted`. Trust store still had the same 2 entries. |
| T8 | NOT RUN | Needs router multicast blocking / client isolation. |
| T9 | NOT RUN | Needs 10 min screen-off soak. |
| T10 | BLOCKED (Bug 2) | `pair --listen --no-qr` (PIN 391080 / 489883) ran normally, but the phone's "Computers ready to pair" dialog was **empty**. avahi-browse confirmed the desktop advertises `_clipsync-pair._tcp` only with an IPv6 link-local address (see Bug 2). Manual host/port/PIN fallback was not completed (window expired while fighting the UI; the phone also lost foreground focus during adb UI automation). |
| T11 | NOT RUN | Needs a no-internet Wi-Fi network; cannot change phone network from here. |
| T12 | NOT RUN | Needs a password manager copy (sensitive flag), manual on-phone action. |

## Bug 1 (severe): JmDNS TXT-retry busy loop exhausts the desktop heap

`sync-core/src/jvmMain/kotlin/dev/qlipbod/sync/discovery/JmDnsDiscovery.kt:71`
(`serviceResolved` → `jmdns.requestServiceInfo(event.type, event.name, true)` when TXT is empty) re-enters
JmDNS resolution from inside the `serviceResolved` callback. Under mDNS churn (observed while the phone
re-registered around the Wi-Fi toggle, and recurring on a fresh daemon without another phone toggle) this
becomes an endless `requestServiceInfo → cleanCache → updateRecord → ServiceInfoImpl.updateRecord →
serviceResolved` loop.

Evidence from `jstack` on the daemon:
- `"JmDNS pool-1-thread-1"` RUNNABLE in `ServiceInfoImpl.getQualifiedName` / `ServiceInfoImpl.handleExpiredRecord`,
  reached via `JmDNSImpl.requestServiceInfo ← JmDnsDiscovery$browse$adapter$1.serviceResolved(JmDnsDiscovery.kt:71)`.
- CPU: JmDNS thread 31–99 s; G1 GC threads ~200–270 s CPU each.
- RSS: ~2.1–2.2 GB (JVM default heap on this 7.6 GB machine), heap effectively full; GC thrashing.
- `OutOfMemoryError: Java heap space` in `qlipbod-poll`, `SocketListener(fe80-0-0-0-739e-7262-4bec-c851-wlo1.local.)`,
  and `JmDNS(…).Timer` threads (first daemon only; the fresh daemon showed the same loop/CPU/GC before OOM lines).
- Behaviour while thrashing: daemon process stayed alive and heartbeat continued, but phone handshakes failed
  with `HandshakeException`, and `SIGTERM` did not stop the daemon within 5 s (needed `SIGKILL`).
- Reproduced twice:
  1. Daemon started ~15:03, OOM during T5 (~15:05–15:08).
  2. Fresh daemon started 15:09, back to ~2.14 GB RSS and same jstack loop by 15:15 (~6.5 min).

Suspected trigger: resolving an advertised service without TXT (or JmDNS DATA_PENDING resolutions); the
`noTxtResolves` bound (`MAX_NO_TXT_RESOLVES = 5`) does not prevent the loop because each
`requestServiceInfo` call synchronously re-drives `serviceResolved`.

Suggested follow-up (not implemented here): do not call `requestServiceInfo` recursively from inside
`serviceResolved` (defer/schedule it, or drop the empty-TXT result after bounded retries), and add a test
with a TXT-less/partial mDNS record. Also consider isolating JmDNS behind a single-thread executor so a
misbehaving resolver cannot pin GC.

## Bug 2: Desktop mDNS advertisements contain only an IPv6 link-local address

`avahi-browse -rt` on the desktop while the daemon ran showed:

```
Clipsync-2439d0349fcc14b3f9c597a2149260f7  _clipsync._tcp       local
  hostname = [fe80-0-0-0-739e-7262-4bec-c851-wlo1.local]
  address  = [fe80::739e:7262:4bec:c851]
  txt      = ["fp=eff67c52…" "ver=2" "label=2439d0349fcc14b3f9c597a2149260f7"]
```

and the same for `_clipsync-pair._tcp` during `pair --listen --no-qr`. There was no IPv4 record for the
desktop's service. (The phone's own advertisement `Clipsync-5e657df5…` did have both IPv4 and IPv6.)

Consequences seen on the phone:
- `nsd:found name=Clipsync-2439…` followed immediately by `nsd:skip-non-ipv4 name=Clipsync-2439…`
  (repeated during T4/T5/T6). mDNS discovery/reconnect of the desktop from the phone never works; the
  phone only reconnects via the last remembered IPv4 address (`conn:dial-failed … ConnectException` /
  `HandshakeException` until the daemon is healthy).
- T10 nearby-computers list is empty, so typed-PIN pairing via the phone's list cannot start.

Likely cause: `JmDNS.create()` on the desktop picked the link-local IPv6 interface address as its host
identity (see `linux-app/.../cli/Main.kt` `newDiscovery()` / `newPairingAdvertiser()` both use `JmDNS.create()`).
JmDNS should be created with the IPv4 address / interface, or the advertisement must include an A record for
the LAN IPv4 address.

## Bug 3: `scripts/adb/qlipbod-adb.sh` cannot start/stop the non-exported service on Android 13

`am start-foreground-service -n dev.qlipbod.app.android/.SyncService` and `am stopservice` are refused
from the shell uid:

```
Error stopping service
Error: Requires permission not exported from uid 10489
```

Affected commands:
- `install`: builds and installs the APK, then fails at starting the service (script exits non-zero before
  printing "installed; service started").
- `restart-service` (T6): prints `service restarted` even though nothing stopped or started.
- `pair` silently tolerates the failure (`|| true`).

Suggested follow-up: start the service through an exported entry point (`am start -n
dev.qlipbod.app.android/.MainActivity`), or expose a debug-only exported receiver/action (the debug
`DebugReceiver` already exists) for start/stop, and make `restart-service` verify that the pid changed.

## Other observations

- Phone log showed `nsd:registered name=Clipsync-5e657df5… (2) port=41373` after the service-restart /
  network-change tests: the phone re-registered an instance with a ` (2)` suffix, then `nsd:found`/`nsd:resolved`
  its own renamed service. It did not seem to break reconnect, but it is a clue for the mDNS churn that
  triggers Bug 1.
- After Wi-Fi toggle, wireless debugging stopped advertising `_adb-tls-connect._tcp` (adb devices empty)
  even though the phone answered ping; toggling/reopening Wireless debugging on the phone restored it
  (same IP, new port).
- Trust store had an older stale entry before this run:
  `314ea172c2f4159de27e70f6f85f412698826a6b028d4d27456e9896db06f5b2` (label `eff9d187…`) from a previous
  install, plus the new phone `243e1d5fa460…` (`5e657df5…`). The stale entry was left in place.
- The app's "Copy listening" appeared as enabled in the app UI ("Copy listening: on") and "Qlipbod copy sync"
  showed as an accessibility service in settings during the run; I did not explicitly enable it via adb
  (only via UI taps while probing T3/T10).
- At collection time (14:30 UTC) the desktop daemon was intentionally stopped after the second OOM repro, so
  `desktop-status.txt` says "daemon: not running; last heartbeat … (stale)". `app.log` ends with the phone
  repeatedly failing `conn:dial-failed address=192.168.0.5:4343 reason=ConnectException`, expected while the
  daemon is down.

## Files in this diagnostics folder

- `device.txt`, `app.log`, `app.log.1`, `logcat.txt`, `service.txt`, `battery-exemption.txt`
- `desktop-status.txt`, `desktop-doctor.txt`, `desktop-journal.txt`, `desktop-runtime-status.json`
- `FINDINGS.md` (this file)
