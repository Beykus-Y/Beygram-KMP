$ErrorActionPreference = 'Stop'
$images = @(Get-ChildItem -Path 'composeApp/build/compose/binaries/main/app' -Recurse -File -Filter 'BeyGram-KMP.exe')
if ($images.Count -ne 1) { throw "Expected exactly one Compose app-image launcher" }
$image = $images[0].Directory.FullName
if (!(Test-Path (Join-Path $image 'runtime')) -or !(Test-Path (Join-Path $image 'app'))) {
    throw "Expected bundled runtime and app payload"
}
$out = New-Item -ItemType Directory -Force -Path 'out/windows'
$zip = Join-Path $out.FullName 'BeyGram-KMP-Windows-x64.zip'
Compress-Archive -LiteralPath $image -DestinationPath $zip
$extracted = Join-Path $env:RUNNER_TEMP ('beygram-portable-' + (New-Guid).ToString())
Expand-Archive -LiteralPath $zip -DestinationPath $extracted
$launchers = @(Get-ChildItem $extracted -Recurse -File -Filter 'BeyGram-KMP.exe')
if ($launchers.Count -ne 1) { throw "Expected exactly one launcher in the portable archive" }
$report = Join-Path $extracted 'startup-proof.txt'
$stdout = Join-Path $extracted 'launcher-out.txt'
$stderr = Join-Path $extracted 'launcher-error.txt'
# Do not let the launcher find the system (CI) JDK via PATH or JAVA_HOME.
$commit = (git rev-parse HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $commit -notmatch '^[0-9a-f]{40}
$env:JAVA_HOME = ''
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot"
$p = Start-Process -FilePath $launchers[0].FullName -WorkingDirectory $extracted -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr -ArgumentList @('--smoke', ('"--smoke-report=' + $report + '"'))
if (!$p.WaitForExit(95000)) {
    Stop-Process -Id $p.Id
    throw "Portable smoke did not exit in time"
}
if ($p.ExitCode -ne 0 -or !(Test-Path $report) -or (Get-Content -Raw $report) -ne 'window-visible; TDLib=1.8.71') {
    Get-Content -LiteralPath $stdout,$stderr -ErrorAction SilentlyContinue
    throw "Portable launcher exit=$($p.ExitCode); smoke-report-present=$(Test-Path $report)"
}
$commit | Set-Content -Encoding ascii (Join-Path $out.FullName 'BUILD-COMMIT.txt')
Copy-Item docs/portable-builds.md (Join-Path $out.FullName 'SETUP.md')
Copy-Item $report (Join-Path $out.FullName 'STARTUP-PROOF.txt')
$hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  BeyGram-KMP-Windows-x64.zip" | Set-Content -Encoding ascii (Join-Path $out.FullName 'SHA256SUMS.txt')
Write-Host 'Extracted Windows launcher displayed a real window and loaded bundled native TDLib 1.8.71 without JAVA_HOME.'
) { throw "Could not determine checked-out commit" }
$env:JAVA_HOME = ''
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot"
$p = Start-Process -FilePath $launchers[0].FullName -WorkingDirectory $extracted -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr -ArgumentList @('--smoke', ('"--smoke-report=' + $report + '"'))
if (!$p.WaitForExit(95000)) {
    Stop-Process -Id $p.Id
    throw "Portable smoke did not exit in time"
}
if ($p.ExitCode -ne 0 -or !(Test-Path $report) -or (Get-Content -Raw $report) -ne 'window-visible; TDLib=1.8.71') {
    Get-Content -LiteralPath $stdout,$stderr -ErrorAction SilentlyContinue
    throw "Portable launcher exit=$($p.ExitCode); smoke-report-present=$(Test-Path $report)"
}
& $git rev-parse HEAD | Set-Content -Encoding ascii (Join-Path $out.FullName 'BUILD-COMMIT.txt')
Copy-Item docs/portable-builds.md (Join-Path $out.FullName 'SETUP.md')
Copy-Item $report (Join-Path $out.FullName 'STARTUP-PROOF.txt')
$hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  BeyGram-KMP-Windows-x64.zip" | Set-Content -Encoding ascii (Join-Path $out.FullName 'SHA256SUMS.txt')
Write-Host 'Extracted Windows launcher displayed a real window and loaded bundled native TDLib 1.8.71 without JAVA_HOME.'
