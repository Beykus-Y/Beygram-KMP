#!/usr/bin/env bash
set -euo pipefail
apk="${1:-androidApp/build/outputs/apk/debug/androidApp-debug.apk}"
adb install "$apk"
adb shell am start -W -n com.beykus.beygram.kmp.sandbox/com.beykus.beygram.kmp.android.MainActivity
for i in {1..25}; do
  adb shell uiautomator dump /sdcard/kmp-launch.xml >/dev/null
  ui=$(adb shell cat /sdcard/kmp-launch.xml)
  if [[ "$ui" == *"TDLib 1.8.71"* && ( "$ui" == *"Telegram API ID"* || "$ui" == *"Номер телефона с кодом страны"* || "$ui" == *"Phone number with country code"* ) ]]; then
    echo "Installed launcher shows native TDLib version and unauthenticated form"
    exit 0
  fi
  sleep 1
done
echo "Expected launcher did not appear" >&2
exit 1
