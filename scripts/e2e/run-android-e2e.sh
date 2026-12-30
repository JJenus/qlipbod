#!/usr/bin/env bash
# End-to-end test on an Android emulator: a real desktop daemon (Xvfb + xclip) and the real debug app, driven over adb.
# Runs in CI (.github/workflows/android-e2e.yml) and locally with an emulator or device attached.
#
# The emulator reaches the host as 10.0.2.2, so pairing links are issued with `--address 10.0.2.2`. mDNS cannot cross the
# emulator's NAT, so discovery, real Wi-Fi, doze, the camera and password managers are NOT covered here; see
# docs/android-device-testing.md for those (T5, T8-T12).
#
# Always collects diagnostics into $OUT (redacted), then exits non-zero if any check failed.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PKG="dev.qlipbod.app.android"
QLIPBOD="${QLIPBOD:-$ROOT/linux-app/build/install/linux-app/bin/linux-app}"
APK="${APK:-$ROOT/android-app/build/outputs/apk/debug/android-app-debug.apk}"
OUT="${OUT:-$ROOT/e2e-out}"
DATA="$OUT/desktop-data"
HOST="10.0.2.2"
API="${API_LEVEL:-unknown}"
mkdir -p "$OUT" "$DATA"
RESULTS="$OUT/results.tsv"; : > "$RESULTS"
FAILED=0
DPID=""; XPID=""

log()  { echo "[e2e $(date -u +%H:%M:%S)] $*"; }
pass() { printf '%s\tPASS\t%s\n' "$1" "$2" >> "$RESULTS"; log "PASS $1 - $2"; }
fail() { printf '%s\tFAIL\t%s\n' "$1" "$2" >> "$RESULTS"; log "FAIL $1 - $2"; FAILED=1; }
check() { # check <id> <description> <seconds> <command...>
  local id="$1" what="$2" secs="$3"; shift 3
  if wait_for "$secs" "$@"; then pass "$id" "$what"; else fail "$id" "$what (not satisfied within ${secs}s)"; fi
}
wait_for() { local secs="$1"; shift; local end=$((SECONDS + secs)); while [ "$SECONDS" -lt "$end" ]; do "$@" >/dev/null 2>&1 && return 0; sleep 2; done; return 1; }

applog()     { adb exec-out run-as "$PKG" cat files/qlipbod/logs/qlipbod.log 2>/dev/null; }
applog_has() { applog | grep -q -- "$1"; }
broadcast()  { adb shell "am broadcast -n $PKG/.DebugReceiver $*" >/dev/null 2>&1; }
dump()       { broadcast "-a dev.qlipbod.debug.DUMP"; sleep 1; applog | grep "debug:dump" | tail -1; }
now_ms()     { date +%s%3N; }
app_pid()    { adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}'; }
status_json() { cat "$DATA/runtime-status.json" 2>/dev/null; }
connected_since() { # connected_since <ms>: a connection established at or after <ms>
  python3 - "$1" "$DATA/runtime-status.json" <<'PY'
import json, sys
since = int(sys.argv[1])
try:
    data = json.load(open(sys.argv[2]))
except Exception:
    sys.exit(1)
sys.exit(0 if any(c.get("connectedSinceEpochMillis", 0) >= since for c in data.get("connections", [])) else 1)
PY
}
reach_daemon() { adb shell "echo | toybox nc -w 2 $HOST 4343 >/dev/null 2>&1; echo rc=\$?" 2>/dev/null | tr -d '\r' | grep -q '^rc=0'; }
log_count_above() { [ "$(applog | grep -c -- "$1")" -gt "$2" ]; }
dump_has_received() { dump | grep -q 'status=received'; }
desktop_clip_is() { [ "$(xclip -selection clipboard -o 2>/dev/null)" = "$1" ]; }
app_restarted() { local p; p="$(app_pid)"; [ -n "$p" ] && [ "$p" != "$1" ]; }
paired_count() { "$QLIPBOD" status --data-dir "$DATA" 2>/dev/null | sed -n 's/^paired devices: \([0-9]*\).*/\1/p'; }
no_connection() { [ "$(python3 -c "import json; print(len(json.load(open('$DATA/runtime-status.json')).get('connections', [])))" 2>/dev/null || echo 9)" = "0" ]; }
link_of()    { grep -o 'qlipbod://pair?[^ ]*' "$1" | head -1; }
start_daemon() { "$QLIPBOD" start --data-dir "$DATA" >>"$OUT/desktop-daemon.log" 2>&1 & DPID=$!; }
listen()     { # listen <outfile> <args...>: start a pairing window in the background
  local file="$1"; shift
  "$QLIPBOD" pair --listen "$@" --data-dir "$DATA" >"$file" 2>&1 &
  LISTEN_PID=$!
}

