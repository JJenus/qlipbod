# Packaging qlipbod for Linux (plan §8)

The `linux-app` module is a JVM application (Gradle `application` plugin). The CLI:

```
qlipbod start [--port N] [--pairing-port N] [--poll-ms N] [--data-dir DIR] [--connect HOST[:PORT]]
qlipbod pair <HOST> [--pin PIN] [--pairing-port N] [--data-dir DIR]
qlipbod pair --listen [--pin PIN] [--pairing-port N] [--data-dir DIR]
qlipbod status|devices|pause|resume|doctor [--data-dir DIR]
qlipbod unpair <FINGERPRINT> [--data-dir DIR]
qlipbod help
```

## Build a runnable distribution

```bash
./gradlew :linux-app:installDist
# → linux-app/build/install/linux-app/bin/linux-app
```

Install it where the systemd unit expects it:

```bash
sudo mkdir -p /opt/qlipbod
sudo cp -r linux-app/build/install/linux-app /opt/qlipbod/
install -d -m 700 ~/.local/share/qlipbod
```

## systemd --user service

The daemon should run per-user (it touches your desktop clipboard — never run it as root).
Install JDK 21 and `xclip` for X11. Native XFixes notifications need the system X11
and Xfixes runtime libraries (normally present on an X11 desktop). Wayland needs
`wl-clipboard` and compositor support for its data-control protocol; it is not a
universal GNOME/KDE background clipboard permission. Run `doctor` first.

```bash
mkdir -p ~/.config/systemd/user
cp linux-app/packaging/qlipbod.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user import-environment DISPLAY XAUTHORITY WAYLAND_DISPLAY XDG_RUNTIME_DIR
systemctl --user enable --now qlipbod
systemctl --user status qlipbod
```

If you installed the distribution somewhere other than `/opt/qlipbod`, fix `ExecStart`
in `~/.config/systemd/user/qlipbod.service`.

The unit creates a private runtime directory for JNA/JVM temporary files. It does not
use `PrivateTmp=true`, because that can hide `/tmp/.X11-unix`. Packaging has been
assembled and CLI-smoke-tested, but a clean-machine service installation is still a
release validation task. The launcher is named `linux-app`, not `qlipbod`, unless you
create an alias or wrapper.

Pair before starting the service: run `pair --listen` on one device and `pair HOST`
on the other. Stop the service before pairing/unpairing, then restart it. The daemon
does not leave a pairing port open. Prefer a terminal PIN prompt over `--pin`, which
is visible in process arguments and shell history.

### Restarting discovery on network changes

Discovery is presence-only and re-binds everything on a fresh start, so the simplest
correct behavior for a network change is to restart the service. With
NetworkManager, drop a dispatcher script at `/etc/NetworkManager/dispatcher.d/qlipbod`:

```bash
#!/bin/sh
case "$2" in
  up|down|dhcp4-change|dhcp6-change)
    loginctl list-users --no-legend | while read -r uid user rest; do
      [ -S "/run/user/$uid/bus" ] || continue
      runuser -u "$user" -- env XDG_RUNTIME_DIR="/run/user/$uid" \
        DBUS_SESSION_BUS_ADDRESS="unix:path=/run/user/$uid/bus" \
        systemctl --user try-restart qlipbod.service
    done
    ;;
esac
```

(make it executable and owned by root). Without NetworkManager, a
`systemctl --user restart qlipbod` at login or after switching networks does the same.

## Manual add-by-IP fallback (plan §9)

If multicast mDNS is blocked but direct TCP is allowed, discovery may show nothing.
Pair and connect by explicit address instead. Client/AP isolation that also blocks
direct TCP cannot be worked around by entering an IP address:

```bash
qlipbod pair 192.168.1.20
qlipbod start --connect 192.168.1.20
```

State (identity, trust store, history) lives in `~/.local/share/qlipbod` by default;
the identity — and therefore your fingerprint and pairings — survives restarts.

## What the os told us about mDNS

`qlipbod` uses pure-multicast DNS-SD (JmDNS), not Avahi. No system daemon is required;
only multicast must be enabled on the interface (it usually is on home Wi-Fi). If the
daemon starts on a host with no multicast it prints a warning and continues without
discovery (poll + accept + `--connect` still work).
