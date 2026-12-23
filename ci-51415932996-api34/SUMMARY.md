# Android end-to-end run (API 34)

| Check | Result | Detail |
| --- | --- | --- |
| S1 install | PASS | debug APK installed with runtime permissions |
| S2 daemon | PASS | desktop daemon wrote its runtime status |
| S2b emulator network | PASS | the emulator can reach the desktop at 10.0.2.2:4343 |
| G1 gate holds | PASS | no service runs while required permissions are missing |
| S3 service | FAIL | once everything is allowed the service starts and listens (service:listening) (not satisfied within 60s) |
| T1a link | PASS | desktop printed a pairing link |
| T1b app | FAIL | app paired (pair:ok) (not satisfied within 60s) |
| T1c desktop | FAIL | desktop reports the pairing (not satisfied within 30s) |
| T1d connected | FAIL | phone connected to the desktop right after pairing (not satisfied within 60s) |
| T1e trust | FAIL | paired devices = 0 |
| T2 desktop->phone | FAIL | phone received the desktop copy (not satisfied within 40s) |
| T3 phone->desktop | FAIL | desktop clipboard holds the phone's copy (not satisfied within 40s) |
| T4 daemon restart | FAIL | phone redialed the remembered address after the daemon restarted (not satisfied within 120s) |
| T6a restart | PASS | app process restarted |
| T6b reconnect | FAIL | phone reconnected to the remembered desktop after the app restarted (not satisfied within 120s) |
| T22 share | FAIL | text shared to Qlipbod reaches the desktop clipboard (not satisfied within 40s) |
| T7a expired | PASS | an expired link is rejected (pair:expired) |
| T7b window | PASS | a second pairing window opened |
| T7c wrong secret | PASS | a wrong secret is rejected |
| T7d trust | PASS | nothing trusted after the wrong secret |
| T7e retry | FAIL | the right secret still works while the window is open (not satisfied within 60s) |
| T10a pin window | PASS | the daemon hosts a typed-PIN window |
| T10b pin pairing | FAIL | the phone paired with the typed PIN (not satisfied within 60s) |
| T13a unpair | FAIL | the app forgot the computer (pair:unpaired) (not satisfied within 40s) |
| T13b disconnected | PASS | the connection to the forgotten computer was closed |

Not covered on an emulator: real mDNS/NSD discovery (T4 via mDNS, T5), router isolation (T8), doze (T9),
Wi-Fi without internet (T11), sensitive clips from a password manager (T12), the camera scanner.
