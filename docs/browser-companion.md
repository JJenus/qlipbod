# Use Qlipbod from a browser

Yes: an Android/iPhone/desktop browser can send text to the Linux daemon and display
newly shared desktop text. **No dedicated phone app is required for this manual mode.**
The Linux daemon still needs to run. The browser does not replace it or bypass OS
clipboard permissions. Browser mode is foreground/manual, not invisible background
clipboard synchronization.

## Quick local preview

```bash
./gradlew :linux-app:installDist --offline
linux-app/build/install/linux-app/bin/linux-app start --web
```

Omit `--offline` on a fresh machine without cached Gradle/dependencies. Open the private
owner URL printed in the terminal. It points to `http://127.0.0.1:4848/#owner=...`.
The owner token is removed from the address bar and held only in this tab's memory.
Reopen the current terminal link after reloading. The token rotates when the daemon
restarts. Do not share it, include it in screenshots, or publish terminal/journal logs.

Browser access is **off by default**. `--web` enables it on localhost, port 4848.
`--web-port N` enables it on another port. Local HTTP is allowed only on 127.0.0.1;
LAN access is refused unless HTTPS is configured.

## Connect a phone over LAN HTTPS

Clipboard APIs require a secure browser context. A LAN HTTP URL such as
`http://192.168.1.20:4848` is not sufficient. Qlipbod creates a separate HTTPS identity;
it never exports or reuses the certificate/private key used for native peer syncing.

### 1. Create the browser certificate

Stop Qlipbod first, then substitute your desktop's **actual LAN IP or resolvable DNS name**:

```bash
linux-app/build/install/linux-app/bin/linux-app browser-init --host 192.168.1.20
```

Repeat `--host NAME` to include additional addresses/names. Use bare names/IPs, not
URLs, ports, or wildcards. For example:

```bash
linux-app/build/install/linux-app/bin/linux-app browser-init \
  --host 192.168.1.20 --host my-desktop.local
```

Only use a DNS name if your phone really resolves it to the desktop. Qlipbod does not
configure DNS or require an Internet server. `localhost` is for testing on the same
computer, **not** for a phone's connection to your desktop.

Files are under `~/.local/share/qlipbod/web/` (or your chosen `--data-dir`):

| File | Meaning |
| --- | --- |
| `browser-ca.crt` | Public CA certificate you may transfer to your own phone |
| `browser-tls.p12` | Private server key + certificate chain; do not transfer/share |
| `browser-tls.password` | Private keystore password; do not transfer/share |
| `browser-clients.json` | Hashed browser credentials and labels, created on pairing |

Private files/directories are owner-only on POSIX. The CA's private signing key is
never persisted; the server certificate is not a CA certificate. The server certificate
lasts approximately one year. Initialization refuses to overwrite existing TLS material.

### 2. Explicitly trust the public CA on your phone

Securely transfer **only** `browser-ca.crt`, for example by USB. Compare its SHA-256
fingerprint with the fingerprint printed by `browser-init` before trusting it. The
local owner controls also offer an authenticated **Download public CA** button once
HTTPS is configured. Do not install a certificate obtained from an unverified page or
an unsolicited device. Do not click past arbitrary certificate warnings.

On Android, use Settings → Security/Privacy → Encryption & credentials / More security
settings → Install a certificate → **CA certificate**. Names vary by Android version
and OEM; a screen lock or device-management policy may affect installation. Read the
system warning: adding a trusted CA is a security decision. Install only the authority
you generated and verified on your own desktop. Chrome and other browsers may apply
additional enterprise/browser policies.

On iOS, certificate/profile installation and a separate full-trust setting may be
required. This workflow has **not** been verified on a physical Android/iOS device.

### 3. Start the HTTPS companion

```bash
linux-app/build/install/linux-app/bin/linux-app start \
  --web --web-bind 0.0.0.0 --web-host 192.168.1.20
```

Use a `--web-host` covered by the generated certificate. `0.0.0.0` listens on the
desktop's interfaces; it is not a URL to open on a phone. Restrict the browser port
(default TCP 4848) to your trusted LAN with your normal firewall policy. Do not port
forward it to the public Internet. AP/client isolation can still prevent a connection.

Open the **local owner URL printed at startup**. With LAN HTTPS enabled, these local
controls use a separate ephemeral localhost HTTP port, so your laptop does not need
to trust its own CA just to manage access. Never substitute the public LAN address
into an owner URL: owner capabilities are accepted only by the local listener.

### 4. Invite your browser

