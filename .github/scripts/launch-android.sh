#!/usr/bin/env bash
set -euo pipefail
apk="${1:-androidApp/build/outputs/apk/debug/androidApp-debug.apk}"
adb install "$apk"
adb shell am start -W -n com.beykus.beygram.kmp.sandbox/com.beykus.beygram.kmp.android.MainActivity
# ActivityManager's OK is not an accessibility readiness barrier. A cold
# emulator may report a null UiAutomation root before the first real frame.
# Remove any previous dump and never accept stale/partial output.
deadline=$((SECONDS + 90))
for i in {1..25}; do
  remaining=$((deadline - SECONDS))
  (( remaining > 0 )) || break
  (( remaining <= 10 )) || remaining=10
  if ui=$(timeout --kill-after=2s "${remaining}s" adb shell 'rm -f /sdcard/kmp-launch.xml && uiautomator dump /sdcard/kmp-launch.xml >/dev/null && cat /sdcard/kmp-launch.xml'); then
    if python3 -c 'import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.stdin).getroot()
except ET.ParseError:
    sys.exit(1)
sys.exit(0 if root.tag == "hierarchy" and root.find(".//node") is not None else 1)' <<<"$ui"; then
      if [[ "$ui" == *"TDLib 1.8.71"* && ( "$ui" == *"Telegram API ID"* || "$ui" == *"Номер телефона с кодом страны"* || "$ui" == *"Phone number with country code"* ) ]]; then
        echo "Installed launcher shows native TDLib version and unauthenticated form"
        exit 0
      fi
      echo "Launcher attempt $i: native version/form not displayed yet" >&2
    else
      echo "Launcher attempt $i: incomplete or empty UI hierarchy" >&2
    fi
  else
    status=$?
    echo "Launcher attempt $i: fresh UI dump unavailable (exit $status)" >&2
  fi
  (( SECONDS < deadline )) || break
  sleep 1
done
echo "Expected launcher did not appear" >&2
exit 1
