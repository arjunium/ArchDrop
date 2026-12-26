#ifndef PublishDir
  #error Run packaging\Build-Installer.ps1 to publish ArchDrop first.
#endif
#define AppExe "ArchDrop.App.exe"
#define AppVersion GetVersionNumbersString(PublishDir + "\" + AppExe)

[Setup]
AppId={{8D295CB0-477F-446C-97AC-C98AD4151931}
AppName=ArchDrop
AppVersion={#AppVersion}
AppPublisher=ArchDrop
DefaultDirName={localappdata}\Programs\ArchDrop
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.19041
WizardStyle=modern
DisableProgramGroupPage=yes
DisableDirPage=yes
SetupIconFile=..\src\ArchDrop.App\Assets\ArchDrop.ico
UninstallDisplayIcon={app}\{#AppExe}
OutputDir=..\artifacts
OutputBaseFilename=ArchDrop-Setup-x64
Compression=lzma2/normal
SolidCompression=yes
VersionInfoVersion={#AppVersion}
VersionInfoProductName=ArchDrop
VersionInfoDescription=ArchDrop Setup
CloseApplications=yes
RestartApplications=no

[Tasks]
Name: "desktopicon"; Description: "Create a &desktop shortcut"; Flags: unchecked

[Files]
Source: "{#PublishDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{userprograms}\ArchDrop"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"
Name: "{userdesktop}\ArchDrop"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "Launch ArchDrop"; WorkingDir: "{app}"; Flags: nowait postinstall skipifsilent
