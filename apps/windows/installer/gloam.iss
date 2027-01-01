; =============================================================================
;  Gloam - Windows installer (Inno Setup 6)
;
;  Gloam: The quiet browser. Built for architecture.
;  Developed by Ayush Gupta (c) 2026 Ayush Gupta
;
;  Build:
;    apps\windows\build-installer.ps1
;  or directly:
;    ISCC.exe /DAppVersion=1.4.1 apps\windows\installer\gloam.iss
;
;  Design notes:
;   - Per-user install by default (no admin prompt); the user may choose an
;     all-users install from the dialog.
;   - Stable AppId so future versions upgrade in place.
;   - build-installer.ps1 signs Gloam.exe, Setup and the uninstaller with the
;     Gloam code-signing certificate (self-signed unless a CA-issued cert is
;     supplied via -CertThumbprint). A self-signed certificate is not a public
;     CA certificate, so Windows SmartScreen may still warn on other PCs.
;   - Pass /DSignToolName=<name> together with -s<name>=<sign command> to ISCC
;     to enable signing; without it the script still compiles unsigned.
;   - Host-neutral: the exact same package will work with any release feed.
; =============================================================================

#ifndef AppVersion
  #define AppVersion "1.4.1"
#endif
#ifndef AppBuild
  #define AppBuild "0"
#endif
#ifndef SourceRoot
  #define SourceRoot "..\..\.."
#endif

#define AppName        "Gloam"
#define AppTagline     "The quiet browser. Built for architecture."
#define AppPublisher   "Ayush Gupta"
#define AppCopyright   "© 2026 Ayush Gupta"
#define AppExeName     "Gloam.exe"

[Setup]
AppId={{AE9A8AD4-B263-4C69-8FBC-7749C0C1972D}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
AppCopyright={#AppCopyright}
VersionInfoVersion={#AppVersion}.{#AppBuild}
VersionInfoCompany={#AppPublisher}
VersionInfoDescription=Gloam Setup - {#AppTagline}
VersionInfoCopyright={#AppCopyright}
VersionInfoProductName={#AppName}
VersionInfoProductTextVersion={#AppVersion}
VersionInfoTextVersion={#AppVersion}

DefaultDirName={autopf}\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
DisableWelcomePage=no
AllowNoIcons=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763

OutputDir=out
OutputBaseFilename=GloamSetup-{#AppVersion}
SetupIconFile={#SourceRoot}\brand\logo\exports\gloam.ico
UninstallDisplayIcon={app}\{#AppExeName}
UninstallDisplayName={#AppName} {#AppVersion}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
InfoBeforeFile=RELEASE.txt
SetupLogging=yes
#ifdef SignToolName
SignTool={#SignToolName}
SignedUninstaller=yes
#endif

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional shortcuts:"; Flags: unchecked

[Files]
Source: "{#SourceRoot}\target\release\{#AppExeName}"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceRoot}\README.md"; DestDir: "{app}"; DestName: "README.md"; Flags: ignoreversion
Source: "{#SourceRoot}\apps\windows\README.md"; DestDir: "{app}"; DestName: "WINDOWS.md"; Flags: ignoreversion
Source: "RELEASE.txt"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceRoot}\brand\BRAND_GUIDELINES.md"; DestDir: "{app}\brand"; Flags: ignoreversion
Source: "{#SourceRoot}\brand\logo\exports\gloam-icon-256.png"; DestDir: "{app}\brand"; Flags: ignoreversion
Source: "{#SourceRoot}\docs\V1.1_ROADMAP.md"; DestDir: "{app}\docs"; Flags: ignoreversion
Source: "{#SourceRoot}\lists\README.md"; DestDir: "{app}\lists"; DestName: "README.md"; Flags: ignoreversion
Source: "{#SourceRoot}\apps\windows\signing\gloam-codesign.cer"; DestDir: "{app}\signing"; Flags: ignoreversion
Source: "{#SourceRoot}\apps\windows\signing\README.md"; DestDir: "{app}\signing"; Flags: ignoreversion

[InstallDelete]
; Remove leftovers from the 0.1.0 preview when upgrading in place.
Type: files; Name: "{app}\PREVIEW.txt"

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#AppExeName}"; Comment: "{#AppTagline}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExeName}"; Tasks: desktopicon; Comment: "{#AppTagline}"

[Run]
Filename: "{app}\{#AppExeName}"; Description: "Launch {#AppName}"; Flags: nowait postinstall skipifsilent
; Silent in-app auto-update relaunch: Gloam runs the installer with /AUTOLAUNCH=1.
Filename: "{app}\{#AppExeName}"; Flags: nowait; Check: AutoLaunchRequested

[Code]
function AutoLaunchRequested: Boolean;
begin
  Result := ExpandConstant('{param:autolaunch|0}') = '1';
end;

// In-app updates pass /DELETEINSTALLER=1. Once installation has completed
// successfully, a hidden cmd waits briefly for this setup process to exit and
// then deletes the downloaded setup file ({srcexe}) so updates never leave an
// installer copy behind. Cancelled or failed installs never reach ssDone, so
// the installer is kept in those cases.
procedure CurStepChanged(CurStep: TSetupStep);
var
  ResultCode: Integer;
begin
  if (CurStep = ssDone) and (ExpandConstant('{param:deleteinstaller|0}') = '1') then
    Exec(
      ExpandConstant('{cmd}'),
      '/c ping 127.0.0.1 -n 3 >nul & del /f /q "' + ExpandConstant('{srcexe}') + '"',
      '',
      SW_HIDE,
      ewNoWait,
      ResultCode
    );
end;
