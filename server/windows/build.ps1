# Builds IPCameraServer-Setup.exe. Needs JDK 21 or newer, Inno Setup 6 and Visual Studio's C++ runtime files.
# First: .\gradlew :server:program :server:unpackFfmpeg
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$built = "$here\..\build"
$out = "$built\windows"
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory $out | Out-Null

function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what failed ($LASTEXITCODE)" } }

& "$env:JAVA_HOME\bin\jlink" --add-modules java.base,java.desktop,java.logging,jdk.crypto.ec,java.security.sasl,jdk.crypto.mscapi,jdk.httpserver,jdk.unsupported `
    --strip-debug --no-header-files --no-man-pages --compress zip-6 --output "$out\runtime"
Check 'jlink'
foreach ($part in 'program', 'native', 'models', 'rclone', 'ffmpeg') { Copy-Item -Recurse "$built\$part" "$out\$part" }

# The detection library needs these from Microsoft, and not every PC has them.
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$studio = & $vswhere -latest -products * -property installationPath
$crt = Get-ChildItem "$studio\VC\Redist\MSVC\*\x64\Microsoft.VC*.CRT" | Sort-Object FullName | Select-Object -Last 1
foreach ($name in 'msvcp140.dll', 'msvcp140_1.dll', 'vcruntime140.dll', 'vcruntime140_1.dll') {
    Copy-Item -Force "$crt\$name" "$out\runtime\bin\$name"
}

$service = "$out\service.exe"
Invoke-WebRequest 'https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW.NET461.exe' -OutFile $service
if ((Get-FileHash $service).Hash -ne 'b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f') { throw 'WinSW is not the expected file' }
Copy-Item "$here\service.xml", "$here\NOTICE.txt", "$here\update.ps1" $out

$version = (Select-String '^versionName=(.+)$' "$here\..\..\version.properties").Matches[0].Groups[1].Value.Trim()
Set-Content "$out\version.txt" $version
$iscc = (Get-Command iscc -ErrorAction SilentlyContinue).Source
if (-not $iscc) { $iscc = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe" }
& $iscc /Qp "/DVersion=$version" "/DSource=$((Resolve-Path $out).Path)" "/O$((Resolve-Path $built).Path)" "$here\installer.iss"
Check 'Inno Setup'
Get-Item "$built\IPCameraServer-Setup.exe" | Select-Object Name, Length
