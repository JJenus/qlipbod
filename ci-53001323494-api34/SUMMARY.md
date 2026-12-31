# Android end-to-end run (API 34)

| Check | Result | Detail |
| --- | --- | --- |
| S1 install | PASS | debug APK installed with runtime permissions |
| S2 daemon | PASS | desktop daemon wrote its runtime status |
| S2b emulator network | PASS | the emulator can reach the desktop at 10.0.2.2:4343 |
| G1 gate holds | PASS | no service runs while required permissions are missing |
| S3a copy listening | PASS | Android bound the accessibility service |
| S3 service | PASS | once everything is allowed the service starts and listens (service:listening) |
| T1a link | PASS | desktop printed a pairing link |
| T1b app | PASS | app paired (pair:ok) |
| T1c desktop | PASS | desktop reports the pairing |
| T1d connected | PASS | phone connected to the desktop right after pairing |
| T1e trust | PASS | exactly one paired device |
| T2 desktop->phone | PASS | phone received the desktop copy |
| T3 phone->desktop | PASS | desktop clipboard holds the phone's copy |
| T4 daemon restart | PASS | phone redialed the remembered address after the daemon restarted |
| T6a restart | PASS | app process restarted |
| T6b reconnect | PASS | phone reconnected to the remembered desktop after the app restarted |
| T22 share | PASS | text shared to Qlipbod reaches the desktop clipboard |
| T7a expired | PASS | an expired link is rejected (pair:expired) |
| T7b window | PASS | a second pairing window opened |
| T7c wrong secret | PASS | a wrong secret is rejected |
| T7d trust | PASS | nothing trusted after the wrong secret |
| T7e retry | PASS | the right secret still works while the window is open |
| T10a pin window | PASS | the daemon hosts a typed-PIN window |
| T10b pin pairing | PASS | the phone paired with the typed PIN |
| T23a join page | PASS | the QR points at the computer's join page |
| T23b page | PASS | the join page is served |
| T23c apk | PASS | the computer serves its own APK byte for byte |
| T23d pair via join URL | PASS | the app pairs from the join page URL |
| T13a unpair | PASS | the app forgot the computer (pair:unpaired) |
| T13b disconnected | PASS | the connection to the forgotten computer was closed |
| T24a invite | PASS | the phone opened an invite window |
| T24b join | PASS | qlipbod join paired with the phone's invite |
| T24c connected | PASS | the computer connected to the phone it joined |
| T24d phone side | PASS | the phone recorded the hosted pairing |

Not covered on an emulator: real mDNS/NSD discovery (T4 via mDNS, T5), router isolation (T8), doze (T9),
Wi-Fi without internet (T11), sensitive clips from a password manager (T12), the camera scanner.
