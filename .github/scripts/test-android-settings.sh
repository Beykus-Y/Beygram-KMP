#!/usr/bin/env bash
set -euo pipefail

# The same disposable emulator and prebuilt test APK as kmp-smoke. The test
# drives the real App/settings dialog, with only synthetic offline gateways.
test_class=com.beykus.beygram.kmp.android.SettingsCompactAndroidTest
test_method=compactSettingsRootOpensRealControlsAndNativeBackReturnsToRoot
test_runner=com.beykus.beygram.kmp.sandbox.test/androidx.test.runner.AndroidJUnitRunner
test_log="$(mktemp)"
trap 'rm -f "$test_log"' EXIT

instrument_exit=0
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log" || instrument_exit=$?
mkdir -p build/settings-proof-android
for frame in settings-compact-root settings-compact-ghost settings-compact-notifications; do
    if ! adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/settings-proof-android/$frame.png"; then
        rm -f "build/settings-proof-android/$frame.png"
    fi
done
test "$instrument_exit" -eq 0
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
for frame in settings-compact-root settings-compact-ghost settings-compact-notifications; do
    test -s "build/settings-proof-android/$frame.png"
done
