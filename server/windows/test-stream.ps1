# Serves a made-up camera at rtsp://127.0.0.1:8654/test for LiveCheck: a white box that moves over a gray picture,
# and a car horn.
param([string]$Folder)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force $Folder | Out-Null
Invoke-WebRequest 'https://github.com/bluenviron/mediamtx/releases/download/v1.9.3/mediamtx_v1.9.3_windows_amd64.zip' -OutFile "$Folder\mediamtx.zip"
if ((Get-FileHash "$Folder\mediamtx.zip").Hash -ne 'af2ce0dce3201e10c39dae4e6d8e52c983d6940b1fa0fdd7f3d16c87ac764626') { throw 'mediamtx is not the expected file' }
Expand-Archive -Force "$Folder\mediamtx.zip" $Folder
Set-Content "$Folder\test.yml" "rtspAddress: :8654`nrtmp: no`nhls: no`nwebrtc: no`nsrt: no`npaths:`n  test: {}"
Start-Process "$Folder\mediamtx.exe" "$Folder\test.yml" -RedirectStandardOutput "$Folder\mediamtx.log"
Start-Sleep 3
$ffmpeg = "$PSScriptRoot\..\build\ffmpeg\ffmpeg.exe"
$picture = 'color=gray:s=640x360:r=10[back];color=white:s=120x160:r=10[box];[back][box]overlay=x=''if(lt(mod(t,20),10),-200,-200+90*(mod(t,20)-10))'':y=120'
$horn = 'aevalsrc=0.3*(2*mod(420*t\,1)+2*mod(500*t\,1)-2)*lt(mod(t\,20)\,4):s=8000'
Start-Process $ffmpeg ('-nostdin -loglevel error -re -f lavfi -i "{0}" -f lavfi -i "{1}" -c:v libopenh264 -b:v 1M -g 20 -c:a pcm_mulaw -f rtsp -rtsp_transport tcp rtsp://127.0.0.1:8654/test' -f $picture, $horn) -RedirectStandardError "$Folder\ffmpeg.log"
