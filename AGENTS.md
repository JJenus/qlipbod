# AGENTS.md

Kotlin Multiplatform LAN clipboard sync (`qlipbod`): Linux daemon + a `sync-core` engine designed to be reused by a future Android app. Design authority is `clipboard-sync-plan.md`; code cites its sections (`§4` trust, `§5` auto-connect, `§7` protocol, `§8` packaging, `§13` runtime/persistence, `§14` browser companion) in KDoc — do the same for new code and update the plan if you change a decision.

The README is accurate about *behavior*; trust this file for *layout and commands*. The one thing the README cannot tell you is whether the current working tree is green — run a module's tests before believing any count in either document.

## Commands

```bash
./gradlew :sync-core:jvmTest     # runs commonTest AND jvmTest (commonTest is a parent of jvmTest)
./gradlew :linux-app:test
./gradlew build                  # assembles, tests, and enforces the 80% line-coverage gate per module
./gradlew :sync-core:jvmTest --tests "dev.qlipbod.sync.engine.EngineTest"   # single test/class
./gradlew :linux-app:test --tests "dev.qlipbod.app.linux.cli.CliParserTest"
./gradlew :linux-app:run --args="help"          # real CLI (needs xclip / X display for `start`)
./gradlew :linux-app:installDist                # → build/install/linux-app/bin/linux-app
./gradlew :sync-core:coverageReport :linux-app:jacocoTestReport   # HTML/XML reports
```

There is no `gradle` on PATH — use `./gradlew` (wrapper downloads its distribution; `--offline` works once cached). Gradle 9.7.1, Kotlin 2.4.20, `jvmToolchain(21)` in both modules. `.github/workflows/build.yml` exists now, but there is still no lint/format/static-analysis plugin: the only gates are compile + test + Jacoco line coverage.

Coverage reports land at `sync-core/build/reports/jacoco/coverageReport/` (named `coverageReport.html/.xml`) and `linux-app/build/reports/jacoco/test/`. The core report deliberately merges `:linux-app:test` execution data — the daemon/TLS integration suite lives in `linux-app` but exercises `sync-core`, so core-only execution data would wrongly report that code as untested.

## Layout

- `sync-core/src/commonMain` — pure Kotlin, shared with Android: crypto, identity, trust, history, protocol/framing, pairing, engine, discovery contracts, `QlipbodDefaults`.
- `sync-core/src/jvmMain` — JVM-only: `JmDnsDiscovery` (JmDNS). Depends on `jvmAndAndroidMain`.
- `sync-core/src/jvmAndAndroidMain` — declared source set (`dependsOn(commonMain)`, BouncyCastle here): `SyncDaemon`, `PeerConnection`, `AutoConnect`, `DaemonRuntime`, `ClipboardAdapter`, `GeneratedIdentity`, `FileIdentityStorage`, `JsonStores`, `StateQuarantine`, `SecureFiles`, `StateDirectoryLock`, `TcpMessageChannel`, `PairingTransport`.
- `linux-app/src/main` — CLI + platform bindings + browser companion: `cli/` (parser, `QlipbodCli`, `MainKt`), `clipboard/` (`XClipClipboard`, `WlClipboard`, `XFixesWatch`, `ClipboardProcess`, `LinuxClipboard`), `web/` (`BrowserCompanion`, `BrowserTls`, `BrowserAccess`, `BrowserQr`), bundled UI in `src/main/resources/web`.
- `linux-app/src/test` — CLI journeys, daemon/stream/reconnect integration, clipboard tests, browser tests, and the shared fakes.
- `linux-app/packaging` — systemd `--user` unit + NetworkManager dispatcher script.

Composition root is `QlipbodCli.buildRuntime` (load state → `SyncDaemon` → `DaemonRuntime`, optional `BrowserCompanion`); `QlipbodPlatform` is the only seam for clipboard/discovery. `Main.kt` is the only place that touches real JmDNS and `xclip`/`wl-paste`.

Two dependency coordinates must stay in sync by hand: `org.jmdns:jmdns:3.6.3` is declared in both `sync-core` (`jvmMain`) and `linux-app`, and BouncyCastle `1.86` appears in `sync-core` (`jvmAndAndroidMain`) and `linux-app`. Browser TLS keys are never the native peer identity keys.

## Wire invariants — treat as fixed

- Protocol is **v2**: pinned mutual TLS with proof of private-key possession, no plaintext fallback. `PROTOCOL_VERSION` is bumped only on wire-breaking changes; v1 peers cannot interoperate.
- Pairing is BouncyCastle NIST-3072 J-PAKE with mandatory key confirmation; a short PIN is never used directly as a wire MAC key.
- `ClipboardService`: type `_clipsync._tcp.local.`, TXT keys `label`/`ver`/`fp`.
- `QlipbodDefaults`: sync `4343`, pairing `4344` — asserted by `QlipbodDefaultsTest`; change the constant, both call sites, and the test together.
- One framing definition: `FrameCodec` (4-byte big-endian length + UTF-8 JSON, 1 MB cap) is shared by events, the certificate handshake, and pairing via `FrameRead`/`HandshakeRead`. Do not introduce a second framing.
- Trust is the **fingerprint** only. Advertised presence/fingerprint is a hint; the mutual-cert handshake is the verdict. Never dial an unpaired device (`classifyDiscovery` + `AutoConnect` enforce this; `DiscoverConnectFlowTest` covers a lying advertisement).
- Crypto in `commonMain` is hand-rolled SHA-256/HMAC so it is byte-identical across platforms — don't reach for JCA or a platform digest there.
- Ordering is Lamport `(sequence, origin)`; sequences are monotonic per device, never wall-clock. Conflict is LWW by `(origin, sequence)` and the losing clip is kept; history capacity 50, deduped by `(origin, sequence)`. `winner.json` persists only the winning ordering key.
- `SyncEngine` is **not** internally synchronized: one poll thread plus one reader thread per connection is the intended shape, entering the daemon's ownership boundary.
- Sensitive-flagged and over-limit clips are excluded by the engine, including incoming events. Pause blocks local sends and remote applies.

