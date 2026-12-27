; SPDX-License-Identifier: GPL-3.0-only
; Revera Desktop — Windows Inno Setup Installer Script
; Build after running:
;   .\gradlew.bat :desktop:createDistributable --no-daemon
; Optional compact lossless staging (ZIP_STORED JARs):
;   python prepare-win-installer-dist.py --version 1.1.0 --run-iscc
; Compile with Inno Setup 6:
;   iscc /DMyAppVersion=1.1.0 /DDistDir=..\build\compose\binaries\main\app\Revera revera-setup.iss

#ifndef MyAppVersion
  #define MyAppVersion "1.1.0-beta.3"
#endif

#ifndef MyAppNumericVersion
  #define MyAppNumericVersion "1.1.0.0"
#endif

#ifndef DistDir
  #define DistDir "..\build\compose\binaries\main\app\Revera"
#endif

#define MyAppName "Revera"
#define MyAppPublisher "Revera Contributors"
#define MyAppURL "https://github.com/caruno-git/Revera"
#define MyAppExeName "Revera.exe"
#define MyAppAssocExtMp3 ".mp3"
#define MyAppAssocExtFlac ".flac"
#define MyAppAssocExtOgg ".ogg"
#define MyAppAssocExtWav ".wav"
#define MyAppAssocExtM4a ".m4a"
#define MyAppAssocExtOpus ".opus"
#define MyAppAssocKey "Revera.AudioFile"

[Setup]
AppId={{78F89C3C-4E12-4F55-97E4-6620C6AC2E91}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
VersionInfoVersion={#MyAppNumericVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}/issues
AppUpdatesURL={#MyAppURL}/releases
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableDirPage=no
DisableProgramGroupPage=auto
LicenseFile=..\..\..\LICENSE
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir=..\build\installer
OutputBaseFilename=Revera-Setup-{#MyAppVersion}-windows-x64
SetupIconFile=icons\revera.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
UninstallDisplayName={#MyAppName}
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
ChangesAssociations=yes
CloseApplications=yes
CloseApplicationsFilter={#MyAppExeName}
RestartApplications=no
AppMutex=ReveraDesktopSingleInstanceMutex

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "arabic"; MessagesFile: "compiler:Languages\Arabic.isl"
Name: "brazilianportuguese"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"
Name: "bulgarian"; MessagesFile: "compiler:Languages\Bulgarian.isl"
Name: "catalan"; MessagesFile: "compiler:Languages\Catalan.isl"
Name: "czech"; MessagesFile: "compiler:Languages\Czech.isl"
Name: "danish"; MessagesFile: "compiler:Languages\Danish.isl"
Name: "dutch"; MessagesFile: "compiler:Languages\Dutch.isl"
Name: "finnish"; MessagesFile: "compiler:Languages\Finnish.isl"
Name: "french"; MessagesFile: "compiler:Languages\French.isl"
Name: "german"; MessagesFile: "compiler:Languages\German.isl"
Name: "hebrew"; MessagesFile: "compiler:Languages\Hebrew.isl"
Name: "hungarian"; MessagesFile: "compiler:Languages\Hungarian.isl"
Name: "italian"; MessagesFile: "compiler:Languages\Italian.isl"
Name: "japanese"; MessagesFile: "compiler:Languages\Japanese.isl"
Name: "korean"; MessagesFile: "compiler:Languages\Korean.isl"
Name: "norwegian"; MessagesFile: "compiler:Languages\Norwegian.isl"
Name: "polish"; MessagesFile: "compiler:Languages\Polish.isl"
Name: "portuguese"; MessagesFile: "compiler:Languages\Portuguese.isl"
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "slovak"; MessagesFile: "compiler:Languages\Slovak.isl"
Name: "slovenian"; MessagesFile: "compiler:Languages\Slovenian.isl"
Name: "spanish"; MessagesFile: "compiler:Languages\Spanish.isl"
Name: "swedish"; MessagesFile: "compiler:Languages\Swedish.isl"
Name: "tamil"; MessagesFile: "compiler:Languages\Tamil.isl"
Name: "thai"; MessagesFile: "compiler:Languages\Thai.isl"
Name: "turkish"; MessagesFile: "compiler:Languages\Turkish.isl"
Name: "ukrainian"; MessagesFile: "compiler:Languages\Ukrainian.isl"

[CustomMessages]
TaskAutostart=Launch Revera automatically when Windows starts
russian.TaskAutostart=Запускать Revera автоматически при входе в Windows
TaskAssocAudio=Associate local audio files (.mp3, .flac, .ogg, .wav, .m4a, .opus)
russian.TaskAssocAudio=Ассоциировать локальные аудиофайлы (.mp3, .flac, .ogg, .wav, .m4a, .opus)
GroupShortcuts=Shortcuts:
russian.GroupShortcuts=Ярлыки:
GroupIntegration=System Integration:
russian.GroupIntegration=Интеграция с системой:

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:GroupShortcuts}"
Name: "autostart"; Description: "{cm:TaskAutostart}"; GroupDescription: "{cm:GroupIntegration}"; Flags: unchecked
Name: "assoc_audio"; Description: "{cm:TaskAssocAudio}"; GroupDescription: "{cm:GroupIntegration}"; Flags: unchecked

[InstallDelete]
; Clean stale versioned binaries and runtime before copying new files on upgrade.
; User data in %LOCALAPPDATA%\Revera and %APPDATA%\Revera is outside {app} and untouched.
Type: files; Name: "{app}\app\*.jar"
Type: files; Name: "{app}\app\skiko-*.dll"
Type: files; Name: "{app}\app\skiko-*.dll.sha256"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{group}\{cm:UninstallProgram,{#MyAppName}}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Registry]
; Optional autostart on user logon
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "{#MyAppName}"; ValueData: """{app}\{#MyAppExeName}"""; Flags: uninsdeletevalue; Tasks: autostart

; Optional audio file associations under HKCU (safe for per-user installs)
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocKey}"; ValueType: string; ValueName: ""; ValueData: "Revera Audio File"; Flags: uninsdeletekey; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocKey}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\{#MyAppExeName},0"; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocKey}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" ""%1"""; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtMp3}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtFlac}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtOgg}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtWav}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtM4a}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio
Root: HKCU; Subkey: "Software\Classes\{#MyAppAssocExtOpus}\OpenWithProgids"; ValueType: string; ValueName: "{#MyAppAssocKey}"; ValueData: ""; Flags: uninsdeletevalue; Tasks: assoc_audio

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#StringChange(MyAppName, '&', '&&')}}"; Flags: nowait postinstall skipifsilent

[Code]
function InitializeSetup(): Boolean;
var
  ResultCode: Integer;
begin
  // Gracefully close any running Revera.exe (including tray-minimized instances) before upgrading files.
  Exec('taskkill.exe', '/IM {#MyAppExeName} /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(250);
  Exec('taskkill.exe', '/F /IM {#MyAppExeName} /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(250);
  Result := True;
end;
