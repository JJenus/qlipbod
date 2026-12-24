# Protocol v2 hardening — verification evidence

Source: the repository audit and implementation request in this session; no separate
plan file. Design decisions are recorded in `clipboard-sync-plan.md` §§4, 6, 7, 8, 13.

## Journeys and TDD evidence

1. Restore the moved JVM/shared code so both modules compile.
2. Refuse certificate replay without a private key and encrypt clipboard traffic.
3. Pair using short human PINs without a passive offline-PIN-verification transcript.
4. Alternate copies indefinitely, retain concurrent losers, and survive restarts.
5. Use native clipboard notifications, bounded subprocess I/O, reconnect, and bounded handshakes.
6. Pause without leaking copies made while paused; recover corrupt identity explicitly.
7. Provide a real pairing responder and useful offline operational commands.

### Observed RED states

- Initial `:sync-core:jvmTest :linux-app:test` compiled production code after the
  source-set/import migration but failed test compilation for the intentionally missing
  persistent-clock and clipboard-watch APIs. No test execution was claimed here.
- After minimal APIs existed, `--continue` executed **88 core + 40 Linux** tests:
  **10 core and 3 Linux failures**. They reproduced ordering/clock, sensitive/invalid
  event handling, pairing replay/MAC ambiguity, missing PAKE initiation, unsupported
  protocol acceptance, identity corruption/permissions, certificate replay, missing
  watcher wiring, and stale echo suppression.
- Targeted runtime regressions executed **3 tests, all failed**: reconnect without
  rediscovery, a stalled handshake blocking a legitimate connection, and a user copy
  matching the previous local text being lost before the next poll.
- Operational CLI/identity validation tests reproduced **3 Linux + 1 core failures**.
- Privacy follow-up executed **92 core + 53 Linux**: two core failures (oversized local
  clip retained, permissive existing key permissions) and one Linux failure (paused
  content sent immediately on resume).
- Wayland process-contract tests first failed compilation for missing injectable
  command/watch seams, then passed after the adapter was made independently testable.
- Final restart/eviction regression failed compilation for the intentionally missing
  `WinnerStorage` API, then passed with a payload-free persistent ordering marker.

### Observed GREEN states

Full build/distribution/test command:

```bash
./gradlew build :linux-app:installDist :sync-core:coverageReport :linux-app:jacocoTestReport --offline --console=plain --continue
```

Result: **BUILD SUCCESSFUL**, including both 80% line-coverage verification tasks.

| Module | Test cases | Failures/errors | Skipped | Line coverage | Branch coverage |
| --- | ---: | ---: | ---: | ---: | ---: |
| sync-core | 97 | 0 | 1 | 88.8% (1050/1183) | 63.3% |
| linux-app | 58 | 0 | 0 | 84.5% (333/394) | 64.9% |

The skipped case was `JmDnsDiscoveryTest`'s real multicast advertisement/browser
round trip. It executed successfully in earlier runs in this session, but the latest
run skipped it: multicast reliability is **not** claimed. All three real X11 tests,
including native XFixes notification/shutdown, executed without skipping.
A clean offline build also passed before the final ordering-marker slice; no services
were installed or enabled on the host.

The core report merges `sync-core` and `linux-app` JaCoCo execution data because the
daemon/TLS integration tests live in Linux while exercising core classes. Generated
serialization classes are excluded from the core report; production companions and
handwritten classes are included. Branch coverage is reported honestly and does not
have an 80% gate. Line coverage is gated in both modules.

## Guarantees exercised

