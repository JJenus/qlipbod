# Join page: opening or installing Qlipbod from the pairing QR

The pairing QR now carries `http://<computer>:4345/join#<invite>` instead of an app-only link, so any camera app can open it.

What the phone sees:
1. **App installed:** tap *Open Qlipbod*. The page launches the app through an Android intent; the app shows its normal confirmation
   dialog before anything is paired. Scanning with Qlipbod's own scanner works the same way (it reads the same URL).
2. **App missing:** the intent falls back to the same page with install help: download the APK, install it (Android may ask to allow
   installs from the browser), return to the page and tap *Open Qlipbod*. The invite is kept in the page address, so nothing is typed.
3. **iPhone or a computer's browser:** a plain message (the app is Android only; open the page on an Android phone).

How it works:
- The page is served by the daemon only while a pairing window is open (`--join-port N`, default 4345, `0` turns it off). It is
  plain HTTP on the LAN; the invite is in the URL fragment, which browsers never send, so the server cannot see the secret.
- The APK comes from `<data dir>/qlipbod.apk` if that file exists (copy it there to work with no internet); otherwise the download
  button redirects to `releases/latest/download/qlipbod.apk` on GitHub. The **Publish APK** workflow (manual) uploads that file.
- Firewall: allow TCP 4345 as well as 4343 and 4344 (`ufw allow 4345/tcp`).

## Phone-hosted pairing (the reverse direction)

The phone can also invite a computer: **Overview, Invite a computer from this phone**. The phone opens a 2-minute pairing window and shows
an address like `http://<phone>:4346/join#...`. Copy or share it to the computer and open it in a browser: the page (served by the phone,
so it works with no internet) tells the computer how to install Qlipbod and shows the exact command, `qlipbod join 'qlipbod://pair?...'`.

- `qlipbod join <link>` connects to the phone, proves it holds the one-time secret, checks it reached the phone the link named, trusts it,
  and (with the daemon running) dials it at once. With the daemon stopped it pairs directly and prints how to start.
- The phone trusts the computer the moment the exchange succeeds, like the computer-side `pair --listen`.
- The link holds a secret: copying it marks the clipboard entry sensitive, so it is not synced to other computers unless you opted in.
- No installer for the computer exists yet: the page points to the GitHub releases page and the build command. macOS and Windows are not available.

Not covered yet:
- "Use in this browser for now" (a no-install fallback through the existing browser companion).
- iPhone.
