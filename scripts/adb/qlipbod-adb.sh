#!/usr/bin/env bash
# Drive and inspect the Qlipbod Android debug build over (wireless) adb. See docs/seamless-sync-plan.md.
#
#   qlipbod-adb.sh status                  device, app, service, battery and network summary
#   qlipbod-adb.sh install                 build + install the debug APK and start the service
#   qlipbod-adb.sh launch                  open the app
#   qlipbod-adb.sh pair '<qlipbod://...>'  pair with the link printed by `qlipbod pair --listen` (no taps)
#   qlipbod-adb.sh dump                    write the app's current state to its log and show it
#   qlipbod-adb.sh restart-service         force-stop the app and reopen it (restarts the service; checks the pid changed)
#   qlipbod-adb.sh logs [-f]               show (or follow) the app's Qlipbod log lines
#   qlipbod-adb.sh collect [--push]        redacted diagnostics into diagnostics/<timestamp>/ (+ push to branch `diagnostics`)
#
# Pick a device with ANDROID_SERIAL=<ip:port> (adb honours it). The pairing secret is never printed or stored.
set -euo pipefail

PKG="dev.qlipbod.app.android"
ADB="${ADB:-adb}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# The desktop CLI: `qlipbod` on PATH, else the build output of ./gradlew :linux-app:installDist.
if command -v qlipbod >/dev/null 2>&1; then QLIPBOD="qlipbod"; else QLIPBOD="$ROOT/linux-app/build/install/linux-app/bin/linux-app"; fi

die() { echo "qlipbod-adb: $*" >&2; exit 1; }

need_device() {
  command -v "$ADB" >/dev/null || die "adb not found; install Android platform-tools"
  local state
  state="$("$ADB" get-state 2>/dev/null || true)"
  [ "$state" = "device" ] || die "no authorized device. Try: adb connect <phone-ip>:<port>   (adb devices -l)"
}

sh_() { "$ADB" shell "$@"; }

# The service is not exported, so the shell cannot start or stop it directly (Android 13: "Requires permission not
# exported"). Opening the activity starts it; force-stop ends the whole app.
app_pid() { sh_ pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}'; }
start_app() { sh_ am start -n "$PKG/.MainActivity" >/dev/null; }

# Redact anything that must not leave the machine: pairing secrets/links, public IPs, MACs, SSIDs.
redact_dir() {
  python3 - "$1" <<'PY'
import os, re, sys
root = sys.argv[1]
private = re.compile(r'^(10\.|127\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.|0\.|255\.)')
ipv4 = re.compile(r'\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b')
def fix_ip(m):
    text = m.group(0)
    return text if private.match(text) or any(int(p) > 255 for p in m.groups()) else 'x.x.x.x'
for base, _, files in os.walk(root):
    for name in files:
        path = os.path.join(base, name)
        try:
            text = open(path, encoding='utf-8', errors='replace').read()
        except OSError:
            continue
        text = re.sub(r'qlipbod://pair\?\S*', 'qlipbod://pair?REDACTED', text)
        text = re.sub(r'\b(k|secret|pin)=[A-Za-z0-9]+', r'\1=REDACTED', text)
        text = ipv4.sub(fix_ip, text)
        text = re.sub(r'(?i)\b([0-9a-f]{2}:){5}[0-9a-f]{2}\b', 'xx:xx:xx:xx:xx:xx', text)
        text = re.sub(r'(?i)(ssid[=: ]+)("[^"]*"|\S+)', r'\1<redacted>', text)
        open(path, 'w', encoding='utf-8').write(text)
PY
}

cmd_status() {
  need_device
  echo "== device"
  echo "model:   $(sh_ getprop ro.product.manufacturer | tr -d '\r') $(sh_ getprop ro.product.model | tr -d '\r')"
  echo "android: $(sh_ getprop ro.build.version.release | tr -d '\r') (sdk $(sh_ getprop ro.build.version.sdk | tr -d '\r'))"
  echo "wifi ip: $(sh_ ip -4 -o addr show wlan0 2>/dev/null | awk '{print $4}' | tr -d '\r' || true)"
  echo "== app"
  sh_ dumpsys package "$PKG" 2>/dev/null | grep -E "versionName|versionCode|targetSdk|lastUpdateTime" | head -5 || echo "not installed"
  echo "pid:     $(sh_ pidof "$PKG" 2>/dev/null | tr -d '\r' || true)"
  echo "== service"
  sh_ dumpsys activity services "$PKG" 2>/dev/null | grep -E "ServiceRecord|isForeground|foregroundServiceType" | head -5 || true
  echo "== battery optimization (listed = exempt)"
  sh_ dumpsys deviceidle whitelist 2>/dev/null | grep -i qlipbod || echo "not exempt (Android may stop the service in the background)"
}

cmd_install() {
  need_device
  (cd "$ROOT" && ./gradlew :android-app:installDebug)
  start_app
  echo "installed; app opened, which starts the service. Next: qlipbod-adb.sh dump"
}

cmd_launch() { need_device; sh_ am start -n "$PKG/.MainActivity" >/dev/null; }

