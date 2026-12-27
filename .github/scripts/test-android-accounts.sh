#!/usr/bin/env bash
set -euo pipefail

# Run only against the already-built and installed disposable sandbox app/test APK.
test_apk=androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
test_runner=com.beykus.beygram.kmp.sandbox.test/androidx.test.runner.AndroidJUnitRunner
test_log="$(mktemp)"
trap 'rm -f "$test_log"' EXIT
test -f "$test_apk"
adb shell pm grant com.beykus.beygram.kmp.sandbox android.permission.POST_NOTIFICATIONS
test_class=com.beykus.beygram.kmp.android.AndroidSerialAccountAndroidTest
for test_method in serialAccountSelectorKeepsDraftAndOwnerFencesAcrossSwitchAndRestore overlappingRealHostsCannotTakeTheCurrentEditorOrCancelItsOwner registeredMissingDatabaseAndInterruptedUnregisteredAddAreNeverRecreated missingRegistryAndAliasedDirectoryFailClosedBeforeNativeCreation; do
    adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
    grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
    grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
    grep -Fxq 'OK (1 test)' "$test_log"
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
done

test_class=com.beykus.beygram.kmp.android.NotificationAccountIsolationAndroidTest
test_method=staleHostCannotDetachRenderOrRebindSameControllerEpochAndSlot
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