collect_all() {
  log "collecting diagnostics into $OUT"
  {
    echo "api: $API"
    echo "android: $(adb shell getprop ro.build.version.release | tr -d '\r') sdk $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
    echo "model: $(adb shell getprop ro.product.model | tr -d '\r')"
    echo "commit: ${GITHUB_SHA:-$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo unknown)}"
    echo "run: ${GITHUB_RUN_ID:-local}"
  } > "$OUT/device.txt"
  applog > "$OUT/app.log"
  adb exec-out run-as "$PKG" cat files/qlipbod/logs/qlipbod.log.1 > "$OUT/app.log.1" 2>/dev/null || rm -f "$OUT/app.log.1"
  adb logcat -d -v threadtime Qlipbod:V AndroidRuntime:E ActivityManager:W 'ForegroundServiceStartNotAllowedException:V' '*:S' > "$OUT/logcat.txt" 2>/dev/null
  adb shell dumpsys activity services "$PKG" > "$OUT/service.txt" 2>/dev/null
  { echo "== accessibility"; adb shell settings get secure enabled_accessibility_services; adb shell settings get secure accessibility_enabled
    echo "== battery whitelist"; adb shell dumpsys deviceidle whitelist | grep -i qlipbod
    echo "== notifications"; adb shell dumpsys notification | grep -i -E "qlipbod|dev.qlipbod" | head -5
    echo "== accessibility service state"; adb shell dumpsys accessibility | grep -i -E "qlipbod|Bound services|Enabled services" | head -8; } > "$OUT/permissions.txt" 2>&1
  { echo "== ip addr"; adb shell ip -4 addr; echo "== ip route"; adb shell ip route; echo "== connectivity"; adb shell dumpsys connectivity 2>/dev/null | grep -E "NetworkAgentInfo|Active default|bound|Wifi" | head -40
    echo "== shell reach 10.0.2.2:4344"; adb shell "echo | toybox nc -w 2 $HOST 4344; echo rc=\$?"; } > "$OUT/emulator-network.txt" 2>&1
  "$QLIPBOD" status --data-dir "$DATA" > "$OUT/desktop-status.txt" 2>&1
  "$QLIPBOD" doctor --data-dir "$DATA" > "$OUT/desktop-doctor.txt" 2>&1
  cp "$DATA/runtime-status.json" "$OUT/desktop-runtime-status.json" 2>/dev/null
  for f in "$OUT"/pair*.txt; do [ -f "$f" ] && grep -v $'\u2580' "$f" > "$f.clean" && mv "$f.clean" "$f"; done
  rm -rf "$DATA"   # identity and trust files never leave the runner
  {
    echo "# Android end-to-end run (API $API)"
    echo
    echo "| Check | Result | Detail |"
    echo "| --- | --- | --- |"
    awk -F'\t' '{printf "| %s | %s | %s |\n", $1, $2, $3}' "$RESULTS"
    echo
    echo "Not covered on an emulator: real mDNS/NSD discovery (T4 via mDNS, T5), router isolation (T8), doze (T9),"
    echo "Wi-Fi without internet (T11), sensitive clips from a password manager (T12), the camera scanner."
  } > "$OUT/SUMMARY.md"
  python3 "$ROOT/scripts/adb/redact.py" "$OUT"
  if grep -rEq "qlipbod://pair\?v=|(^|[^A-Za-z])k=[A-Za-z0-9]{6,}" "$OUT"; then
    rm -f "$OUT"/pair*.txt "$OUT"/desktop-daemon.log
    echo "a pairing secret survived redaction; removed the files that held it" > "$OUT/REDACTION-WARNING.txt"
  fi
}
cleanup() {
  [ -n "${LISTEN_PID:-}" ] && kill "$LISTEN_PID" 2>/dev/null
  [ -n "$DPID" ] && kill "$DPID" 2>/dev/null
  [ -n "$XPID" ] && kill "$XPID" 2>/dev/null
  collect_all
  cat "$OUT/SUMMARY.md"
  exit "$FAILED"
}
trap cleanup EXIT

