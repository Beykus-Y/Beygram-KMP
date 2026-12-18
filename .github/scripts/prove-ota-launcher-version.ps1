# Uses the already-built, extracted-by-the-sibling-check Windows image; no owner credentials or real profile.
[CmdletBinding()]param([string]$ExpectedVersion='0.1.0')
$ErrorActionPreference='Stop'
$root=@(Get-ChildItem 'composeApp/build/compose/binaries/main/app' -Recurse -File -Filter 'BeyGram-KMP.exe')
if($root.Count -ne 1){throw 'Expected one packaged Windows app'}
$dir=Join-Path $env:RUNNER_TEMP ('beygram-version-proof-'+[Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($dir)
$token=[Guid]::NewGuid().ToString('N'); $report=Join-Path $dir 'native.txt'
$start=[Diagnostics.ProcessStartInfo]::new()
$start.FileName=$root[0].FullName; $start.WorkingDirectory=$dir; $start.UseShellExecute=$false
$start.ArgumentList.Add('--smoke'); $start.ArgumentList.Add('--smoke-report='+$report); $start.ArgumentList.Add('--ota-smoke-token='+$token)
[void]$start.Environment.Remove('JAVA_HOME'); [void]$start.Environment.Remove('JAVA_HOME_21_X64')
$start.Environment['PATH']="$env:SystemRoot\System32;$env:SystemRoot"
$p=[Diagnostics.Process]::Start($start)
if(!$p.WaitForExit(100000)){ $p.Kill($true); $p.WaitForExit(); throw 'OTA package identity smoke timed out' }
$proof=Join-Path $dir ('ota-'+$token+'.version')
if($p.ExitCode -ne 0 -or ![IO.File]::Exists($report) -or [IO.File]::ReadAllText($report) -ne 'window-visible; TDLib=1.8.71' -or
   ![IO.File]::Exists($proof) -or [IO.File]::ReadAllText($proof) -cne ($token+[char]10+$ExpectedVersion+[char]10)) {
    throw 'Packaged launcher version/native proof did not match the reviewed version'
}
Write-Host "PASS: actual jpackage.app-version=$ExpectedVersion, window visible, bundled TDLib=1.8.71."
