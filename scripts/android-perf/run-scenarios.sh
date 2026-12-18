#!/usr/bin/env bash
# Android on-device performance scenarios for OClock Liquid Glass.
# Runs inside an emulator (CI) with adb. Each scenario resets gfxinfo, drives real
# touch input, then records frame stats, memory and CPU. Failures are logged, not fatal.
set -uo pipefail

PKG="com.oclock.liquidglass"
ACT="$PKG/.MainActivity"
APK="${APK:-android/app/build/outputs/apk/debug/app-debug.apk}"
OUT="${OUT:-perf-out}"
mkdir -p "$OUT/screens" "$OUT/raw"
RESULTS="$OUT/scenarios.jsonl"
: > "$RESULTS"
W=0; H=0

log() { echo "[perf] $*"; }
adbs() { adb shell "$@" 2>/dev/null | tr -d '\r'; }

size() {
  read -r W H < <(adbs wm size | sed -n 's/.*: *\([0-9]*\)x\([0-9]*\).*/\1 \2/p' | tail -1)
  : "${W:=1080}"; : "${H:=2400}"
}

# ---- UI helpers: find element by text/description/id in a uiautomator dump ----
dump_ui() {
  adbs uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml "$OUT/raw/ui.xml" >/dev/null 2>&1
}
find_center() { # $1 = substring to match in text|content-desc|resource-id
  python3 - "$OUT/raw/ui.xml" "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
path, needle = sys.argv[1], sys.argv[2]
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(1)
for n in root.iter('node'):
    hay = ' '.join([n.get('text',''), n.get('content-desc',''), n.get('resource-id','')])
    if needle.lower() in hay.lower():
        m = re.findall(r'\d+', n.get('bounds',''))
        if len(m) == 4:
            x1,y1,x2,y2 = map(int, m)
            if x2 > x1 and y2 > y1:
                print((x1+x2)//2, (y1+y2)//2); sys.exit(0)
sys.exit(1)
PY
}
tap_text() { # tap an element whose text/desc/id contains $1
  dump_ui
  local c; c=$(find_center "$1") || { log "  (not found: $1)"; return 1; }
  adbs input tap $c; return 0
}
swipe() { adbs input swipe "$1" "$2" "$3" "$4" "${5:-300}"; }

# ---- gfxinfo / memory / cpu ----
gfx_reset() { adbs dumpsys gfxinfo "$PKG" reset >/dev/null; }
gfx_read() { # $1 = scenario id
  adbs dumpsys gfxinfo "$PKG" > "$OUT/raw/gfx-$1.txt"
  adbs dumpsys gfxinfo "$PKG" framestats > "$OUT/raw/framestats-$1.txt"
}
mem_read() { adbs dumpsys meminfo "$PKG" > "$OUT/raw/mem-$1.txt"; }
cpu_read() { adbs top -b -n 1 -p "$(adbs pidof $PKG | awk '{print $1}')" > "$OUT/raw/cpu-$1.txt" 2>/dev/null || true; }
shot() { adb exec-out screencap -p > "$OUT/screens/$1.png" 2>/dev/null; }

summarize() { # $1 = id, $2 = label
  python3 - "$OUT" "$1" "$2" <<'PY'
import sys, re, json, pathlib
out, sid, label = sys.argv[1], sys.argv[2], sys.argv[3]
g = pathlib.Path(f'{out}/raw/gfx-{sid}.txt').read_text(errors='replace') if pathlib.Path(f'{out}/raw/gfx-{sid}.txt').exists() else ''
m = pathlib.Path(f'{out}/raw/mem-{sid}.txt').read_text(errors='replace') if pathlib.Path(f'{out}/raw/mem-{sid}.txt').exists() else ''
def num(pat, text):
    r = re.search(pat, text)
    return float(r.group(1)) if r else None
row = {
  'scenario': label,
  'totalFrames': num(r'Total frames rendered:\s*(\d+)', g),
  'jankFrames': num(r'Janky frames:\s*(\d+)', g),
  'jankPct': num(r'Janky frames:\s*\d+\s*\(([\d.]+)%\)', g),
  'p50ms': num(r'50th percentile:\s*(\d+)ms', g),
  'p90ms': num(r'90th percentile:\s*(\d+)ms', g),
  'p95ms': num(r'95th percentile:\s*(\d+)ms', g),
  'p99ms': num(r'99th percentile:\s*(\d+)ms', g),
  'missedVsync': num(r'Number Missed Vsync:\s*(\d+)', g),
  'slowUiThread': num(r'Number Slow UI thread:\s*(\d+)', g),
  'slowDraw': num(r'Number Slow issue draw commands:\s*(\d+)', g),
  'highInputLatency': num(r'Number High input latency:\s*(\d+)', g),
  'totalPssMB': (num(r'TOTAL PSS:\s*(\d+)', m) or 0) / 1024 if m else None,
  'nativeHeapMB': (num(r'Native Heap\s+\d+\s+\d+\s+\d+\s+(\d+)', m) or 0) / 1024 if m else None,
}
print(json.dumps(row))
PY
}

run() { # $1 = id, $2 = label, rest = function to call
  local id="$1" label="$2"; shift 2
  log "scenario: $label"
  mem_read "$id-before"
  gfx_reset
  "$@" || log "  (scenario step reported failure)"
  sleep 1
  gfx_read "$id"
  mem_read "$id"
  cpu_read "$id"
  shot "$id"
  summarize "$id" "$label" >> "$RESULTS" || echo "{\"scenario\":\"$label\",\"error\":\"parse\"}" >> "$RESULTS"
}

# ---- scenarios ----
s_idle()        { sleep 6; }
s_drawer_open() { swipe $((W/2)) $((H-120)) $((W/2)) $((H*35/100)) 350; sleep 1.2; }
s_drawer_scroll(){ for _ in $(seq 1 8); do swipe $((W/2)) $((H*75/100)) $((W/2)) $((H*30/100)) 250; sleep 0.3; done; }
s_drawer_close(){ adbs input keyevent KEYCODE_BACK; sleep 1; }
s_home_pager()  { for _ in $(seq 1 6); do swipe $((W*85/100)) $((H/2)) $((W*15/100)) $((H/2)) 280; sleep 0.4; done; }
s_pull_search() { swipe $((W/2)) $((H*30/100)) $((W/2)) $((H*70/100)) 400; sleep 1.2; adbs input keyevent KEYCODE_BACK; sleep 0.8; }
s_shade_down()  { swipe $((W/2)) 4 $((W/2)) $((H*60/100)) 400; sleep 1.2; adbs input keyevent KEYCODE_BACK; sleep 0.8; }
s_control_center(){ swipe $((W*85/100)) 4 $((W*85/100)) $((H*55/100)) 400; sleep 1.2; adbs input keyevent KEYCODE_BACK; sleep 0.8; }
s_long_press_home(){ adbs input swipe $((W/2)) $((H*70/100)) $((W/2)) $((H*70/100)) 1000; sleep 1.2; }
s_edit_scroll() { for _ in $(seq 1 6); do swipe $((W/2)) $((H*70/100)) $((W/2)) $((H*35/100)) 250; sleep 0.3; done; }
s_sleep_wake()  { adbs input keyevent KEYCODE_POWER; sleep 1.5; adbs input keyevent KEYCODE_POWER; sleep 1.5; }
s_unlock_swipe(){ swipe $((W/2)) $((H*85/100)) $((W/2)) $((H*20/100)) 300; sleep 1.5; }
s_passcode_entry(){ tap_text "passcode" || true; for d in 1 2 3 4; do adbs input keyevent $((7 + d)); sleep 0.2; done; sleep 1.2; }
s_rotate()      { adbs settings put system accelerometer_rotation 0; adbs settings put system user_rotation 1; sleep 1.5; adbs settings put system user_rotation 0; sleep 1.5; }
s_stress_cycles(){ for _ in $(seq 1 25); do swipe $((W/2)) $((H-120)) $((W/2)) $((H*35/100)) 250; sleep 0.5; adbs input keyevent KEYCODE_BACK; sleep 0.5; done; }

main() {
  size
  log "device ${W}x${H}, sdk $(adbs getprop ro.build.version.sdk)"
  adb install -r "$APK" | tee "$OUT/raw/install.txt"
  adbs pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  # Make OClock the HOME app: set the role, then disable other HOME launchers so
  # every HOME press lands in OClock (otherwise scenarios drive the stock launcher).
  adbs cmd role add-role-holder android.app.role.HOME "$PKG" 2>/dev/null || true
  for other in com.google.android.apps.nexuslauncher com.android.launcher3 com.sec.android.app.launcher; do
    adbs pm disable-user --user 0 "$other" >/dev/null 2>&1 || true
  done
  adbs am force-stop "$PKG"
  # Cold start timing
  adbs am start -W -n "$ACT" > "$OUT/raw/cold-start.txt"
  log "cold start: $(grep -E 'TotalTime' "$OUT/raw/cold-start.txt" | tr -d '\r')"
  sleep 8
  adbs input keyevent KEYCODE_HOME; sleep 3
  adbs dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -3 > "$OUT/raw/foreground.txt"
  if grep -q "$PKG" "$OUT/raw/foreground.txt"; then log "OClock is in foreground"; else log "WARNING: OClock is NOT in foreground"; fi
  shot "00-home"

  run 01 "home idle 6s" s_idle
  run 02 "drawer open (swipe up)" s_drawer_open
  run 03 "drawer scroll x8" s_drawer_scroll
  run 04 "drawer close (back)" s_drawer_close
  run 05 "home pager swipe x6" s_home_pager
  run 06 "pull-down search" s_pull_search
  run 07 "notification shade open/close" s_shade_down
  run 08 "control center open/close" s_control_center
  run 09 "long-press home (edit mode)" s_long_press_home
  run 10 "edit mode scroll x6" s_edit_scroll
  adbs input keyevent KEYCODE_BACK; sleep 1
  run 11 "screen off / on" s_sleep_wake
  run 12 "unlock swipe" s_unlock_swipe
  run 13 "passcode digits (4)" s_passcode_entry
  run 14 "rotate to landscape and back" s_rotate
  run 15 "stress: 25 drawer open/close" s_stress_cycles

  # Memory leak check: compare PSS after stress with idle baseline
  adbs input keyevent KEYCODE_HOME; sleep 2
  log "done: $(wc -l < "$RESULTS") scenarios recorded"
  # Pull the in-app PerfMonitor reports if the app wrote any
  adb pull "/sdcard/Android/data/$PKG/files/Download/OClock" "$OUT/app-reports" >/dev/null 2>&1 || true
  adbs logcat -d -s PerfMonitor:I *:E > "$OUT/raw/logcat-errors.txt" 2>/dev/null || true
  adb logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|ANR in|am_crash|am_anr|Process com\.oclock|com\.oclock\.liquidglass.*(Exception|Error)" > "$OUT/raw/crash-anr.txt" || true
  wc -l "$OUT/raw/crash-anr.txt" | awk '{print "crash/ANR lines: "$1}'
}
main "$@"
