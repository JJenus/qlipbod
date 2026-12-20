# Android end-to-end run (API 35)

| Check | Result | Detail |
| --- | --- | --- |
| S1 install | PASS | debug APK installed with runtime permissions |
| S2 daemon | PASS | desktop daemon wrote its runtime status |
| S3 service | PASS | app started its foreground service and listens (service:listening) |
| T1a link | PASS | desktop printed a pairing link |
| T1b app | PASS | app paired (pair:ok) |
| T1c desktop | PASS | desktop reports the pairing |
| T1d connected | PASS | phone connected to the desktop right after pairing |
| T1e trust | PASS | exactly one paired device |
| T2 desktop->phone | FAIL | phone received the desktop copy (not satisfied within 40s) |
| T3 phone->desktop | PASS | desktop clipboard holds the phone's copy |
| T4 daemon restart | PASS | phone redialed the remembered address after the daemon restarted |
| T6a restart | PASS | app process restarted |
| T6b reconnect | PASS | phone reconnected to the remembered desktop after the app restarted |
| T7a expired | PASS | an expired link is rejected (pair:expired) |
| T7b window | PASS | a second pairing window opened |
| T7c wrong secret | PASS | a wrong secret is rejected |
| T7d trust | PASS | nothing trusted after the wrong secret |
| T7e retry | PASS | the right secret still works while the window is open |
| T10a pin window | PASS | the daemon hosts a typed-PIN window |
| T10b pin pairing | PASS | the phone paired with the typed PIN |

Not covered on an emulator: real mDNS/NSD discovery (T4 via mDNS, T5), router isolation (T8), doze (T9),
Wi-Fi without internet (T11), sensitive clips from a password manager (T12), the camera scanner.
