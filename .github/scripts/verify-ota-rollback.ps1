# Windows-only. All executables and profiles are benign disposable fixtures.
$ErrorActionPreference='Stop'
$root=Join-Path ([IO.Path]::GetTempPath()) ('beygram-ota-proof-'+[Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($root)
$fixture=Join-Path $root 'holder.exe'
$helper=Join-Path $PSScriptRoot '../../composeApp/src/desktopMain/resources/updates/apply-portable.ps1'
Add-Type -OutputType ConsoleApplication -OutputAssembly $fixture -TypeDefinition @'
using System;
using System.IO;
using System.Threading;
public class Fixture {
  public static int Main(string[] args) {
    var p=AppDomain.CurrentDomain.BaseDirectory;
    if (args.Length==1 && args[0]=="--hold") {
      for(int i=0;i<600;i++){if(File.Exists(Path.Combine(p,"app","close")))return 0;Thread.Sleep(100);}
      return 2;
    }
    if(args.Length==3 && args[0]=="--smoke"){
      bool relocated=String.Equals(new DirectoryInfo(p).Name,"BeyGram-KMP",StringComparison.OrdinalIgnoreCase);
      if(relocated && File.Exists(Path.Combine(p,"app","bad-smoke"))) return 3;
      var report=args[1].Substring("--smoke-report=".Length); var token=args[2].Substring("--ota-smoke-token=".Length);
      var actual=File.ReadAllText(Path.Combine(p,"app","package-version"));
      File.WriteAllText(report,"window-visible; TDLib=1.8.71");
      File.WriteAllText(Path.Combine(Path.GetDirectoryName(report),"ota-"+token+".version"),token+"\n"+actual+"\n");
      return 0;
    }
    File.WriteAllText(Path.Combine(p,"app","started"),"ok");return 0;
  }
}
'@
function Test-Swap([string]$case,[bool]$bad,[bool]$cancelAtReady=$false,[bool]$versionMismatch=$false) {
    $base=Join-Path $root $case; $live=Join-Path $base 'BeyGram-KMP'; $txn=Join-Path $base '.beygram-update-1234'
    $staged=Join-Path $txn 'staged'
    foreach ($x in @($live,$staged)) {
        [void][IO.Directory]::CreateDirectory((Join-Path $x 'app')); [void][IO.Directory]::CreateDirectory((Join-Path $x 'runtime'))
        Copy-Item -LiteralPath $fixture -Destination (Join-Path $x 'BeyGram-KMP.exe')
        [IO.File]::WriteAllText((Join-Path $x 'LICENSE-concentus-1.0.2.txt'),'synthetic notice kept byte-for-byte')
    }
    [IO.File]::WriteAllText((Join-Path $live 'app/version'),'old')
    [IO.File]::WriteAllText((Join-Path $staged 'app/version'),'new')
    $candidateVersion=if($versionMismatch){'0.1.0'}else{'0.2.0'}
    [IO.File]::WriteAllText((Join-Path $staged 'app/package-version'),$candidateVersion)
    if ($bad) { [IO.File]::WriteAllText((Join-Path $staged 'app/bad-smoke'),'fixture') }
    $lines=foreach($f in Get-ChildItem -LiteralPath $staged -Recurse -File) {
        (Get-FileHash -LiteralPath $f.FullName).Hash.ToLowerInvariant()+[char]9+$f.FullName.Substring($staged.Length+1).Replace('\','/')
    }
    $index=Join-Path $txn 'files.tsv'; [IO.File]::WriteAllLines($index,[string[]]$lines,[Text.UTF8Encoding]::new($false))
    $indexHash=(Get-FileHash -LiteralPath $index).Hash
    $local=Join-Path $txn 'apply-portable.ps1'; Copy-Item $helper $local
    $sentinel=Join-Path $base 'untouched-session-marker'; [IO.File]::WriteAllText($sentinel,'unchanged')
    $owner=Start-Process -FilePath (Join-Path $live 'BeyGram-KMP.exe') -ArgumentList '--hold' -PassThru
    try {
        $ps=Join-Path $env:SystemRoot 'System32/WindowsPowerShell/v1.0/powershell.exe'
        $apply=Start-Process -FilePath $ps -ArgumentList ('-NoProfile -NonInteractive -File "'+$local+'" -OwnerPid '+$owner.Id+' -IndexHash '+$indexHash+' -ExpectedVersion 0.2.0') -PassThru
        $ready=Join-Path $txn 'ready'
        for($i=0;$i -lt 150 -and ![IO.File]::Exists($ready);$i++){if($apply.HasExited){break}; Start-Sleep -Milliseconds 100}
        if(![IO.File]::Exists($ready)){throw 'Helper did not verify the live process / signal readiness'}
        if ($cancelAtReady) {
            # Simulate the parent timing out before a delayed helper was scheduled: no GO is issued.
            [IO.File]::WriteAllText((Join-Path $txn 'cancel'),'cancel')
        } else {
            [IO.File]::WriteAllText((Join-Path $txn 'go.pending'),$indexHash)
            [IO.File]::Move((Join-Path $txn 'go.pending'),(Join-Path $txn 'go'))
        }
        [IO.File]::WriteAllText((Join-Path $live 'app/close'),'close'); if(!$owner.WaitForExit(10000)){throw 'Fixture failed to exit'}
        if(!$apply.WaitForExit(45000)){throw 'Helper did not terminate'}
        $current=[IO.File]::ReadAllText((Join-Path $live 'app/version'))
        if ($cancelAtReady) { if($apply.ExitCode -eq 0 -or $current -ne 'old' -or [IO.Directory]::Exists((Join-Path $txn 'previous'))) { throw 'Delayed canceled helper modified the image' } }
        elseif ($versionMismatch) { if($apply.ExitCode -eq 0 -or $current -ne 'old' -or [IO.Directory]::Exists((Join-Path $txn 'previous'))) { throw 'Stale package promoted' } }
        elseif ($bad) { if($apply.ExitCode -eq 0 -or $current -ne 'old'){throw 'Previous image was not restored'} }
        else { if($apply.ExitCode -ne 0 -or $current -ne 'new' -or
                [IO.File]::ReadAllText((Join-Path $txn 'previous/app/version')) -ne 'old'){throw 'Verified app switch/retained backup failed'} }
        $opened=Join-Path $live 'app/started'
        if (!$cancelAtReady) {
            for($i=0;$i -lt 100 -and ![IO.File]::Exists($opened);$i++){ Start-Sleep -Milliseconds 50 }
            if(![IO.File]::Exists($opened)){throw 'Authorized update closed the app without reopening a working image'}
        } elseif([IO.File]::Exists($opened)) { throw 'Canceled transaction relaunched the application' }
        if ([IO.File]::ReadAllText((Join-Path $live 'LICENSE-concentus-1.0.2.txt')) -ne 'synthetic notice kept byte-for-byte') { throw 'Notice lost' }
        if ([IO.File]::ReadAllText($sentinel) -ne 'unchanged'){throw 'Outside marker changed'}
        Write-Host ("PASS: "+$case+"; active="+$current+"; session-marker unchanged.")
    } finally { if(!$owner.HasExited) { $owner.Kill(); $owner.WaitForExit() } }
}
try {
    Test-Swap 'accepted' $false
    Test-Swap 'rollback-on-smoke-failure' $true
    Test-Swap 'late-helper-no-go' $false $true
    Test-Swap 'signed-tag-package-version-mismatch' $false $false $true
} finally {
    # Never clean anything outside this newly allocated fixture tree.
    if ([IO.Path]::GetFileName($root) -match '^beygram-ota-proof-[a-f0-9]{32}$') { Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue }
}
