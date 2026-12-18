#!/usr/bin/env bash
set -euo pipefail

# Disposable offline emulator; target the actual sandbox launcher, never an installed user package.
package=com.beykus.beygram.kmp.sandbox
activity="$package/com.beykus.beygram.kmp.android.MainActivity"
prefs=shared_prefs/beygram_kmp_appearance.xml
dump=/sdcard/kmp-appearance-qa.xml
mkdir -p build/appearance-proof
snapshot="$(mktemp)"
trap 'rm -f "$snapshot"' EXIT

read_bounds() {
  local text="$1"
  for i in {1..9}; do
    if adb shell uiautomator dump "$dump" >/dev/null 2>&1 && adb shell cat "$dump" > "$snapshot"; then
      if python3 - "$snapshot" "$text" <<'PY'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1])
for node in root.iter('node'):
    if node.get('text') != sys.argv[2] and node.get('content-desc') != sys.argv[2]:
        continue
    coordinates = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    if coordinates:
        x0,y0,x1,y1 = map(int, coordinates.groups())
        if x1>x0 and y1>y0:
            print((x0+x1)//2, (y0+y1)//2)
            sys.exit(0)
sys.exit(1)
PY
      then return; fi
    fi
    sleep 1
  done
  printf 'Appearance label not found: %s\n' "$text" >&2
  return 1
}
tap() {
  local xy
  xy="$(read_bounds "$1")"
  # This command expands two integers validated above, not arbitrary UI text.
  adb shell input tap $xy
}
assert_saved() {
  for i in {1..12}; do
    if adb shell run-as "$package" cat "$prefs" 2>/dev/null | grep -Fq "<string name=\"workspace\">$1</string>"; then return; fi
    sleep 1
  done
  echo 'Appearance setting was not persisted' >&2
  return 1
}
capture() {
  local file="build/appearance-proof/$1.png"
  adb exec-out screencap -p > "$file"
  python3 - "$file" <<'PY'
import struct,sys
with open(sys.argv[1],'rb') as f: png=f.read(24)
assert png[:8] == b'\x89PNG\r\n\x1a\n'
width,height=struct.unpack('>II',png[16:24])
assert width >= 320 and height > width
print(f'Captured full native emulator screen: {width}x{height}')
PY
}
tap "Appearance"
tap "AMOLED black"
assert_saved '1:Amoled:LiquidGlass'
capture native-appearance-liquid-amoled
tap "Done"
read_bounds "Telegram API ID" >/dev/null
sleep 0.5
capture native-launcher-amoled-system-bars
tap "Appearance"
tap "Material 3"
assert_saved '1:Amoled:Material'
tap "Done"
adb shell am force-stop "$package"
adb shell am start -W -n "$activity"
tap "Appearance"
assert_saved '1:Amoled:Material'
# The next selection carries the loaded material style forward on the new process.
tap "Light"
assert_saved '1:Light:Material'
capture native-appearance-material-light
tap "Done"
read_bounds "Telegram API ID" >/dev/null
sleep 0.5
capture native-launcher-light-system-bars
tap "Appearance"
tap "Follow system"
tap "Liquid Glass"
assert_saved '1:System:LiquidGlass'
tap "Done"
