# The installed JVM passes this bundled script *in memory* to the system PowerShell; never execute a script
# from the target directory to establish trust in that same directory. All paths are data, not command text.
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$stage='path'
try {
    $sidType=[Security.Principal.SecurityIdentifier]
    $self=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $trusted=@($self,'S-1-5-18','S-1-5-32-544','S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464')
    $ancestry=[Security.AccessControl.FileSystemRights]::Delete -bor [Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles -bor [Security.AccessControl.FileSystemRights]::ChangePermissions -bor [Security.AccessControl.FileSystemRights]::TakeOwnership
    $mutating=$ancestry -bor [Security.AccessControl.FileSystemRights]::WriteData -bor [Security.AccessControl.FileSystemRights]::AppendData -bor [Security.AccessControl.FileSystemRights]::WriteAttributes -bor [Security.AccessControl.FileSystemRights]::WriteExtendedAttributes
    function Assert-DirectoryAcl([string]$path,[bool]$strict) {
        if(($null -eq $path) -or (([IO.File]::GetAttributes($path) -band [IO.FileAttributes]::ReparsePoint) -ne 0)){throw 'Redirected folder'}
        $acl=[IO.Directory]::GetAccessControl($path)
        $descriptor=[Security.AccessControl.RawSecurityDescriptor]::new($acl.GetSecurityDescriptorBinaryForm(),0)
        if ($null -eq $descriptor.DiscretionaryAcl -or $descriptor.DiscretionaryAcl.Count -eq 0) { throw 'No enforceable ACL' }
        if ($acl.GetOwner($sidType).Value -notin $trusted) { throw 'Untrusted directory owner' }
        $mask=if($strict){$mutating}else{$ancestry}
        foreach($ace in $acl.GetAccessRules($true,$true,$sidType)) {
            if ($ace.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow) { continue }
            $identity=$ace.IdentityReference.Value
            if ($identity -in $trusted) { continue }
            $inheritsOnly=($ace.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) -ne 0
            # CREATOR OWNER only substitutes the creator of the new private transaction; never skip an effective ACE.
            if ($inheritsOnly -and ($identity -eq 'S-1-3-0' -or !$strict)) { continue }
            if (($ace.FileSystemRights -band $mask) -ne 0) { throw 'Untrusted write access' }
        }
    }
    $parent=[IO.DirectoryInfo]::new($env:BG_OTA_ACL_PARENT)
    $image=[IO.DirectoryInfo]::new($env:BG_OTA_ACL_IMAGE)
    if($image.Name -cne 'BeyGram-KMP' -or $image.Parent.FullName -ine $parent.FullName){throw 'Unexpected portable location'}
    $stage='parent'; Assert-DirectoryAcl $parent.FullName $true
    $stage='image'; Assert-DirectoryAcl $image.FullName $true
    $stage='ancestor'; for($p=$parent.Parent; $null -ne $p; $p=$p.Parent) { Assert-DirectoryAcl $p.FullName $false }
    if (!([string]::IsNullOrWhiteSpace($env:BG_OTA_ACL_TXN))) {
        $txn=[IO.DirectoryInfo]::new($env:BG_OTA_ACL_TXN)
        if($txn.Parent.FullName -ine $parent.FullName -or $txn.Name -notmatch '^\.beygram-update-[a-zA-Z0-9-]+$'){throw 'Invalid transaction'}
        $stage='transaction'; Assert-DirectoryAcl $txn.FullName $true
    }
    [Console]::WriteLine('BeyGram-private-update-path-ok'); exit 0
} catch {
    $code=switch ($_.Exception.Message) {
        'Untrusted directory owner' {'owner'}
        'Untrusted write access' {'shared-write'}
        'No enforceable ACL' {'no-acl'}
        'Redirected folder' {'redirected'}
        default {'unavailable'}
    }
    [Console]::WriteLine('deny-'+$stage+'-'+$code); exit 1
}
