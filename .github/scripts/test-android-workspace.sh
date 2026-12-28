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
# Capture the actual compact frames before failing the test result checks;
# a failed title/layout assertion should leave evidence, not a fake success.
instrument_exit=0
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log" || instrument_exit=$?
mkdir -p build/chat-media-proof
for frame in compact-chat-list compact-chat-thread; do
    if ! adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"; then
        rm -f "build/chat-media-proof/$frame.png"
    fi
done
test "$instrument_exit" -eq 0
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
for frame in compact-chat-list compact-chat-thread; do
    test -s "build/chat-media-proof/$frame.png"
done
if cmp -s build/chat-media-proof/compact-chat-list.png build/chat-media-proof/compact-chat-thread.png; then
    echo "Compact list and thread proof are byte-identical; refusing stale render evidence" >&2
    exit 1
fi

# Exact compact historical search path, including real system Back.
test_class=com.beykus.beygram.kmp.android.ChatSearchAndroidTest
test_method=compactChatSearchUsesScopedResultsAndRestoresLatest
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"

# Run the real compact contacts and archive entrypoints, including native Back.
for test_spec in \
    'ContactsAndroidTest#compactChatListOpensAddressBookAndNavigatesToNonloadedPrivateChat' \
    'ChatArchiveAndroidTest#compactArchiveViewLoadsAndMovesChatsThroughGateway'; do
    test_class="com.beykus.beygram.kmp.android.${test_spec%#*}"
    test_method="${test_spec#*#}"
    adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
    grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
    grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
    grep -Fxq 'OK (1 test)' "$test_log"
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
done

# Stage the original synthetic Ogg Opus bytes once, for both the media cache
# fixture and the real Android App/MediaPlayer playback route.
base64 -d composeApp/src/desktopTest/resources/chat-voice.ogg.b64 | adb shell -T run-as com.beykus.beygram.kmp.sandbox sh -c '"cat > files/original-voice.ogg"'
test_class=com.beykus.beygram.kmp.android.ChatMediaAppAndroidTest
test_method=opensPhotoAndRequestsVoiceOnlyAfterExplicitDownload
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
mkdir -p build/chat-media-proof
for frame in chat-media-viewer chat-media-progress chat-media-cached; do
    adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"
    test -s "build/chat-media-proof/$frame.png"
done

test_class=com.beykus.beygram.kmp.android.ChatVoiceNativeAndroidTest
test_method=playRealOggVoicePauseResumeAndLeaveChat
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat files/chat-media-voice.png > build/chat-media-proof/chat-media-voice.png
test -s build/chat-media-proof/chat-media-voice.png

# Test the real Android notification manager under a synthetic identity hold.
# This grant is scoped to the disposable sandbox package only.
adb shell pm grant com.beykus.beygram.kmp.sandbox android.permission.POST_NOTIFICATIONS
test_class=com.beykus.beygram.kmp.android.NotificationIdentityHoldAndroidTest
test_method=withdrawsNativeNotificationWithoutResettingSameIdentityAlertHistory
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"

# Compact pinned-message context is an actual App route, not a component-only test.
test_class=com.beykus.beygram.kmp.android.PinnedMessagesAndroidTest
test_method=compactPinnedPreviewShowsExplicitContextAndDoesNotReplaceComposer
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"


# Calls tab exercises the real App host and Back route with synthetic metadata.
test_class=com.beykus.beygram.kmp.android.CallHistoryAndroidTest
test_method=compactCallsReadOnlyRouteAndNativeBack
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f files/compact-call-history.png
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat files/compact-call-history.png > build/chat-media-proof/compact-call-history.png
test -s build/chat-media-proof/compact-call-history.png

# Compare actual Android App composition with the original's synthetic list.
# Collect frames even if the later geometry/selection assertion fails; no stale proof.
test_class=com.beykus.beygram.kmp.android.CompactChatListProofAndroidTest
for mode in Light Dark; do
    test_method="originalLikeCompactList${mode}AndRealFolderSelection"
    frame="compact-chat-original-list-${mode,,}"
    adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
    set +e
    adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
    instrument_exit=$?
    set -e
    if ! adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"; then
        rm -f "build/chat-media-proof/$frame.png"
    fi
    test "$instrument_exit" -eq 0
    grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
    grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
    grep -Fxq 'OK (1 test)' "$test_log"
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
    test -s "build/chat-media-proof/$frame.png"
done
if cmp -s build/chat-media-proof/compact-chat-original-list-light.png build/chat-media-proof/compact-chat-original-list-dark.png; then
    echo "Original-style light/dark list proof is identical" >&2
    exit 1
fi

# Runtime typography on actual Android's default family, same source fixture;
# delete previous evidence before the exact method, including failed renders.
test_class=com.beykus.beygram.kmp.android.CompactChatTypographyAndroidTest
test_method=compactLiquidGlassUsesSourceFamilyTrackingAndReadableMetadata
frame=compact-chat-typography-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
instrument_exit=0
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log" || instrument_exit=$?
if ! adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"; then
    rm -f "build/chat-media-proof/$frame.png"
