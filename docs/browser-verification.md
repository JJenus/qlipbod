# Browser companion verification

## Scope and RED evidence

The browser companion is an opt-in manual/foreground alternative to a native phone
app (design plan §14). Contract commit `783dc52` records the initial RED contracts;
its message explicitly states that zero browser tests had executed at that point.

Subsequent executed RED checks found:

- An oversized HTTP upload closed before the client received its 413 response.
  Reading only a bounded prefix before rejecting fixed the observed connection reset.
- `SyncDaemonTest`'s full-width sequence size-preflight regression failed because
  the Linux clipboard changed before encoding rejected a near-limit frame. Preflight
  now reserves the maximum supported sequence width before writing the clipboard.

## Automated coverage

The JVM suite exercises hashed credential persistence, five-minute/single-use invites,
seven-day expiry, browser limits, revocation/logout, malformed state, separate browser
CA and leaf certificates, host validation, refusal to overwrite TLS setup, QR decoding,
and real HTTPS with CA-chain/hostname validation.

HTTP/API tests cover owner/client separation, refusal of plaintext LAN binding,
unauthorized access, Host/Origin/custom-header enforcement, absent cross-origin
allowances, invalid JSON/fields/content types, encoded/body limits, boot clipboard
privacy, explicit owner capture, pause enforcement, and daemon/CLI lifecycle cleanup.
Browser submissions are tested as normal local-origin engine input rather than forged
native peers. No actual user clipboard is used by these API fixtures.

Final build command (includes both unchanged 80% line-coverage gates):

```bash
./gradlew build :linux-app:installDist :sync-core:coverageReport \
  :linux-app:jacocoTestReport --offline --max-workers=1 --console=plain --continue
node --check linux-app/src/main/resources/web/app.js
git diff --check
```

The final run completed successfully: **97 core + 73 Linux tests**, zero failures,
errors, or skips. Both environment-gated multicast and X11 tests executed on this run.
Line coverage: **93.7% core (1,131/1,207 lines)** and
**88.7% Linux (709/799 lines)**. Branch coverage: 66.8% core / 65.6% Linux.
The full build, distribution assembly, and both 80% line-coverage gates passed.
There is no Kotlin linter/formatter gate configured; Gradle compilation checks types.
JavaScript syntax, `git diff --check`, installed CLI help, isolated certificate setup,
private-file permissions, and refusal to overwrite the generated CA all passed.

### Self-review

| Axis | Score | Evidence / remaining improvement |
| --- | --- | --- |
| Accuracy | 4/5 | Full JVM build and HTTPS tests pass; real mobile permission behavior remains unverified. |
| Completeness | 4/5 | Manual browser workflow and access lifecycle implemented; physical phone setup remains a validation task. |
| Clarity | 4/5 | Setup guide separates local controls from phone HTTPS; certificate installation still varies by OS. |
| Actionability | 4/5 | Installed CLI smoke tests pass and commands are documented; a real phone must explicitly trust the CA. |
| Conciseness | 4/5 | README provides a short path; detailed guide repeats security warnings where credentials/trust are involved. |

Overall: **4.0/5**. Highest-value follow-up: validate CA installation and real clipboard
permission prompts on Android/iOS, then record device/OS/browser versions. This assessment
is scoped to manual/foreground sharing, not an unsupported background-sync promise.

## Headed Chromium QA

An isolated server used a fake clipboard and fresh test TLS material. Headed Chromium
passed **11 scenario groups** with no uncaught page exceptions:

1. Owner authentication, fragment removal, boot clipboard withheld.
2. Locally generated QR invitation pointing at the separate HTTPS origin.
3. Phone-sized pairing and Secure/HttpOnly/SameSite=Strict cookie checks.
4. Paste remains a local draft until Send; sent text reaches desktop and browser view.
5. Foreground desktop updates, inert HTML-like payloads, explicit Copy.
6. Denied read/write permission fallbacks with manual paste/selected-copy guidance.
7. Clear view stays cleared until a new revision.
8. Cookie survives reload without localStorage/sessionStorage secrets or clip caching.
9. 375/768/1440px layouts, mobile viewport, dark mode and reduced-motion presentation.
10. Network failure preserves the open-tab draft and recovers without reload.
11. Owner revocation denies further access and clears the active disconnected view.

Local QA artifacts: `/tmp/opencode/qlipbod-browser-artifacts/` (`results.json` and
screenshots). The external script is `/tmp/opencode/playwright-test-qlipbod.js`;
these temporary artifacts are not packaged in the application. The fixture shut down
cleanly afterward. The fixture task is available as `:linux-app:browserFixture` and
requires an explicitly chosen `QLIPBOD_UI_FIXTURE_DIR`.

**Important:** Browser clipboard APIs were mocked to avoid touching the user's
clipboard. Chromium accepted the fixture certificate only in its isolated test context;
the separate JVM HTTPS integration test verified the real certificate chain/hostname.
Neither is proof of successful trust installation or clipboard prompts on a real phone.

## Not verified or promised

- Physical Android/iOS CA installation, actual mobile clipboard permission prompts,
  or home-screen installation.
- Background clipboard access (not supported), reliable password/OTP detection,
  offline clip delivery, or remote erasure of text already copied by a client.
- Real Wayland/compositor behavior, hotspot/suspend changes, clean-machine systemd
  installation, encrypted native history, or improved corrupt native JSON recovery.
- No OS trust, firewall, service, public port forwarding, or Android app was installed
  as part of this milestone.