1. In the local owner controls choose **Create phone invite**.
2. Scan the QR on your own phone, or transfer the invite link privately.
3. Check the HTTPS address. Name the browser and tap **Connect browser**.

An invite is a 256-bit capability, single-use, valid for five minutes. Creating another
invalidates the previous unused invite. QR images are generated locally; no external
QR service receives the link. Invite secrets use URL fragments, not query parameters,
and are removed from the phone's address bar before API requests.

The browser receives a Secure, HttpOnly, SameSite=Strict cookie. Browser access expires
after seven days and survives desktop/page restarts while that cookie is valid. The
desktop stores only credential hashes, not bearer tokens. At most 16 browsers may be
connected; revoke an old one before adding another if the limit is reached.

## Send and receive

- **Paste from this device** reads your clipboard only after a tap and browser consent.
  It fills a draft; it does **not** send immediately.
- **Send text** writes the reviewed draft to the Linux clipboard and forwards it
  through the existing sync engine to any connected native peers. The browser is not
  represented as a certificate-pinned native device: its input is a local action on
  the Linux gateway, with the Linux device's normal origin/clock.
- Newly shared desktop text appears while the tab is visible (foreground polling,
  approximately every 2.5 seconds). **Copy to this device** requires an explicit tap.
- If a browser denies clipboard APIs, paste into the draft manually or long-press/copy
  the selected received text. No insecure browser flags or permission bypass is needed.
- The pre-existing desktop clipboard and saved history are not automatically exposed.
  Only the local owner may choose **Share current desktop clipboard** to explicitly
  publish it. A newly authorized phone cannot invoke this capture action.
- Global `qlipbod pause` blocks browser clipboard sends, reads, and captures too.
  Resume establishes a fresh baseline; content copied while paused is not published.
- **Clear this view** hides the current revision until genuinely new text arrives.
  It does not clear OS clipboards or delete desktop history.

Browsers cannot reliably identify password-manager copies or Android sensitive flags.
Review drafts. Never assume a browser will exclude all passwords or OTPs automatically.
Clipboard text remains subject to the existing 1 MB encoded cap and plaintext local
history policy. Nothing is uploaded to a cloud service by the companion.

## Revoke, disconnect, and recover

- The local owner can revoke any browser from **Connected browsers**. Subsequent API
  requests fail immediately. Revocation cannot recall data already copied or saved by
  a device, or force a suspended/offline browser to erase its memory instantly.
- **Disconnect this browser** revokes that browser session and clears its cookie/view.
- A local owner token is not a persistent browser session; reopening the printed link
  restores the owner's tab after a reload. A copied owner token cannot authorize the
  public HTTPS browser listener.
- A stopped desktop/offline network displays an unavailable state and preserves an
  unsent draft in the current tab. Closing the tab discards the draft: clipboard text
  and credentials are not stored in localStorage, sessionStorage, or a service-worker cache.
- To reset all browser credentials, stop the daemon, securely back up or remove only
  `web/browser-clients.json`, then restart and issue fresh invites. Do not delete native
  `trust.json`, identity files, `sequence`, or `winner.json` as part of a browser reset.
- Malformed stored browser credentials fail closed; restore/reset that file explicitly.
- Certificate renewal/address changes outside the certificate's SANs require explicit
  TLS setup and phone trust again. Stop the daemon, securely back up the three TLS files,
  move them out of the web directory, and rerun `browser-init` with the intended hosts.
  Remove obsolete phone CA trust when no longer needed. Use a stable resolving hostname
  where practical; browser IP/DNS addressing is not native mDNS/fingerprint roaming.

You may add the page to your phone's home screen where supported. The manifest provides
a standalone-style launch experience; **it does not grant background clipboard access**.
There is deliberately no offline service worker that caches private clips.

## systemd

Web access is not enabled by the shipped unit. To opt in, initialize/trust HTTPS first,
then add a user-unit override with your actual installation path and host:

```ini
[Service]
ExecStart=
ExecStart=/opt/qlipbod/linux-app/bin/linux-app start --data-dir %h/.local/share/qlipbod --web --web-bind 0.0.0.0 --web-host 192.168.1.20
```

Reload/restart the user service. Read the owner URL from the private user journal;
do not share journal output containing this capability. No unit, firewall rule, OS CA,
or phone permission is installed automatically by the implementation.

## Verification

See [`browser-verification.md`](browser-verification.md) for API/security tests and
headed Chromium checks. Physical Android/iOS certificate installation, real mobile
clipboard permission prompts, and home-screen installation remain device validation
tasks. Automated browser clipboard APIs were mocked to avoid reading or overwriting
the user's actual clipboard.
