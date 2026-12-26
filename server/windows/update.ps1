# Installs the newest release of IP Camera Server. Windows runs this as a task with full rights, which the server may start but
# not change: what is installed, and from where, is only decided here. The folder of this file is closed to everyone but administrators.
# With -Register it sets up the task, and with -Unregister it removes it.
param([switch] $Register, [switch] $Unregister)
$ErrorActionPreference = 'Stop'
# Showing the progress makes downloads many times slower.
$ProgressPreference = 'SilentlyContinue'
$name = 'IP Camera Server update'

if ($Register -or $Unregister) {
    $scheduler = New-Object -ComObject Schedule.Service
    $scheduler.Connect()
    $root = $scheduler.GetFolder('\')
    if ($Unregister) { $root.DeleteTask($name, 0); exit }
    # Elsewhere anyone might change this file, and so get full rights. New versions then have to be installed by hand.
    if (-not $PSScriptRoot.StartsWith("$env:ProgramFiles\", 'OrdinalIgnoreCase')) { exit }
    $task = $scheduler.NewTask(0)
    $task.RegistrationInfo.Description = 'Installs the newest version of IP Camera Server when its page is asked to.'
    $task.Principal.UserId = 'S-1-5-18'
    $task.Principal.LogonType = 5
    $task.Principal.RunLevel = 1
    $task.Settings.DisallowStartIfOnBatteries = $false
    $task.Settings.StopIfGoingOnBatteries = $false
    $task.Settings.MultipleInstances = 2
    $task.Settings.ExecutionTimeLimit = 'PT1H'
    $action = $task.Actions.Create(0)
    $action.Path = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe"
    $action.Arguments = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    # Windows and administrators may do anything, and the service's account may look at it and start it.
    $root.RegisterTaskDefinition($name, $task, 6, $null, $null, 5, 'O:BAG:BAD:P(A;;FA;;;SY)(A;;FA;;;BA)(A;;FRFX;;;LS)') | Out-Null
    exit
}

$folder = "$PSScriptRoot\update"
New-Item -ItemType Directory -Force $folder | Out-Null
function Say($state, $message = '') {
    [IO.File]::WriteAllText("$folder\state.json", (ConvertTo-Json @{ state = $state; message = $message }))
}
$setup = "$folder\Setup.exe"
try {
    Say 'downloading'
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $release = Invoke-RestMethod 'https://api.github.com/repos/Bobs-Dev-Attic/ipcameraapp/releases/latest' -UserAgent 'IPCameraServer' -TimeoutSec 60
    if ($release.name -notmatch '^v(\d+\.\d+\.\d+)\b') { throw 'The answer from GitHub was not understood.' }
    $version = $Matches[1]
    if ([version] $version -le [version] (Get-Content "$PSScriptRoot\version.txt" -Raw).Trim()) {
        Say 'done' 'This is already the newest version.'
        exit
    }
    $file = @($release.assets | Where-Object { $_.name -eq 'IPCameraServer-Setup.exe' })[0]
    if (-not $file -or $file.browser_download_url -notlike 'https://github.com/Bobs-Dev-Attic/ipcameraapp/releases/download/*') { throw 'The release has no installer.' }
    if ($file.digest -notmatch '^sha256:([0-9a-f]{64})$') { throw 'The release has no checksum.' }
    $expected = $Matches[1]
    Invoke-WebRequest $file.browser_download_url -OutFile $setup -UseBasicParsing -UserAgent 'IPCameraServer'
    if ((Get-FileHash $setup -Algorithm SHA256).Hash -ne $expected) { throw 'The download is damaged. Try again.' }

    Say 'installing' $version
    # Antivirus programs that the user told to trust this program's folder then also trust the installer.
    $env:TEMP = $env:TMP = $folder
    $done = $null
    try { $done = Start-Process $setup "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /LOG=`"$folder\setup.log`"" -Wait -PassThru } catch { $reason = $_.Exception.Message }
    if (-not $done -or $done.ExitCode -ne 0) {
        if ($done) { $reason = "it ended with $($done.ExitCode)" }
        throw "The installer did not finish ($reason). An antivirus program may have stopped it, such as Avast with its Hardened Mode. Switch that off for a moment and try again, or install it yourself from the release page."
    }
    Say 'done' "Version $version is installed."
} catch {
    Say 'failed' $_.Exception.Message
} finally {
    Remove-Item $setup -Force -ErrorAction SilentlyContinue
    # Setup stops the service first, so it may still be off if something went wrong.
    Start-Service IPCameraServer -ErrorAction SilentlyContinue
}
