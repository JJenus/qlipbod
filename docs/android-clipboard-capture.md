# How copies on the phone reach the computer

## The rule that shapes everything

Since Android 10, an app can read the clipboard only while it has window focus (or is the keyboard). A background service gets
nothing, and the clipboard-changed callback does not fire for it either. Writing the clipboard is not restricted, so computer to
phone always works. Phone to computer is the hard direction, and no single method covers every app and every way of copying.

## The methods, from most to least reliable

| Method | Works for | Automatic? | Needs | Status here |
| --- | --- | --- | --- | --- |
| **Share > Qlipbod** (text selection menu or any Share button) | Every app that can share text | No: one tap | Nothing | Built; the emulator test covers it (T22) |
| **Quick Settings tile "Send clipboard"** | Any copy, any app | No: one tap from anywhere | Nothing | Built; needs a phone check |
| **"Send clipboard" notification action** | Any copy, any app | No: one tap | Nothing | Built; needs a phone check |
| **Accessibility copy listener + focus probe** | Apps whose Copy button the listener recognises (Notes, Brave, WhatsApp received messages) | Yes | The accessibility service | Built; real-device runs show it misses popup menus, TikTok, WhatsApp own messages |
| **Privileged grant** (ADB or Shizuku) | Possibly every copy | Yes | One-time setup | **Not verified: run the experiment below** |
| Root, or being the keyboard | Every copy | Yes | Root, or replacing your keyboard | Not planned |

The first three never read the clipboard in the background: they ask for it at the moment you tap, when Android allows it. That is
why they work everywhere, and why they cost one tap.

## What "Shizuku setup flow" means

Shizuku is a separate app that runs a small helper with the same privileges as `adb shell`, without a computer. Setting it up is a
one-time flow: install Shizuku, turn on Wireless debugging in developer options, pair it with the code Android shows, and start
the Shizuku service. Qlipbod would then ask Shizuku for permission and use that shell-level access, for example to grant itself an
Android permission that normal apps cannot get. The plan lists it as an option for "more reliable event coverage" and warns to
prove it on a real device first. It has not been built, because it is only worth building if a privileged grant actually enables
background clipboard events on current Android. That is what the experiment checks.

## The experiment (about five minutes, uses the wireless adb you already have)

```bash
scripts/adb/qlipbod-adb.sh bgclip         # tries the grants, restarts the app, tells you what to do next
# press Home, copy text in another app (also try a long-press menu), then:
scripts/adb/qlipbod-adb.sh bgclip-check   # counts clipboard events Android delivered while Qlipbod was in the background
```

If events arrive, the grant works on your phone, and a Shizuku flow is worth building so other people can do the same without a
computer. If not, the tile, notification action and share target are the best that Android allows, and the accessibility listener
stays as the automatic best-effort path. Either way, send the output of `collect --push`.

## Recommended path

1. Use **Share**, the **tile** and the **notification action** for anything that must arrive: they work in every app.
2. Keep the **accessibility listener** on for automatic sync where it works.
3. Run the **experiment**; build the Shizuku flow only if it succeeds.
