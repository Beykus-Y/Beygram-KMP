#!/usr/bin/env bash
set -euo pipefail

# Both APKs must come from the same pre-emulator Gradle build. Do not let another Gradle
# invocation re-sign/reinstall the app or silently report success with no executed tests.
test_apk=androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
test_class=com.beykus.beygram.kmp.android.MobileAppTest
test_method=launcherWorkspaceOpensChatAndUsesExplicitSend
test_runner=com.beykus.beygram.kmp.sandbox.test/androidx.test.runner.AndroidJUnitRunner
test_log="$(mktemp)"
trap 'rm -f "$test_log"' EXIT

test -f "$test_apk"
adb install -t "$test_apk"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
