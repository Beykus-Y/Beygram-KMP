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

# Looks up a UI element by Compose testTag exposed as Android resource-id
# (testTagsAsResourceId = true on the app root), falling back to content-desc/text
# (current Russian labels and legacy English ones) for older builds.
read_bounds() {
  local tag="$1"
  shift || true
  local fallbacks=("$@")
  for i in {1..9}; do
    if adb shell uiautomator dump "$dump" >/dev/null 2>&1 && adb shell cat "$dump" > "$snapshot"; then
      if python3 - "$snapshot" "$tag" "${fallbacks[@]}" <<'PY'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1])
tag = sys.argv[2]
fallbacks = set(sys.argv[3:])
for node in root.iter('node'):
    rid = node.get('resource-id') or ''
    desc = node.get('content-desc') or ''
    text = node.get('text') or ''
    if not (rid == tag or rid.endswith('/' + tag) or desc in fallbacks or text in fallbacks or desc == tag or text == tag):
        continue
    coordinates = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    if coordinates:
        x0, y0, x1, y1 = map(int, coordinates.groups())
        if x1 > x0 and y1 > y0:
            print((x0 + x1) // 2, (y0 + y1) // 2)
            sys.exit(0)
sys.exit(1)
PY
      then return; fi
      # The dialog's choice list scrolls on short screens. Locate its actual
      # accessible viewport, never tap guessed coordinates or skip a choice.
      if [[ "$tag" == appearanceStyle* || "$tag" == appearanceChoice* ]]; then
        local swipe
        if swipe="$(python3 - "$snapshot" "$tag" <<'PYSCROLL'
import re, sys, xml.etree.ElementTree as ET
candidates = []
for node in ET.parse(sys.argv[1]).iter('node'):
    if node.get('scrollable') != 'true':
        continue
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    if match:
        x0,y0,x1,y1 = map(int, match.groups())
        if x1-x0 >= 48 and y1-y0 >= 96:
            candidates.append((y1-y0,x0,y0,x1,y1))
if not candidates:
    sys.exit(1)
height,x0,y0,x1,y1 = max(candidates)
x = (x0+x1)//2
start,end = y0+3*height//4, y0+height//4
if sys.argv[2].startswith('appearanceChoice'):
    start,end=end,start
print(x,start,x,end)
PYSCROLL
)"; then
          adb shell input swipe $swipe 350 >&2
        fi
      fi
    fi
    sleep 1
  done
  adb exec-out screencap -p > "build/appearance-proof/failure-$tag.png" || true
  cp "$snapshot" "build/appearance-proof/failure-$tag.xml" || true
  printf 'Appearance element not found: %s\n' "$tag" >&2
  return 1
}
tap() {
  local xy
  xy="$(read_bounds "$@")"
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
tap appearanceNavButton "Оформление" "Appearance"
tap appearanceChoiceAmoled "AMOLED" "AMOLED black"
assert_saved '1:Amoled:LiquidGlass'
capture native-appearance-liquid-amoled
tap appearanceDone "Готово" "Done"
read_bounds loginField "Telegram API ID" "API ID Telegram" >/dev/null
sleep 0.5
capture native-launcher-amoled-system-bars
tap appearanceNavButton "Оформление" "Appearance"
tap appearanceStyleMaterial "Material 3"
assert_saved '1:Amoled:Material'
tap appearanceDone "Готово" "Done"
adb shell am force-stop "$package"
adb shell am start -W -n "$activity"
tap appearanceNavButton "Оформление" "Appearance"
assert_saved '1:Amoled:Material'
# The next selection carries the loaded material style forward on the new process.
tap appearanceChoiceLight "Светлая" "Light"
assert_saved '1:Light:Material'
capture native-appearance-material-light
tap appearanceDone "Готово" "Done"
read_bounds loginField "Telegram API ID" "API ID Telegram" >/dev/null
sleep 0.5
capture native-launcher-light-system-bars
tap appearanceNavButton "Оформление" "Appearance"
tap appearanceChoiceSystem "Как в системе" "Follow system"
tap appearanceStyleLiquidGlass "Liquid Glass"
assert_saved '1:System:LiquidGlass'
tap appearanceDone "Готово" "Done"
