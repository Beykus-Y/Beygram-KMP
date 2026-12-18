# Locally bundled rollback helper. Never fetch code, invoke an archive script, elevate, or modify any session path.
[CmdletBinding()]param([Parameter(Mandatory=$true)][long]$OwnerPid,
  [Parameter(Mandatory=$true)][ValidatePattern('^[0-9a-f]{64}$')][string]$IndexHash,
  [Parameter(Mandatory=$true)][ValidatePattern('^(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})$')][string]$ExpectedVersion)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$txn=[IO.Path]::GetFullPath($PSScriptRoot)
if ([IO.Path]::GetFileName($txn) -notmatch '^\.beygram-update-[a-zA-Z0-9-]+$') { throw 'Unexpected transaction' }
$parent=[IO.Directory]::GetParent($txn).FullName
$live=Join-Path $parent 'BeyGram-KMP'
$staged=Join-Path $txn 'staged'
$previous=Join-Path $txn 'previous'
$failed=Join-Path $txn 'failed'
function Assert-Plain([string]$p) {
    $a=[IO.File]::GetAttributes($p)
    if (($a -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'Refusing a redirected entry' }
}
function Check-Tree {
    $index=Join-Path $txn 'files.tsv'; Assert-Plain $index
    if ((Get-FileHash -LiteralPath $index -Algorithm SHA256).Hash -ine $IndexHash) { throw 'File list changed' }
    $expected=New-Object 'System.Collections.Generic.Dictionary[string,string]' ([StringComparer]::OrdinalIgnoreCase)
    foreach ($line in [IO.File]::ReadAllLines($index)) {
        $parts=$line.Split([char]9)
        if ($parts.Length -ne 2 -or $parts[0] -notmatch '^[0-9a-f]{64}$') { throw 'Invalid file list' }
        $expected.Add($parts[1],$parts[0])
    }
    $dirs=New-Object 'System.Collections.Generic.Queue[string]'; $dirs.Enqueue($staged)
    $count=0
    while ($dirs.Count -gt 0) {
        $d=$dirs.Dequeue(); Assert-Plain $d
        foreach ($p in [IO.Directory]::EnumerateFileSystemEntries($d)) {
            if ((++$count) -gt 8192) { throw 'Too many installed entries' }
            Assert-Plain $p
            if ([IO.Directory]::Exists($p)) { $dirs.Enqueue($p); continue }
            $rel=$p.Substring($staged.Length+1).Replace('\','/')
            if (!$expected.ContainsKey($rel) -or (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash -ine $expected[$rel]) { throw 'Staged image differs from the verified ZIP' }
            [void]$expected.Remove($rel)
        }
    }
    if ($expected.Count -ne 0) { throw 'Staged files missing' }
}
function Start-Image([string]$flags,[string]$where=$live) {
    $info=New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName=Join-Path $where 'BeyGram-KMP.exe'; $info.WorkingDirectory=$where
    $info.UseShellExecute=$false; $info.Arguments=$flags
    return [Diagnostics.Process]::Start($info)
}
function Test-Image([string]$where) {
    $token=[Guid]::NewGuid().ToString('N'); $report=Join-Path $txn ('smoke-'+$token+'.txt')
    $p=Start-Image ('--smoke "--smoke-report='+$report+'" --ota-smoke-token='+$token) $where
    if (!$p.WaitForExit(100000)) { $p.Kill(); $p.WaitForExit(); throw 'Smoke launch timed out' }
    $versionProof=Join-Path $txn ('ota-'+$token+'.version')
    $expected=$token+[char]10+$ExpectedVersion+[char]10
    if ($p.ExitCode -ne 0 -or ![IO.File]::Exists($report) -or
        [IO.File]::ReadAllText($report) -notmatch '^window-visible; TDLib=[0-9]+\.[0-9]+\.[0-9]+$' -or
        ![IO.File]::Exists($versionProof) -or [IO.File]::ReadAllText($versionProof) -cne $expected) {
        throw 'Candidate did not prove the exact signed package version and native/window startup.'
    }
}
$guard=$null; $backedUp=$false; $installed=$false; $originalClosedForUpdate=$false
try {
    for ($p=[IO.DirectoryInfo]::new($txn); $null -ne $p; $p=$p.Parent) { Assert-Plain $p.FullName }
    Assert-Plain $live; Assert-Plain $staged
    if ([IO.Directory]::Exists($previous) -or [IO.Directory]::Exists($failed)) { throw 'Transaction already used' }
    $lock=Join-Path $parent '.beygram-ota.lock'
    if ([IO.File]::Exists($lock)) { Assert-Plain $lock }
    $guard=[IO.File]::Open($lock,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::Write,[IO.FileShare]::None)
    $owner=[Diagnostics.Process]::GetProcessById($OwnerPid)
    if ($owner.MainModule.FileName -ine (Join-Path $live 'BeyGram-KMP.exe')) { throw 'Original process is not the active portable launcher' }
    # Parent closes only after the local helper actually starts under the system execution policy.
    [IO.File]::WriteAllText((Join-Path $txn 'ready'),'ready')
    $cancel=Join-Path $txn 'cancel'; $go=Join-Path $txn 'go'
    # A slow/rejected starter cannot silently arm a replacement when the owner eventually exits.
    $boundary=[DateTime]::UtcNow.AddSeconds(25)
    while(![IO.File]::Exists($go)) {
        if([IO.File]::Exists($cancel) -or $owner.HasExited -or [DateTime]::UtcNow -gt $boundary) { throw 'Starter did not authorize this transaction' }
        Start-Sleep -Milliseconds 100
    }
    Assert-Plain $go
    if([IO.File]::Exists($cancel) -or [IO.File]::ReadAllText($go) -cne $IndexHash) { throw 'Handoff canceled or mismatched' }
    if (!$owner.WaitForExit(90000)) { throw 'User session is still open; nothing was replaced' }
    $originalClosedForUpdate=$true
    Check-Tree
    foreach ($p in [IO.Directory]::EnumerateFileSystemEntries($live)) {
        Assert-Plain $p
        $leaf=[IO.Path]::GetFileName($p)
        if ($leaf -ceq 'LICENSE-concentus-1.0.2.txt' -and [IO.File]::Exists($p)) { continue }
        if ($leaf -notin @('BeyGram-KMP.exe','app','runtime')) { throw 'Unmanaged files found; no replacement' }
    }
    if([IO.File]::Exists($cancel) -or [IO.File]::ReadAllText($go) -cne $IndexHash) { throw 'Handoff canceled before swap' }
    Test-Image $staged
    if([IO.File]::Exists($cancel)) { throw 'Handoff canceled after preflight' }
    [IO.Directory]::Move($live,$previous); $backedUp=$true
    [IO.Directory]::Move($staged,$live); $installed=$true
    Test-Image $live
    [void](Start-Image '')
    [IO.File]::WriteAllText((Join-Path $txn 'result.txt'),'Updated; previous app retained under previous/.')
} catch {
    if ($installed -and [IO.Directory]::Exists($live)) { [IO.Directory]::Move($live,$failed) }
    if ($backedUp -and ![IO.Directory]::Exists($live)) { [IO.Directory]::Move($previous,$live); [void](Start-Image '') }
    elseif($originalClosedForUpdate -and !$backedUp -and ![IO.File]::Exists((Join-Path $txn 'cancel')) -and [IO.Directory]::Exists($live)) { [void](Start-Image '') }
    [IO.File]::WriteAllText((Join-Path $txn 'result.txt'),'Update failed. See status.log. No session data was modified.')
    throw
} finally { if ($null -ne $guard) { $guard.Dispose() } }