# ---------------------------------------------------------------- setup
log "starting Xvfb and the desktop daemon"
Xvfb :99 -screen 0 1024x768x24 >/dev/null 2>&1 & XPID=$!
export DISPLAY=:99
sleep 2
[ -x "$QLIPBOD" ] || { fail "S0 desktop CLI" "missing $QLIPBOD (run ./gradlew :linux-app:installDist)"; exit 1; }
[ -f "$APK" ] || { fail "S0 debug APK" "missing $APK (run ./gradlew :android-app:assembleDebug)"; exit 1; }
adb wait-for-device
adb install -r -g "$APK" >/dev/null 2>&1 && pass "S1 install" "debug APK installed with runtime permissions" || { fail "S1 install" "adb install failed"; exit 1; }
start_daemon
check "S2 daemon" "desktop daemon wrote its runtime status" 40 test -s "$DATA/runtime-status.json"
# The emulator's virtual Wi-Fi sometimes comes up half-configured (no route to the host alias; seen on Android 15, run
# 50824532030). Prove the phone can reach the desktop before blaming the app, and reset Wi-Fi once if it cannot.
if ! wait_for 40 reach_daemon; then
  log "emulator cannot reach the desktop at $HOST; resetting Wi-Fi"
  adb shell svc wifi disable >/dev/null 2>&1; sleep 3; adb shell svc wifi enable >/dev/null 2>&1; sleep 8
fi
check "S2b emulator network" "the emulator can reach the desktop at $HOST:4343" 60 reach_daemon
# G1: with the accessibility service and battery exemption missing, the app must refuse to run (permission gate).
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
sleep 6
if adb shell dumpsys activity services "$PKG" 2>/dev/null | grep -q ServiceRecord; then
  fail "G1 gate holds" "the service started although required permissions were missing"
else
  pass "G1 gate holds" "no service runs while required permissions are missing"
fi
# G2: the real user flow. The app is already running on its setup screen; the user allows everything in Settings and
# comes back. (Enabling the service in a force-stopped app never finishes binding on a slow emulator, and Android then
# clears the setting, so the test must not force-stop here.)
gate_snapshot() { { echo "== $1 ($(date -u +%H:%M:%S))"; adb shell settings get secure enabled_accessibility_services; adb shell settings get secure accessibility_enabled; adb shell appops get "$PKG" ACCESS_RESTRICTED_SETTINGS 2>&1 | head -2; adb shell dumpsys accessibility 2>/dev/null | grep -i -E "qlipbod|Enabled services|Bound services" | head -6; } >> "$OUT/gate-settings.txt" 2>&1; }
a11y_bound() { adb shell dumpsys accessibility 2>/dev/null | grep -q "Bound services:{Service\[label=Qlipbod"; }
adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1
# Android 13+ keeps sideloaded apps from becoming accessibility services until "Allow restricted settings" is chosen; the same app op, set here.
adb shell appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.ClipboardCopyAccessibilityService" >/dev/null 2>&1
adb shell settings put secure accessibility_enabled 1 >/dev/null 2>&1
gate_snapshot "right after enabling"
check "S3a copy listening" "Android bound the accessibility service" 40 a11y_bound
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1   # the user returns to the app: the gate re-checks on resume
gate_snapshot "after returning to the app"
check "S3 service" "once everything is allowed the service starts and listens (service:listening)" 60 applog_has "service:listening"
# Keep the rest of the scenario independent of the accessibility service; later starts use the debug gate bypass.
adb shell settings put secure enabled_accessibility_services "" >/dev/null 2>&1

