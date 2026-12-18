#!/usr/bin/env bash
set -euo pipefail
# Only called on newly created GitHub Android emulators; no production installation or external request.
apk=androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
test -f "$apk"; adb install -t "$apk"
log="$(mktemp)"; trap 'rm -f "$log"' EXIT
method=launcherEntryAndSignerAreRealButDebugUpdatesAreNotInstallable
adb shell am instrument -w -r -e class "com.beykus.beygram.kmp.android.UpdateEntryTest#$method" \
    com.beykus.beygram.kmp.sandbox.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$method" "$log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$log"
grep -Fxq 'OK (1 test)' "$log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$log"