## Testing conventions

- Workflow is TDD red → green, one commit per slice. Every commit message ends with the suite count, e.g. `sync-core + linux-app: … (TDD green, 131 core + 126 Linux)`. Keep that, and update the hard-coded counts here and in the README (status table + "Test surface"/verification section) when the suite changes.
- Test names are backticked sentences describing behavior. KDoc explains *why*, not what.
- Shared fakes: `sync-core/src/commonTest/.../TestSupport.kt` (`TestIdentity`, `InMemoryTrustStorage`/`InMemoryHistoryStorage`, `RecordingListener`) and `linux-app/src/test/.../daemon/TestFakes.kt` + `StreamTestSupport.kt` (`FakeClipboard`, `FakeDiscovery`, `ThrowingClipboard`, `trustFor`, `wireIdentity`/`wireTrust`/`newWireDaemon`, `link`, `await`). `FakePlatform` is private to `QlipbodCliTest`. Reuse these instead of writing new ones.
- `TestIdentity` has fake `certDer` bytes — it cannot complete a handshake. Use `GeneratedIdentity.generate()` (`wireIdentity` / `newWireDaemon` / `wireTrust`) for anything wire-level.
- Always bind `port = 0` and read `localPort` / `DaemonRuntime.boundPort`; never hardcode 4343 in a test.
- Wait with the `await(timeoutMs) { condition }` helper rather than sleeps.
- Two tests self-skip via `org.junit.Assume.assumeTrue` and therefore do **not** fail when unusable: `XClipClipboardTest` (xclip + X display) and `JmDnsDiscoveryTest` (multicast). Always report the skip count — a green run with skips is not proof they executed.
- `QlipbodState` loads trust/history in constructors, so a hand-written zero-byte `trust.json` is already "corrupt": use `JsonTrustStorage(file).save(...)` to seed valid state in tests.
- Loopback sockets plus RSA keygen make the daemon suite non-trivial; run the whole module before claiming green.

## Runtime gotchas

- State lives in `--data-dir` (default `~/.local/share/qlipbod`): `device-id`, `identity-key.der`, `identity-cert.der`, `trust.json`, `history.json`, `sequence`, `winner.json`, `paused`, `sync-policy`, `runtime.lock`, `runtime-status.json` (live heartbeat) and `web/` (browser CA/leaf keystore). The fingerprint — and therefore every pairing — survives restarts; deleting the dir un-pairs the device. `StateDirectoryLock` gives the directory one exclusive owner, so stop the daemon before `pair`/`unpair`.
- Corrupt `trust.json`/`history.json` boots as an empty store, but `StateQuarantine` first moves the file to `<name>.corrupt-<epoch>` and the CLI reports it (`status`/`devices`/`doctor`). Never "fix" a quarantine by deleting the copy. Reasons deliberately carry only the exception class, not clip content.
- Live state is a published heartbeat, not a query: `status` is a separate process, so it claims connections only when `StateDirectoryLock.isHeld` is true *and* `runtime-status.json` is younger than `LiveStatus.STALE_AFTER_MS` (15s, three 5s heartbeats). Never loosen that to "file exists" — a SIGKILLed daemon leaves one behind. `LiveStatus`/`LiveConnection` must stay payload-free; a clean shutdown deletes the file. `LiveConnection.lastActivityEpochMillis` is wall-clock display state (send accepted / receive applied) and must never feed ordering. Probing the lock must stay read-only (`isHeld` never creates the directory).
- Corrupt identity or `winner.json` fails explicitly rather than silently resetting; missing identity is generated once. Identity corruption must not be downgraded to auto-regeneration — that would orphan pairings.
- JmDNS threads are non-daemon, so the owner must `close()` the JmDNS instance or the JVM won't exit; `QlipbodCli`/`Main.kt` and the CLI's stdout flush are deliberate. Any new JmDNS usage must be closed on the shutdown path.
- When mDNS is unavailable the CLI degrades to `NoopDiscovery` and keeps polling/accepting; `qlipbod start --connect HOST[:PORT]` is the add-by-IP fallback (plan §9).
- Clipboard sync is X11 **CLIPBOARD** only via `xclip` (never PRIMARY) with XFixes event notifications and a bounded polling fallback; Wayland uses `wl-paste`/`wl-copy` and does not secretly monitor Xwayland.
- `--web` is off by default and loopback-only. Non-loopback needs `browser-init --host …` TLS material plus an explicitly trusted CA; there is no plaintext LAN fallback and CA trust/firewall changes are never automatic.
- Deploy as a per-user `systemd --user` service; it touches the user's X11 clipboard, so never run it as root.
