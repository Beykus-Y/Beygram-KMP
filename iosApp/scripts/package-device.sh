#!/usr/bin/env bash
# Package the iPhoneOS product; never export/sign or try to install it.
set -euo pipefail
app="${1:?BeyGram.app}"; output="${2:?output directory}"
mkdir -p "$output"
output="$(cd "$output" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
mkdir "$stage/Payload"
ditto --noextattr --norsrc "$app" "$stage/Payload/BeyGram.app"
a="$stage/Payload/BeyGram.app"; framework="$a/Frameworks/BeyGramKmp.framework"
test -s "$a/BeyGram"; test -s "$framework/BeyGramKmp"
plutil -lint "$a/Info.plist"
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$a/Info.plist")" = com.beykus.beygram.kmp.ios
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundlePackageType' "$a/Info.plist")" = APPL
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleSupportedPlatforms:0' "$a/Info.plist")" = iPhoneOS
test "$(/usr/libexec/PlistBuddy -c 'Print :UIBackgroundModes:0' "$a/Info.plist")" = audio
test -z "$(find "$a" -name embedded.mobileprovision -o -name _CodeSignature -o -name '*.p12' -o -name '.env')"
{
  for bin in "$a/BeyGram" "$framework/BeyGramKmp"; do
    echo "$(basename "$bin"):"
    xcrun lipo "$bin" -verify_arch arm64
    meta="$(xcrun vtool -show-build "$bin")"; echo "$meta"
    grep -Eq '^[[:space:]]+platform[[:space:]]+IOS[[:space:]]*$' <<<"$meta"
    sign="$(codesign -dvv "$bin" 2>&1 || true)"
    if ! grep -Eq 'not signed at all|Signature=adhoc' <<<"$sign"; then
      echo "Unexpected signer or unreadable signing status" >&2; exit 1
    fi
    if grep -q '^Authority=' <<<"$sign"; then echo "Signed identity found" >&2; exit 1; fi
    grep -E 'not signed at all|Signature=|TeamIdentifier=' <<<"$sign"
    xcrun otool -L "$bin"
  done
  xcrun otool -L "$a/BeyGram" | grep '@rpath/BeyGramKmp.framework/BeyGramKmp'
  xcrun otool -l "$a/BeyGram" | grep '@executable_path/Frameworks'
  xcrun nm "$framework/BeyGramKmp" > "$stage/td-symbols"
  if grep -Eq 'SimulatorWorkspaceFixture|BeyGramSimulatorFixtureViewController' "$stage/td-symbols"; then
    echo "Simulator test fixture leaked into device framework" >&2; exit 1
  fi
  if LC_ALL=C grep -aFq -- '--beygram-ui-test-fixture' "$a/BeyGram" ||
     LC_ALL=C grep -aFq -- '--beygram-ui-test-background-tone' "$a/BeyGram"; then
    echo "Simulator fixture launch argument leaked into device host" >&2; exit 1
  fi
  echo "Simulator fixture excluded from device host and framework"
  for symbol in td_create_client_id td_receive td_send; do
    grep -E "[[:space:]][Tt][[:space:]]_${symbol}$" "$stage/td-symbols"
  done
} > "$output/device-validation.txt"
(cd "$stage" && /usr/bin/zip -qry "$output/BeyGram.ipa" Payload)
python3 - "$output/BeyGram.ipa" <<'PY'
import plistlib,sys,zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    names=z.namelist()
    assert z.testzip() is None
    assert all(n.startswith("Payload/") and ".." not in n.split("/") for n in names)
    assert len(names)==len(set(names))
    p=plistlib.loads(z.read("Payload/BeyGram.app/Info.plist"))
    assert p["CFBundleExecutable"]=="BeyGram"
    assert p.get("CADisableMinimumFrameDurationOnPhone") is True
    assert z.getinfo("Payload/BeyGram.app/BeyGram").file_size > 10000
    assert z.getinfo("Payload/BeyGram.app/Frameworks/BeyGramKmp.framework/BeyGramKmp").file_size > 1_000_000
PY
(cd "$output" && shasum -a 256 BeyGram.ipa | tee SHA256SUMS)
