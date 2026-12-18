# Test-only resource: never packaged in the portable application.
$ErrorActionPreference='Stop'
$p=$env:BG_OTA_TEST_PARENT
if([IO.Path]::GetFileName($p) -notmatch '^beygram-private-ota-proof-[a-zA-Z0-9-]+$'){throw 'Not a fixture'}
$me=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=[Security.AccessControl.DirectorySecurity]::new()
$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($me,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
if($env:BG_OTA_TEST_SHARED -eq 'yes'){
    $group=[Security.Principal.SecurityIdentifier]::new('S-1-5-32-545')
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($group,'Modify','ContainerInherit,ObjectInherit','None','Allow'))
}
[IO.Directory]::SetAccessControl($p,$acl)