| Behavior | Tests |
| --- | --- |
| Certificate bytes alone cannot authenticate | `SyncDaemonStreamTest` certificate replay regression |
| Matching/mismatched PINs; PAKE starts before identity MACs | `PairingTransportTest` |
| CLI pairing responder pins both device IDs | `QlipbodCliTest` explicit listener/initiator journey |
| Hello/event origin cannot violate an existing ID binding | `HandshakeTest`, `EngineTest` |
| Later lower-ID copies win; genuine concurrent ties converge | `EngineTest` |
| Logical clock persists and observes received sequences | `SystemMonotonicClockTest`, `EngineTest` |
| Evicting a winner cannot reset ordering on restart; no extra payload retention | `EngineTest`, `JsonWinnerStorageTest` |
| Sensitive/invalid/oversized events do not reach history/apply | `EngineTest` |
| Old echoes expire and previous text can be copied again | `SyncDaemonTest` |
| Pause/resume and rapid policy generations reset the baseline | `SyncDaemonTest`, `QlipbodCliTest` |
| Native subscription lifecycle and real XFixes events | `EventClipboardTest`, `XClipClipboardTest` |
| Hung stdout/stdin cannot defeat a process deadline | `ClipboardProcessTest` |
| Wayland command contract and watcher lifecycle | `WlClipboardTest` (process fixtures, not compositor validation) |
| Reconnect without a second mDNS event | `ReconnectTest` |
| Stalled handshakes do not monopolize accept | `DaemonRuntimeTest` |
| Key corruption/mismatch fails; permissions hardened on load | `FileIdentityStorageTest` |
| Two processes cannot own one data directory concurrently | `StateDirectoryLockTest` |
| Real CLI help/doctor exit without discovery threads | `EntryPointTest` |
| Corrupt trust/history is kept as `.corrupt-<epoch>`, never overwritten or deleted | `JsonStoresTest` |
| A quarantined state file is reported at load and by `status`/`devices`/`doctor` | `QlipbodCliTest` |
| Live connections are claimed only with the owner lock plus a fresh heartbeat | `LiveStatusTest`, `SyncDaemonStreamTest` |
| Per-session connect/last-clip stamps follow real sends and receives, payload-free | `SyncDaemonStreamTest`, `QlipbodCliTest` |
| A stale/abandoned heartbeat is never presented as a connected peer list | `QlipbodCliTest` |

Installed-distribution `help` and `doctor` smoke commands also exited successfully.
`git diff --check` was clean. No standalone Kotlin lint/static-analysis gate is claimed.
`systemd-analyze --user verify` reported the expected missing `/opt/qlipbod/...`
launcher because the package is not installed there; a clean deployment is not verified.

## Review boundaries and follow-ups

- Manual code/security review checked TLS key proof and pinning, PAKE round/key
  confirmation/KDF framing, source-set wiring, clock persistence, ownership/locking,
  subprocess deadlines, shutdown, bounded queues, and payload-free production logging.
  This is not an independent cryptographic audit.
- Android UI/services/SDK target are not implemented. Real-device clipboard feasibility,
  hotspot routing and optional privileged integration remain separate milestones.
- No real Wayland/compositor test, clean-machine systemd deployment, sustained slow-peer
  load test, or suspend/network-roaming matrix was performed.
- Live status is a 5-second heartbeat file (`runtime-status.json`) gated on the owner
  lock and a 15-second freshness window, so it can lag reality by up to one interval and
  cannot show per-peer throughput, clip history, or a peer that is reconnecting. Verified on loopback and
  with a real `installDist` start/SIGTERM/SIGKILL cycle, not on a real multi-device LAN.
- Local history is plaintext. Linux sensitive-clip detection is not automatic. Corrupt
  trust/history JSON still boots as an empty store, but the unreadable file is kept as
  `<name>.corrupt-<epoch>` and reported by `status`/`devices`/`doctor`; identity/clock
  corruption fails explicitly.
- The systemd package and CI workflow were authored, not deployed/pushed remotely.
- Preserve these RED/GREEN observations if checkpoint commits are later squashed.

## Self-review

| Axis | Score | Evidence / limitation |
| --- | ---: | --- |
| Accuracy | 4/5 | Build/test/coverage evidence recorded; no independent crypto audit |
| Completeness | 3/5 | Linux foundation implemented; Android app and hardware matrix remain |
| Clarity | 4/5 | README distinguishes implemented behavior from platform limitations; extensive changes need review |
| Actionability | 4/5 | Runnable distribution and commands exist; clean service installation remains |
| Conciseness | 4/5 | Evidence centralized here rather than repeating detailed logs in chat |

Overall: **3.8/5**. Highest-impact follow-ups: Android clipboard feasibility on real
devices, independent protocol review, and clean-machine/Wayland/network-roaming tests.
The user should regard this as a verified Linux hardening milestone, not completion
of the original Linux–Android product.
