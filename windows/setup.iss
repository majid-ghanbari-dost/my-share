[Setup]
AppName=My Share
AppVersion=0.1.0
DefaultDirName={autopf}\My Share
OutputDir=..\dist
OutputBaseFilename=setup
PrivilegesRequired=admin
[Files]
Source: "..\dist\MyShare.exe"; DestDir: "{app}"; Flags: ignoreversion
[Icons]
Name: "{autoprograms}\My Share"; Filename: "{app}\MyShare.exe"
[Run]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""My Share Discovery"" dir=in action=allow protocol=UDP localport=47777 profile=private"; Flags: runhidden
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""My Share Transfer"" dir=in action=allow protocol=TCP localport=47778 profile=private"; Flags: runhidden
[UninstallRun]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""My Share Discovery"""; Flags: runhidden
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""My Share Transfer"""; Flags: runhidden
