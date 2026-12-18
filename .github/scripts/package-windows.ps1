$ErrorActionPreference = 'Stop'
$commit = (git rev-parse HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $commit -notmatch '\A[0-9a-f]{40}\z') {
    throw 'Could not determine checked-out commit'
}
$images = @(Get-ChildItem -Path 'composeApp/build/compose/binaries/main/app' -Recurse -File -Filter 'BeyGram-KMP.exe')
if ($images.Count -ne 1) { throw 'Expected exactly one Compose app-image launcher' }
$image = $images[0].Directory.FullName
if (!(Test-Path (Join-Path $image 'runtime')) -or !(Test-Path (Join-Path $image 'app'))) {
    throw 'Expected bundled runtime and app payload'
}
# Preserve the third-party decoder notice next to the executable and in the desktop app JAR.
$decoder = @(Get-ChildItem (Join-Path $image 'app') -Recurse -File -Filter 'concentus-1.0.2*.jar')
if ($decoder.Count -ne 1) { throw "Expected one Concentus JAR in the portable image, found $($decoder.Count)" }
if ((Get-FileHash -LiteralPath $decoder[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant() -ne '3584da8a1ac7e0814a03ce3c1b1e70250bf7b07668bc39eea1048796d6471ce3') {
    throw "Concentus JAR integrity check failed for $($decoder[0].Name)"
}
Copy-Item composeApp/src/desktopMain/resources/META-INF/LICENSE-concentus-1.0.2.txt (Join-Path $image 'LICENSE-concentus-1.0.2.txt')
$out = New-Item -ItemType Directory -Force -Path 'out/windows'
$zip = Join-Path $out.FullName 'BeyGram-KMP-Windows-x64.zip'
Compress-Archive -LiteralPath $image -DestinationPath $zip
$extracted = Join-Path $env:RUNNER_TEMP ('beygram-portable-' + (New-Guid).ToString())
Expand-Archive -LiteralPath $zip -DestinationPath $extracted
$launchers = @(Get-ChildItem $extracted -Recurse -File -Filter 'BeyGram-KMP.exe')
if ($launchers.Count -ne 1) { throw 'Expected exactly one launcher in the portable archive' }
if (!(Test-Path (Join-Path $launchers[0].Directory.FullName 'LICENSE-concentus-1.0.2.txt'))) {
    throw 'Concentus redistribution notice missing from extracted archive'
}
$report = Join-Path $extracted 'startup-proof.txt'
# Clear Java-related environment for the launcher only; leave the packaging shell intact.
$start = [System.Diagnostics.ProcessStartInfo]::new()
$start.FileName = $launchers[0].FullName
$start.WorkingDirectory = $extracted
$start.UseShellExecute = $false
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
$start.ArgumentList.Add('--smoke')
$start.ArgumentList.Add("--smoke-report=$report")
[void]$start.Environment.Remove('JAVA_HOME')
[void]$start.Environment.Remove('JAVA_HOME_21_X64')
$start.Environment['PATH'] = "$env:SystemRoot\System32;$env:SystemRoot"
$p = [System.Diagnostics.Process]::Start($start)
$stdout = $p.StandardOutput.ReadToEndAsync()
$stderr = $p.StandardError.ReadToEndAsync()
if (!$p.WaitForExit(95000)) {
    $p.Kill($true)
    throw 'Portable smoke did not exit in time'
}
function Format-SanitizedLog([string]$text) {
    if ([string]::IsNullOrEmpty($text)) { return '' }
    $clean = $text -replace '[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]', '?'
    $clean = $clean -replace '(?i)(https?://[^\s?#]+)\?[^\s]*', '$1?<redacted>'
    $clean = $clean -replace '(?i)\b(token|secret|password|passwd|hash|sign|key|auth)=([^\s&]+)', '$1=<redacted>'
    if ($clean.Length -gt 2000) { $clean = $clean.Substring($clean.Length - 2000) }
    return $clean
}
if ($p.ExitCode -ne 0 -or !(Test-Path -LiteralPath $report) -or
    (Get-Content -Raw -LiteralPath $report) -ne 'window-visible; TDLib=1.8.71') {
    Write-Host (Format-SanitizedLog ($stdout.GetAwaiter().GetResult()))
    Write-Host (Format-SanitizedLog ($stderr.GetAwaiter().GetResult()))
    throw "Portable launcher exit=$($p.ExitCode); smoke-report-present=$(Test-Path -LiteralPath $report)"
}
$commit | Set-Content -Encoding ascii (Join-Path $out.FullName 'BUILD-COMMIT.txt')
Copy-Item docs/portable-builds.md (Join-Path $out.FullName 'SETUP.md')
Copy-Item $report (Join-Path $out.FullName 'STARTUP-PROOF.txt')
$hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  BeyGram-KMP-Windows-x64.zip" | Set-Content -Encoding ascii (Join-Path $out.FullName 'SHA256SUMS.txt')
Write-Host 'Extracted Windows launcher displayed a real window and loaded bundled native TDLib 1.8.71 without JAVA_HOME.'