fi
test "$instrument_exit" -eq 0
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
test -s "build/chat-media-proof/$frame.png"

# Real Android App text engine: a masked native projection with overlapping
# styles, unchanged composer and no stale or synthetic screenshot evidence.
test_class=com.beykus.beygram.kmp.android.IncomingFormattingAndroidTest
test_method=compactNativeProjectionRendersOverlappingStylesAndMaskedText
frame=compact-incoming-formatting
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"
test -s "build/chat-media-proof/$frame.png"
# Native per-chat mute: inherited scope, actual compact row action and one explicit native setter.
test_class=com.beykus.beygram.kmp.android.ChatMuteAndroidTest
test_method=inheritedMutedRowAndExplicitUnmuteAreNative
for frame in chat-mute-android-inherited chat-mute-android-menu; do
    adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
done
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
for frame in chat-mute-android-inherited chat-mute-android-menu; do
    out="build/chat-media-proof/$frame.png"
    adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "$out"
    if [[ "$(od -An -N8 -tx1 "$out" | tr -d '[:space:]')" != 89504e470d0a1a0a ]]; then
        rm -f "$out"
        exit 1
    fi
done

# Compact chat settings use the real owner/native gateway; no live account or signals.
test_class=com.beykus.beygram.kmp.android.GhostChatExceptionAndroidTest
test_method=compactChatSettingsSetsBlockAndSettingsInheritRemovesIt
frame=compact-chat-ghost-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
out="build/chat-media-proof/$frame.png"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "$out"
if [[ "$(od -An -N8 -tx1 "$out" | tr -d '[:space:]')" != 89504e470d0a1a0a ]]; then
    rm -f "$out"
    exit 1
fi

# Exact global history jump and native Back; preserve actual failure evidence.
test_class=com.beykus.beygram.kmp.android.GlobalMessageNavigationAndroidTest
test_method=exactGlobalMessageAndNativeBackReturnLatestThenSearch
frame=global-message-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png" "files/$frame-failure.png" "files/$frame-diagnostic.txt"
instrument_exit=0
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log" || instrument_exit=$?
for proof in "$frame.png" "$frame-failure.png" "$frame-diagnostic.txt"; do
    out="build/chat-media-proof/$proof"
    if ! adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$proof" > "$out"; then
        rm -f "$out"
        continue
    fi
    # adb exec-out can report success while writing remote cat/run-as error
    # text to stdout. Never publish that text as PNG evidence or a diagnostic.
    case "$proof" in
        *.png)
            if [[ "$(od -An -N8 -tx1 "$out" | tr -d '[:space:]')" != 89504e470d0a1a0a ]]; then
                rm -f "$out"
            fi
            ;;
        *-diagnostic.txt)
            if ! grep -q '^Global navigation route:' "$out"; then
                rm -f "$out"
            fi
            ;;
    esac
done
if test -f "build/chat-media-proof/$frame-diagnostic.txt"; then
    cat "build/chat-media-proof/$frame-diagnostic.txt"
fi
test "$instrument_exit" -eq 0
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
test -s "build/chat-media-proof/$frame.png"

# Actual ordinary private bot metadata and draft-only command picker.
test_class=com.beykus.beygram.kmp.android.BotCommandMenuAndroidTest
test_method=compactBotCommandsInsertWithoutSending
frame=bot-command-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"
test "$(od -An -N8 -tx1 "build/chat-media-proof/$frame.png" | tr -d '[:space:]')" = 89504e470d0a1a0a

# Actual compact unread actions and the count-independent manual dot.
test_class=com.beykus.beygram.kmp.android.ChatListUnreadAndroidTest
test_method=compactManualUnreadUsesScopedActionAndIndependentDot
frame=compact-chat-mark-unread-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"
test "$(od -An -N8 -tx1 "build/chat-media-proof/$frame.png" | tr -d '[:space:]')" = 89504e470d0a1a0a

# Real Android rename via server folder manager and pinned native DTOs.
test_class=com.beykus.beygram.kmp.android.FolderRenameAndroidTest
test_method=compactFolderManagerRenamesNativeFolder
frame=folder-rename-android
adb shell run-as com.beykus.beygram.kmp.sandbox rm -f "files/$frame.png"
adb shell am instrument -w -r -e class "$test_class#$test_method" "$test_runner" | tr -d '\r' | tee "$test_log"
grep -Fxq "INSTRUMENTATION_STATUS: test=$test_method" "$test_log"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$test_log"
grep -Fxq 'OK (1 test)' "$test_log"
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$test_log"
adb exec-out run-as com.beykus.beygram.kmp.sandbox cat "files/$frame.png" > "build/chat-media-proof/$frame.png"
test "$(od -An -N8 -tx1 "build/chat-media-proof/$frame.png" | tr -d '[:space:]')" = 89504e470d0a1a0a
