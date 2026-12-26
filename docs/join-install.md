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

Not covered yet:
- A phone using Qlipbod to invite a **computer that has no app**: that needs the phone to host the pairing, which does not exist.
- "Use in this browser for now" (a no-install fallback through the existing browser companion).
- iPhone.
