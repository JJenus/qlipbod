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
#   qlipbod-adb.sh bgclip                  try privileged grants for background clipboard reads (experiment, see docs/android-clipboard-capture.md)
#   qlipbod-adb.sh bgclip-check            did Android deliver clipboard events while the app was in the background?
#   qlipbod-adb.sh collect [--push]        redacted diagnostics into diagnostics/<timestamp>/ (+ push to branch `diagnostics`)
#
# Pick a device with ANDROID_SERIAL=<ip:port> (adb honours it). The pairing secret is never printed or stored.
set -euo pipefail

PKG="dev.qlipbod.app.android"
ADB="${ADB:-adb}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# The desktop CLI: `qlipbod` on PATH, else the build output of ./gradlew :linux-app:installDist.
if command -v qlipbod >/dev/null 2>&1; then QLIPBOD="qlipbod"; else QLIPBOD="$ROOT/linux-app/build/install/linux-app/bin/linux-app"; fi
DATA_DIR="${QLIPBOD_DATA_DIR:-$HOME/.local/share/qlipbod}"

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

# Redact anything that must not leave the machine: pairing secrets/links, public IPs, MACs, SSIDs (scripts/adb/redact.py).
redact_dir() { python3 "$ROOT/scripts/adb/redact.py" "$1"; }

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

cmd_bgclip() {
  need_device
  echo "== trying privileged grants (a refusal is information, not a failure)"
  echo "-- pm grant READ_CLIPBOARD_IN_BACKGROUND"; sh_ pm grant "$PKG" android.permission.READ_CLIPBOARD_IN_BACKGROUND 2>&1 | head -3 || true
  echo "-- appops READ_CLIPBOARD allow";           sh_ appops set "$PKG" READ_CLIPBOARD allow 2>&1 | head -3 || true
  echo "-- current clipboard appops";              sh_ appops get "$PKG" 2>/dev/null | grep -i clip || echo "(none listed)"
  sh_ am force-stop "$PKG"; sleep 1; start_app
  cat <<'TXT'

Next:
  1. Press Home so Qlipbod is in the background (the notification stays).
  2. In ANOTHER app select some text and tap Copy (try the keyboard's copy and a long-press menu too).
  3. Run: scripts/adb/qlipbod-adb.sh bgclip-check
TXT
}

cmd_bgclip_check() {
  need_device
  local fired; fired="$(cmd_logs | grep -c 'clip:watch-fired' || true)"
  echo "clipboard events delivered to the app: $fired"
  cmd_logs | grep -E "clip:watch-fired|auto-synced|copy observed|probe" | tail -15
  if [ "$fired" -gt 0 ]; then
    echo "Events arrived while Qlipbod was in the background: this grant allows background clipboard events on this phone."
  else
    echo "No events: Android still blocks background clipboard events for this app with these grants (the share target, tile and notification action remain the reliable paths)."
  fi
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
    { "$QLIPBOD" status --data-dir "$DATA_DIR" 2>&1 || true; } > "$out/desktop-status.txt"
    { "$QLIPBOD" doctor --data-dir "$DATA_DIR" 2>&1 || true; } > "$out/desktop-doctor.txt"
  fi
  [ -f "$DATA_DIR/runtime-status.json" ] && cp "$DATA_DIR/runtime-status.json" "$out/desktop-runtime-status.json" || true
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
  bgclip) cmd_bgclip ;;
  bgclip-check) cmd_bgclip_check ;;
  logs) shift; cmd_logs "${1:-}" ;;
  collect) shift; cmd_collect "${1:-}" ;;
  *) sed -n '2,13p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
