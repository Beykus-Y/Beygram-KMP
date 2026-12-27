#!/usr/bin/env bash
set -eu -o pipefail
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk >/dev/null
adb install -r androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk >/dev/null
adb shell am instrument -w -r -e class 'com.beykus.beygram.kmp.android.MobileAppTest#musicPlaysThroughAndroidDecoderAndPausesFromChat' com.beykus.beygram.kmp.sandbox.test/androidx.test.runner.AndroidJUnitRunner | tee music-test-result.txt
grep -F 'OK (1 test)' music-test-result.txt
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat files/music-android.png > music-android.png
test -s music-android.png
for frame in music-home-android music-home-playing-android; do
    adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "$frame.png"
    test -s "$frame.png"
done
