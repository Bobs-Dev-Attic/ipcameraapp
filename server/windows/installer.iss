; Makes IPCameraServer-Setup.exe with Inno Setup: iscc /DVersion=1.2.3 /DSource=folder installer.iss

[Setup]
AppId={{6B0E3B53-0C5E-4B0F-9A8E-6D3C1C6A7F21}
AppName=IP Camera Server
AppVersion={#Version}
AppPublisher=Bobs-Dev-Attic
AppPublisherURL=https://github.com/Bobs-Dev-Attic/ipcameraapp
DefaultDirName={autopf}\IP Camera Server
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir=.
OutputBaseFilename=IPCameraServer-Setup
Compression=lzma2
SolidCompression=yes
; The service is stopped below instead.
CloseApplications=no

[InstallDelete]
; Parts of an older version with other names must not be loaded as well.
Type: filesandordirs; Name: "{app}\program"
Type: filesandordirs; Name: "{app}\runtime"
Type: filesandordirs; Name: "{app}\ffmpeg"
Type: filesandordirs; Name: "{app}\native"
Type: filesandordirs; Name: "{app}\models"
Type: filesandordirs; Name: "{app}\rclone"

[Files]
Source: "{#Source}\*"; DestDir: "{app}"; Flags: recursesubdirs ignoreversion

[Dirs]
Name: "{commonappdata}\IPCameraServer"

[Icons]
Name: "{autoprograms}\IP Camera Server"; Filename: "http://localhost:8780/"

[Run]
; Only the service (S-1-5-19), Windows (S-1-5-18) and administrators may read the settings, which hold the passwords of cameras, email and the cloud.
Filename: "{sys}\icacls.exe"; Parameters: """{commonappdata}\IPCameraServer"" /inheritance:r /grant:r ""*S-1-5-19:(OI)(CI)F"" ""*S-1-5-18:(OI)(CI)F"" ""*S-1-5-32-544:(OI)(CI)F"""; Flags: runhidden
Filename: "{app}\service.exe"; Parameters: "install"; Flags: runhidden; StatusMsg: "Setting up the service..."; Check: not ServiceExists
; An account with few rights, as the server handles data from the network.
Filename: "{sys}\sc.exe"; Parameters: "config IPCameraServer obj= ""NT AUTHORITY\LocalService"""; Flags: runhidden
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""IP Camera Server"""; Flags: runhidden
; Windows calls many home networks public, so the rule goes by address: only this network, and Tailscale's.
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""IP Camera Server"" dir=in action=allow protocol=TCP localport=8790 remoteip=localsubnet,100.64.0.0/10 program=""{app}\runtime\bin\java.exe"""; Flags: runhidden
; For installing new versions when the page is asked to.
Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File ""{app}\update.ps1"" -Register"; Flags: runhidden
Filename: "{sys}\net.exe"; Parameters: "start IPCameraServer"; Flags: runhidden; StatusMsg: "Starting the service..."
Filename: "http://localhost:8780/"; Description: "Open its page"; Flags: postinstall shellexec nowait skipifsilent

[UninstallRun]
Filename: "{sys}\net.exe"; Parameters: "stop IPCameraServer"; Flags: runhidden; RunOnceId: "stop"
Filename: "{app}\service.exe"; Parameters: "uninstall"; Flags: runhidden; RunOnceId: "service"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""IP Camera Server"""; Flags: runhidden; RunOnceId: "firewall"
Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File ""{app}\update.ps1"" -Unregister"; Flags: runhidden; RunOnceId: "update"

[UninstallDelete]
Type: filesandordirs; Name: "{app}\update"

[Code]
function ServiceExists: Boolean;
begin
  Result := RegKeyExists(HKLM, 'SYSTEM\CurrentControlSet\Services\IPCameraServer');
end;

{ The files of a running service cannot be replaced. }
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Code: Integer;
begin
  if ServiceExists then
    Exec(ExpandConstant('{sys}\net.exe'), 'stop IPCameraServer', '', SW_HIDE, ewWaitUntilTerminated, Code);
  Result := '';
end;

procedure CurUninstallStepChanged(Step: TUninstallStep);
begin
  if (Step = usPostUninstall) and not UninstallSilent then
    MsgBox('The settings and recordings are still there, in ' + ExpandConstant('{commonappdata}\IPCameraServer') +
      ' unless you chose another folder. Delete that folder if you do not need them.', mbInformation, MB_OK);
end;
