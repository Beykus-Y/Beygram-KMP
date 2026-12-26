#!/usr/bin/env bash
set -euo pipefail

# Disposable GitHub-hosted CI only: the smoke must not access any actual user
# session, host Java executable or network. Never run this privileged namespace
# setup on the user's machine or production server.
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
[[ "$(uname -m)" == x86_64 ]]
commit="$(git rev-parse HEAD)"
[[ "$commit" =~ ^[0-9a-f]{40}$ ]]
build_root=composeApp/build/compose/binaries/main/app
test -d "$build_root"
mapfile -d '' -t launchers < <(find "$build_root" -type f -path '*/bin/BeyGram-KMP' -print0)
[[ ${#launchers[@]} -eq 1 ]] || { echo "Expected exactly one Linux Compose launcher." >&2; exit 1; }
image="$(realpath "$(dirname "$(dirname "${launchers[0]}")")")"
[[ "$(basename "$image")" == BeyGram-KMP ]]
test -x "$image/bin/BeyGram-KMP"
export LC_ALL=C
readelf -h "$image/bin/BeyGram-KMP" | grep -E 'Class:[[:space:]]+ELF64'
readelf -h "$image/bin/BeyGram-KMP" | grep -E 'Machine:[[:space:]]+Advanced Micro Devices X86-64'
test -d "$image/lib/app"
test -s "$image/lib/runtime/lib/modules"

# Confirm the same pinned runtime and decoder dependency used by the desktop
# build. The fresh extracted native startup below is the actual load proof.
mapfile -d '' -t native < <(find "$image/lib/app" -type f -name 'tdlib-kmp-jvm-runtime-linux-x64-1.8.71-1.0.0-alpha05*.jar' -print0)
[[ ${#native[@]} -eq 1 ]] || { echo "Expected pinned Linux x64 TDLib JNI runtime JAR." >&2; exit 1; }
test -s "${native[0]}"
mapfile -d '' -t decoder < <(find "$image/lib/app" -type f -name 'concentus-1.0.2*.jar' -print0)
[[ ${#decoder[@]} -eq 1 ]]
printf '%s  %s\n' '3584da8a1ac7e0814a03ce3c1b1e70250bf7b07668bc39eea1048796d6471ce3' "${decoder[0]}" | sha256sum -c -
cp composeApp/src/desktopMain/resources/META-INF/LICENSE-concentus-1.0.2.txt "$image/LICENSE-concentus-1.0.2.txt"

work="$(mktemp -d "${RUNNER_TEMP:?}/beygram-linux-portable.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/extracted" "$work/home" "$work/cache" "$work/config" "$work/data" "$work/empty-path" "$work/tmp"
archive="$work/BeyGram-KMP-Linux-x64.tar.gz"
tar -C "$(dirname "$image")" -czf "$archive" "$(basename "$image")"
tar -C "$work/extracted" -xzf "$archive"
launcher="$work/extracted/BeyGram-KMP/bin/BeyGram-KMP"
report="$work/startup-proof.txt"
test -x "$launcher"
test -s "$work/extracted/BeyGram-KMP/lib/runtime/lib/modules"
test -s "$work/extracted/BeyGram-KMP/LICENSE-concentus-1.0.2.txt"

# Only namespace creation uses the hosted runner's sudo. The app and Xvfb run
# as the unprivileged current user with no supplementary groups. No host
# network settings are changed. env -i prevents inherited Java/provider keys.
uid="$(id -u)"
gid="$(id -g)"
[[ "$uid" -ne 0 ]]
# Prefer a user-owned namespace if permitted by the hosted runner.
if /usr/bin/unshare --map-current-user --net --fork /usr/bin/true >/dev/null 2>&1; then
    offline=(/usr/bin/unshare --map-current-user --net --fork)
elif sudo -n /usr/bin/unshare --net --fork -- /usr/bin/setpriv --reuid="$uid" --regid="$gid" --clear-groups --no-new-privs /usr/bin/true; then
    offline=(sudo -n /usr/bin/unshare --net --fork -- /usr/bin/setpriv --reuid="$uid" --regid="$gid" --clear-groups --no-new-privs)
else
    echo "Offline network namespace unavailable; no package will be published." >&2
    exit 1
fi
if (
    cd "$work/extracted"
    "${offline[@]}" \
        /usr/bin/env -i HOME="$work/home" XDG_CACHE_HOME="$work/cache" XDG_CONFIG_HOME="$work/config" \
        XDG_DATA_HOME="$work/data" TMPDIR="$work/tmp" LANG=C.UTF-8 PATH=/usr/bin:/bin SKIKO_RENDER_API=SOFTWARE \
        /usr/bin/timeout --kill-after=10s 100s /usr/bin/xvfb-run -a /usr/bin/env PATH="$work/empty-path" \
        "$launcher" --smoke "--smoke-report=$report"
) > "$work/startup.log" 2>&1; then
    :
else
    status=$?
    echo "Extracted Linux launcher failed (exit=$status); no package will be published." >&2
    # Keep diagnostics fixed and credential-free, not raw native output.
    if grep -Fq 'UnsatisfiedLinkError' "$work/startup.log"; then
        echo "Smoke failure class: native library load." >&2
    elif grep -Eq 'NoClassDefFoundError|ClassNotFoundException' "$work/startup.log"; then
        echo "Smoke failure class: missing packaged JVM class." >&2
    elif grep -Eiq 'xvfb-run: error|xauth.*(not found|error)' "$work/startup.log"; then
        echo "Smoke failure class: virtual display startup." >&2
    elif [[ "$status" == 124 || "$status" == 137 ]]; then
        echo "Smoke failure class: timeout." >&2
    fi
    exit "$status"
fi
test -f "$report"
[[ "$(cat "$report")" == 'window-visible; TDLib=1.8.71' ]]
mkdir -p out/linux
cp "$archive" out/linux/
cp docs/portable-builds.md out/linux/SETUP.md
cp "$report" out/linux/STARTUP-PROOF.txt
printf '%s\n' "$commit" > out/linux/BUILD-COMMIT.txt
(cd out/linux && sha256sum BeyGram-KMP-Linux-x64.tar.gz > SHA256SUMS.txt)
echo 'Extracted x86_64 Linux launcher displayed a real window and loaded bundled native TDLib 1.8.71 without host Java or network.'