# ---------------------------------------------------------------- T1 scan-to-pair link
listen "$OUT/pair1.txt" --address "$HOST"
check "T1a link" "desktop printed a pairing link" 40 grep -q "qlipbod://pair" "$OUT/pair1.txt"
LINK="$(link_of "$OUT/pair1.txt")"
BASE_MS="$(now_ms)"
broadcast "-a dev.qlipbod.debug.PAIR --es link '$LINK'"
check "T1b app" "app paired (pair:ok)" 60 applog_has "pair:ok"
check "T1c desktop" "desktop reports the pairing" 30 grep -q "paired with" "$OUT/pair1.txt"
check "T1d connected" "phone connected to the desktop right after pairing" 60 connected_since "$BASE_MS"
[ "$(paired_count)" = "1" ] && pass "T1e trust" "exactly one paired device" || fail "T1e trust" "paired devices = $(paired_count)"

# ---------------------------------------------------------------- T2 / T3 clipboard both ways
TEXT_D="e2e-desktop-to-phone-$RANDOM"
printf '%s' "$TEXT_D" | xclip -selection clipboard -i
check "T2 desktop->phone" "phone received the desktop copy" 40 dump_has_received
TEXT_P="e2e-phone-to-desktop-$RANDOM"
broadcast "-a dev.qlipbod.debug.COPY --es text '$TEXT_P'"
check "T3 phone->desktop" "desktop clipboard holds the phone's copy" 40 desktop_clip_is "$TEXT_P"

# ---------------------------------------------------------------- T4 daemon restart, remembered address
kill "$DPID" 2>/dev/null; wait "$DPID" 2>/dev/null
RESTART_MS="$(now_ms)"
start_daemon
check "T4 daemon restart" "phone redialed the remembered address after the daemon restarted" 120 connected_since "$RESTART_MS"

# ---------------------------------------------------------------- T6 app restart
BEFORE_PID="$(app_pid)"
RESTART_MS="$(now_ms)"
adb shell am force-stop "$PKG"; sleep 2
adb shell am start -n "$PKG/.MainActivity" --ez skip_gate true >/dev/null 2>&1
check "T6a restart" "app process restarted" 30 app_restarted "$BEFORE_PID"
check "T6b reconnect" "phone reconnected to the remembered desktop after the app restarted" 120 connected_since "$RESTART_MS"

# ---------------------------------------------------------------- T22 share target (the most reliable way to send from the phone)
TEXT_S="e2e-share-$RANDOM"
adb shell "am start -n $PKG/.ShareReceiverActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '$TEXT_S'" >/dev/null 2>&1
check "T22 share" "text shared to Qlipbod reaches the desktop clipboard" 40 desktop_clip_is "$TEXT_S"

# ---------------------------------------------------------------- T7 expired and tampered links
EXPIRED="$(echo "$LINK" | sed -E 's/x=[0-9]+/x=1/')"
broadcast "-a dev.qlipbod.debug.PAIR --es link '$EXPIRED'"
check "T7a expired" "an expired link is rejected (pair:expired)" 30 applog_has "pair:expired"

listen "$OUT/pair2.txt" --address "$HOST"
check "T7b window" "a second pairing window opened" 40 grep -q "qlipbod://pair" "$OUT/pair2.txt"
LINK2="$(link_of "$OUT/pair2.txt")"
WRONG="$(echo "$LINK2" | sed -E 's/k=[A-Za-z0-9]+/k=ZZZZZZZZZZZZZZZZZZZZ/')"
FAILED_BEFORE="$(applog | grep -c 'pair:failed')"
broadcast "-a dev.qlipbod.debug.PAIR --es link '$WRONG'"
check "T7c wrong secret" "a wrong secret is rejected" 40 log_count_above "pair:failed" "$FAILED_BEFORE"
sleep 1  # let the app finish and release its one-pairing-at-a-time guard before the next attempt
grep -q "paired with" "$OUT/pair2.txt" && fail "T7d trust" "a wrong secret was accepted" || pass "T7d trust" "nothing trusted after the wrong secret"
broadcast "-a dev.qlipbod.debug.PAIR --es link '$LINK2'"
check "T7e retry" "the right secret still works while the window is open" 60 grep -q "paired with" "$OUT/pair2.txt"

