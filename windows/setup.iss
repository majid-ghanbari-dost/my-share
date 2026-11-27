[Setup]
AppName=My Share
AppVersion=0.1.0
DefaultDirName={autopf}\My Share
OutputDir=..\dist
OutputBaseFilename=setup
[Files]
Source: "..\dist\MyShare.exe"; DestDir: "{app}"; Flags: ignoreversion
[Icons]
Name: "{autoprograms}\My Share"; Filename: "{app}\MyShare.exe"
