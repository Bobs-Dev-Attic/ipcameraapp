# Checks that IPCameraServer-Setup.exe has set up a server that works and is closed to others. For a test PC, as administrator.
$ErrorActionPreference = 'Stop'
function Must($what, $true_) { if (-not $true_) { throw "Failed: $what" }; Write-Host "OK: $what" }

$app = "$env:ProgramFiles\IP Camera Server"
$data = "$env:ProgramData\IPCameraServer"
$answer = $null
for ($i = 0; $i -lt 30 -and -not $answer; $i++) {
    Start-Sleep 1
    try { $answer = Invoke-RestMethod 'http://localhost:8780/state' } catch { }
}
foreach ($model in 'yolox_s', 'yolox_m', 'plates', 'plate_text', 'zipformer') { Must "$model is there" (Test-Path "$app\models\$model.onnx") }
Must 'rclone is there' (Test-Path "$app\rclone\rclone.exe")
$service = Get-CimInstance Win32_Service -Filter "Name='IPCameraServer'"
Must 'the page answers' $answer
Must 'the version is right' ("versionName=$($answer.version)" -in (Get-Content "$PSScriptRoot\..\..\version.properties"))
Must 'the service runs' ($service.State -eq 'Running')
Must 'it starts with Windows' ($service.StartMode -eq 'Auto')
Must 'it has few rights' ($service.StartName -eq 'NT AUTHORITY\LocalService')

$allowed = 'S-1-5-19', 'S-1-5-18', 'S-1-5-32-544'
foreach ($file in $data, "$data\identity.p12") {
    $who = (Get-Acl $file).Access | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value }
    Must "only the service and administrators can read $file" ($who -and -not ($who | Where-Object { $_ -notin $allowed }))
}

$scheduler = New-Object -ComObject Schedule.Service
$scheduler.Connect()
$rights = $scheduler.GetFolder('\').GetTask('IP Camera Server update').GetSecurityDescriptor(7)
$given = [regex]::Matches($rights, '\(A;[^;]*;([^;]*);;;(\w+)\)')
Must "the update task has rights for each ($rights)" ($given.Count -ge 3)
# 0x1200a9 is to read and to start.
$others = $given | Where-Object { $_.Groups[2].Value -notin 'SY', 'BA' -and "$($_.Groups[1].Value) $($_.Groups[2].Value)" -notin '0x1200a9 LS', 'FRFX LS' }
Must 'only administrators can change the update task' (-not $others)
$who = (Get-Acl "$app\update.ps1").Access | Where-Object { $_.FileSystemRights -match 'Write|Modify|FullControl' } | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value }
Must "only administrators can change update.ps1 ($who)" (-not ($who | Where-Object { $_ -notin 'S-1-5-18', 'S-1-5-32-544', 'S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464' }))

$rule = Get-NetFirewallRule -DisplayName 'IP Camera Server'
Must 'there is one firewall rule' (@($rule).Count -eq 1)
$from = ($rule | Get-NetFirewallAddressFilter).RemoteAddress
Must "it is only for this network ($from)" ($from -contains 'LocalSubnet' -and @($from).Count -eq 2)
Must 'it is only for the phones'' port' (($rule | Get-NetFirewallPortFilter).LocalPort -eq '8790')
$page = Get-NetTCPConnection -State Listen -LocalPort 8780
Must 'the page is closed to other computers' (-not ($page.LocalAddress | Where-Object { $_ -notin '127.0.0.1', '::1' }))