# ---------------------------------------------------------------- T10b typed PIN hosted by the running daemon
listen "$OUT/pair3.txt" --no-qr --pairing-port 4344
check "T10a pin window" "the daemon hosts a typed-PIN window" 40 grep -q "PIN [0-9]" "$OUT/pair3.txt"
PIN="$(sed -n 's/.*PIN \([0-9]\{6\}\).*/\1/p' "$OUT/pair3.txt" | head -1)"
broadcast "-a dev.qlipbod.debug.PAIRPIN --es host $HOST --ei port 4344 --es pin $PIN"
check "T10b pin pairing" "the phone paired with the typed PIN" 60 grep -q "paired with" "$OUT/pair3.txt"

# ---------------------------------------------------------------- T23 join page (what a plain camera app opens)
cp "$APK" "$DATA/qlipbod.apk"
JOIN_OK_BEFORE="$(applog | grep -c 'pair:ok')"
listen "$OUT/pair4.txt" --address "$HOST"
check "T23a join page" "the QR points at the computer's join page" 40 grep -q "/join#" "$OUT/pair4.txt"
JOIN_URL="$(grep -o 'http://[^ ]*/join#[^ ]*' "$OUT/pair4.txt" | head -1)"
join_get() { curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:4345$1"; }
[ "$(join_get /join)" = "200" ] && pass "T23b page" "the join page is served" || fail "T23b page" "join page status $(join_get /join)"
[ "$(curl -s http://127.0.0.1:4345/app.apk | wc -c)" = "$(wc -c < "$APK")" ] && pass "T23c apk" "the computer serves its own APK byte for byte" || fail "T23c apk" "served APK size differs"
broadcast "-a dev.qlipbod.debug.PAIR --es link '$JOIN_URL'"
check "T23d pair via join URL" "the app pairs from the join page URL" 60 log_count_above "pair:ok" "$JOIN_OK_BEFORE"

# ---------------------------------------------------------------- T13 unpair from the phone
broadcast "-a dev.qlipbod.debug.UNPAIR"
check "T13a unpair" "the app forgot the computer (pair:unpaired)" 40 applog_has "pair:unpaired"
check "T13b disconnected" "the connection to the forgotten computer was closed" 40 no_connection

# ---------------------------------------------------------------- T24 phone-hosted pairing: the phone issues the invite, the computer joins
adb shell run-as "$PKG" rm -f files/qlipbod/debug-invite.txt >/dev/null 2>&1
broadcast "-a dev.qlipbod.debug.HOSTPAIR"
invite_ready() { adb exec-out run-as "$PKG" cat files/qlipbod/debug-invite.txt 2>/dev/null | grep -q 'qlipbod://pair'; }
check "T24a invite" "the phone opened an invite window" 60 invite_ready
LINK_H="$(adb exec-out run-as "$PKG" cat files/qlipbod/debug-invite.txt 2>/dev/null | tr -d '\r\n')"
PAIR_P="$(echo "$LINK_H" | sed -n 's/.*[?&]pp=\([0-9]*\).*/\1/p')"; SYNC_P="$(echo "$LINK_H" | sed -n 's/.*[?&]sp=\([0-9]*\).*/\1/p')"
adb forward "tcp:$PAIR_P" "tcp:$PAIR_P" >/dev/null 2>&1; adb forward "tcp:$SYNC_P" "tcp:$SYNC_P" >/dev/null 2>&1
LINK_L="$(echo "$LINK_H" | sed -E 's/([?&]a=)[^&]*/\1127.0.0.1/')"
HOST_JOIN_MS="$(now_ms)"
"$QLIPBOD" join "$LINK_L" --allow-loopback --data-dir "$DATA" > "$OUT/join1.txt" 2>&1
grep -q "paired with" "$OUT/join1.txt" && pass "T24b join" "qlipbod join paired with the phone's invite" || fail "T24b join" "$(tail -1 "$OUT/join1.txt" | cut -c1-120)"
check "T24c connected" "the computer connected to the phone it joined" 60 connected_since "$HOST_JOIN_MS"
check "T24d phone side" "the phone recorded the hosted pairing" 20 applog_has "pair:hosted-ok"

log "scenario finished"
exit "$FAILED"