cmd_pair() {
  need_device
  local link="${1:-}"
  [[ "$link" == qlipbod://pair\?* ]] || die "usage: pair 'qlipbod://pair?...' (the link printed by: qlipbod pair --listen)"
  [[ "$link" != *\'* ]] || die "link contains a quote; copy it exactly as printed"
  if [ -z "$(app_pid)" ]; then start_app; sleep 4; fi
  sh_ "am broadcast -n $PKG/.DebugReceiver -a dev.qlipbod.debug.PAIR --es link '$link'" >/dev/null
  echo "pairing requested; waiting for the result..."
  sleep 6
  cmd_logs | grep -E "pair:|conn:|debug:" | tail -15 || true
}

cmd_dump() {
  need_device
  sh_ "am broadcast -n $PKG/.DebugReceiver -a dev.qlipbod.debug.DUMP" >/dev/null
  sleep 1
  cmd_logs | grep -E "debug:" | tail -15
}

cmd_restart() {
  need_device
  local before after i
  before="$(app_pid)"
  sh_ am force-stop "$PKG" >/dev/null
  sleep 2
  start_app
  for i in 1 2 3 4 5 6 7 8 9 10; do
    after="$(app_pid)"; [ -n "$after" ] && [ "$after" != "$before" ] && break
    sleep 1
  done
  [ -n "$after" ] && [ "$after" != "$before" ] || die "the app did not restart (pid before=${before:-none} after=${after:-none}); unlock the phone and retry"
  echo "app restarted: pid $before -> $after"
}

cmd_logs() {
  need_device
  if [ "${1:-}" = "-f" ]; then "$ADB" logcat -v time -s Qlipbod:V; else "$ADB" logcat -d -v time -s Qlipbod:V; fi
}

cmd_collect() {
  need_device
  local push=0; [ "${1:-}" = "--push" ] && push=1
  local ts out
  ts="$(date -u +%Y%m%dT%H%M%SZ)"
  out="$ROOT/diagnostics/$ts"
  mkdir -p "$out"
  {
    echo "collected: $ts"
    echo "model: $(sh_ getprop ro.product.manufacturer | tr -d '\r') $(sh_ getprop ro.product.model | tr -d '\r')"
    echo "android: $(sh_ getprop ro.build.version.release | tr -d '\r') sdk $(sh_ getprop ro.build.version.sdk | tr -d '\r')"
    echo "phone wifi ip: $(sh_ ip -4 -o addr show wlan0 2>/dev/null | awk '{print $4}' | tr -d '\r' || true)"
    sh_ dumpsys package "$PKG" 2>/dev/null | grep -E "versionName|versionCode|targetSdk|lastUpdateTime" | head -6 || true
    echo "repo commit: $(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo unknown)"
  } > "$out/device.txt"
  # App log (debuggable builds only) and the logcat slice that matters.
  "$ADB" exec-out run-as "$PKG" cat files/qlipbod/logs/qlipbod.log > "$out/app.log" 2>/dev/null || echo "(no app log: release build or app never started)" > "$out/app.log"
  "$ADB" exec-out run-as "$PKG" cat files/qlipbod/logs/qlipbod.log.1 > "$out/app.log.1" 2>/dev/null || rm -f "$out/app.log.1"
  "$ADB" logcat -d -v threadtime Qlipbod:V AndroidRuntime:E ActivityManager:W 'ForegroundServiceDidNotStartInTimeException:V' '*:S' > "$out/logcat.txt" 2>/dev/null || true
  sh_ dumpsys activity services "$PKG" > "$out/service.txt" 2>/dev/null || true
  sh_ dumpsys deviceidle whitelist 2>/dev/null | grep -i qlipbod > "$out/battery-exemption.txt" || echo "not exempt" > "$out/battery-exemption.txt"
  # Desktop side, when this script runs on the same machine as the daemon.
  if command -v "$QLIPBOD" >/dev/null 2>&1 || [ -x "$QLIPBOD" ]; then
    { "$QLIPBOD" status 2>&1 || true; } > "$out/desktop-status.txt"
    { "$QLIPBOD" doctor 2>&1 || true; } > "$out/desktop-doctor.txt"
  fi
  [ -f "$HOME/.local/share/qlipbod/runtime-status.json" ] && cp "$HOME/.local/share/qlipbod/runtime-status.json" "$out/desktop-runtime-status.json" || true
  if command -v journalctl >/dev/null 2>&1; then
    journalctl --user -u qlipbod -n 300 --no-pager > "$out/desktop-journal.txt" 2>/dev/null || true
  fi
  redact_dir "$out"
  if grep -rEq "qlipbod://pair\?v=|(^|[^A-Za-z])k=[A-Za-z0-9]{6,}" "$out"; then
    rm -rf "$out"; die "a pairing secret survived redaction; nothing was written"
  fi
  echo "diagnostics written to: diagnostics/$ts  (redacted; review before sharing, the repository is public)"
  ls -1 "$out" | sed 's/^/  /'
  if [ "$push" = 1 ]; then
    local remote tmp name email
    remote="$(git -C "$ROOT" remote get-url origin)"
    name="$(git -C "$ROOT" config user.name || echo qlipbod-diagnostics)"
    email="$(git -C "$ROOT" config user.email || echo qlipbod-diagnostics@localhost)"
    tmp="$(mktemp -d)"
    if ! git clone -q --depth 1 --branch diagnostics "$remote" "$tmp" 2>/dev/null; then
      git init -q "$tmp"; git -C "$tmp" remote add origin "$remote"; git -C "$tmp" checkout -q --orphan diagnostics
    fi
    mkdir -p "$tmp/$ts"; cp -R "$out"/. "$tmp/$ts/"
    git -C "$tmp" add -A
    git -C "$tmp" -c user.name="$name" -c user.email="$email" commit -q -m "diagnostics: $ts"
    git -C "$tmp" push -q origin diagnostics
    rm -rf "$tmp"
    echo "pushed to branch 'diagnostics' as $ts"
  fi
}

case "${1:-}" in
  status) cmd_status ;;
  install) cmd_install ;;
  launch) cmd_launch ;;
  pair) shift; cmd_pair "${1:-}" ;;
  dump) cmd_dump ;;
  restart-service) cmd_restart ;;
  logs) shift; cmd_logs "${1:-}" ;;
  collect) shift; cmd_collect "${1:-}" ;;
  *) sed -n '2,13p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
