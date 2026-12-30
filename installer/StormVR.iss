#define MyAppName "StormVR"
#define MyAppVersion "0.1.0"
#define MyAppPublisher "StormVR"
#define MyAppExeName "StormVR.exe"

[Setup]
AppId={{A42C6D8B-7F3E-4C87-A1C2-1B6B7B7D2026}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\StormVR
DefaultGroupName=StormVR
DisableProgramGroupPage=yes
OutputDir=..\artifacts\installer
OutputBaseFilename=StormVR-Setup
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesInstallIn64BitMode=x64
MinVersion=10.0
PrivilegesRequired=admin
UninstallDisplayIcon={app}\{#MyAppExeName}

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "brazilianportuguese"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"

[Tasks]
Name: "desktopicon"; Description: "Criar atalho na área de trabalho"; GroupDescription: "Atalhos adicionais:"; Flags: unchecked

[Files]
Source: "..\artifacts\publish\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\StormVR"; Filename: "{app}\{#MyAppExeName}"
Name: "{autodesktop}\StormVR"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "Abrir StormVR"; Flags: postinstall nowait skipifsilent
