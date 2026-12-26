#!/usr/bin/env bash
set -euo pipefail
# Isolated Linux/JDK21 renderer-only proof; no branch/ref movement and no system changes.
repo=$(git rev-parse --show-toplevel)
pre=87f676190d1907b9180fb902da999f105c0e4de9
post=7fcdc9d8f1172d486bff44b2d411e8ac573f9f28
engine=design-ui/src/commonMain/kotlin/com/beykus/beygram/kmp/ui/stickers/TgsLottieEngine.kt
fixture="$repo/scripts/m37/TgsAllocationProofTest.kt"
git -C "$repo" cat-file -e "$pre^{commit}"
git -C "$repo" cat-file -e "$post^{commit}"
test -f "$fixture"
command -v python3 >/dev/null
command -v sha256sum >/dev/null
base_output=${1:-$PWD}
test -d "$base_output"
out=$(mktemp -d "$(cd "$base_output" && pwd)/m37-proof.XXXXXX")
tmp=$(mktemp -d)
work="$tmp/post"
cleanup() {
  if [[ -d "$work" ]]; then git -C "$repo" worktree remove --force "$work" >/dev/null || true; fi
  rm -f "$tmp/before.raw"
  rmdir "$tmp" 2>/dev/null || true
}
trap cleanup EXIT
git -C "$repo" worktree add --detach "$work" "$post"
git -C "$repo" show "$pre:$engine" > "$tmp/before.raw"
dest="$work/design-ui/src/desktopTest/kotlin/com/beykus/beygram/kmp/ui/m37proof"
mkdir -p "$dest"
# Only change the package declaration. This is the real complete baseline renderer.
python3 - "$tmp/before.raw" "$dest/TgsLottieBefore.kt" <<'PY'
from pathlib import Path
import sys
src = Path(sys.argv[1]).read_bytes()
old = b'package com.beykus.beygram.kmp.ui.stickers\n'
new = b'package com.beykus.beygram.kmp.ui.stickers.m37before\n'
assert src.startswith(old), 'Unexpected baseline package'
Path(sys.argv[2]).write_bytes(new + src[len(old):])
PY
cp "$fixture" "$dest/TgsAllocationProofTest.kt"
{
  printf 'before=%s\nafter=%s\n' "$pre" "$post"
  printf 'frame=192x192, warmup=480/variant, 5 ABBA blocks, 180 frames/batch\n'
  (cd "$work" && sha256sum "$engine")
  (cd "$tmp" && sha256sum before.raw)
  (cd "$dest" && sha256sum TgsLottieBefore.kt TgsAllocationProofTest.kt)
} > "$out/source-proof.txt"
# Both engine implementations execute in one fresh test JVM against the same post dependencies.
# Optional offline dependency resolution can be requested explicitly; no network provider is used by the test.
extra=()
if [[ ${M37_GRADLE_OFFLINE:-0} == 1 ]]; then extra+=(--offline); fi
cd "$work"
# Preserve the exact synthetic test failure before returning its real exit status.
# With pipefail + errexit the old command exited before copying the XML.
set +e
./gradlew --no-daemon --no-build-cache --max-workers=2 "${extra[@]}" :design-ui:desktopTest --tests '*TgsAllocationProofTest' --stacktrace 2>&1 | tee "$out/gradle.log"
pipeline_status=("${PIPESTATUS[@]}")
set -e
printf 'gradle_exit=%s\ntee_exit=%s\n' "${pipeline_status[0]}" "${pipeline_status[1]}" > "$out/exit-status.txt"
report=design-ui/build/test-results/desktopTest/TEST-com.beykus.beygram.kmp.ui.m37proof.TgsAllocationProofTest.xml
# A fresh detached worktree plus disabled build cache prevents replayed test XML.
if [[ -s "$report" ]]; then cp "$report" "$out/allocation.xml"; fi
if (( pipeline_status[0] != 0 )); then exit "${pipeline_status[0]}"; fi
if (( pipeline_status[1] != 0 )); then exit "${pipeline_status[1]}"; fi
test -s "$out/allocation.xml"
python3 - "$out/allocation.xml" <<'PY' | tee "$out/summary.txt"
from statistics import median
import sys
import xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
assert int(root.attrib['failures']) == 0 and int(root.attrib['errors']) == 0 and int(root.attrib['skipped']) == 0
lines = '\n'.join(e.text or '' for e in root.iter('system-out')).splitlines()
batches = {}
pixels = 0
for line in lines:
    if line.startswith('M37_'): print(line)
    if line.startswith('M37_PIXEL '): pixels += 1
    if line.startswith('M37_BATCH '):
        _, variant, block, slot, frames, allocated, nanos = line.split()
        key = (int(block), int(slot))
        assert key not in batches and int(frames) == 180
        batches[key] = (variant, int(allocated)/int(frames), int(nanos)/int(frames))
assert pixels == 5 and len(batches) == 20
for block in range(5):
    assert ''.join(batches[block,slot][0] for slot in range(4)) == 'ABBA'
def summarize(metric, base_threshold, improvement):
    a = [value[metric] for value in batches.values() if value[0] == 'A']
    b = [value[metric] for value in batches.values() if value[0] == 'B']
    aa = max(abs(batches[k,0][metric]-batches[k,3][metric])/median([batches[k,0][metric],batches[k,3][metric]]) for k in range(5))
    ma, mb = median(a), median(b)
    assert ma > 0 and mb > 0
    threshold = max(base_threshold,2*aa)
    delta = (ma-mb)/ma
    label = 'allocated JVM bytes/frame' if metric == 1 else 'batch wall ns/frame'
    print(f'{label}: before median={ma:.2f} range=[{min(a):.2f},{max(a):.2f}]; after median={mb:.2f} range=[{min(b):.2f},{max(b):.2f}]; gain={delta:.2%}; AA spread={aa:.2%}; threshold={threshold:.2%}')
    if improvement: print('Allocation assessment:', 'MEASURED_CLEAR_GAIN' if delta > threshold else 'NO_CLEAR_GAIN')
    else: print('Raster batch timing assessment:', 'REGRESSION_SIGNAL' if delta < -threshold else 'NO_CLEAR_REGRESSION_SIGNAL')
summarize(1,0.10,True)
summarize(2,0.05,False)
print('Scope: this JVM thread and raster batch only; not native heap, UI frame latency, FPS, or physical-device performance.')
PY
printf 'Proof saved to %s\n' "$out"
