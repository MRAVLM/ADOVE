; ADOVE Windows installer (NSIS 3.x)
; Build: bash installer/build.sh
; Test build: makensis /DTESTBUILD /DSTAGE=... /DOUTFILE=... installer/adove.nsi

Unicode true
!include "MUI2.nsh"

!ifndef STAGE
  !define STAGE "..\dist\stage"
!endif
!ifndef OUTFILE
  !define OUTFILE "..\dist\ADOVE-Setup-3.5.0.exe"
!endif

!define APP_NAME "ADOVE"
!define APP_VERSION "3.5.0"
!define APP_PUBLISHER "MRAVLM"
!define APP_EXE "ADOVE.exe"
!define GUIDE "INSTALL_MODELS_FA.html"

Name "${APP_NAME} ${APP_VERSION}"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\ADOVE"
InstallDirRegKey HKCU "Software\ADOVE" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
SetCompressorDictSize 64

VIProductVersion "3.5.0.0"
VIAddVersionKey "ProductName" "${APP_NAME}"
VIAddVersionKey "FileDescription" "ADOVE installer"
VIAddVersionKey "FileVersion" "3.5.0.0"
VIAddVersionKey "ProductVersion" "${APP_VERSION}"
VIAddVersionKey "CompanyName" "${APP_PUBLISHER}"
VIAddVersionKey "LegalCopyright" "MIT"

!define MUI_ICON "${STAGE}\ADOVE.ico"
!define MUI_UNICON "${STAGE}\ADOVE.ico"
!define MUI_ABORTWARNING

!define MUI_FINISHPAGE_RUN "$INSTDIR\${GUIDE}"
!define MUI_FINISHPAGE_RUN_TEXT "نمایش راهنمای نصب مدل‌ها"
!define MUI_FINISHPAGE_LINK "راهنمای نصب مدل‌ها"
!define MUI_FINISHPAGE_LINK_LOCATION "$INSTDIR\${GUIDE}"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "Farsi"

Section "ADOVE" SecMain
  SetOutPath "$INSTDIR"
  SetOverwrite on
  File /r "${STAGE}\*.*"

  WriteRegStr HKCU "Software\ADOVE" "InstallDir" "$INSTDIR"

  !ifndef TESTBUILD
    CreateDirectory "$SMPROGRAMS\ADOVE"
    CreateShortcut "$SMPROGRAMS\ADOVE\ADOVE.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\ADOVE.ico" 0
    CreateShortcut "$SMPROGRAMS\ADOVE\راهنمای نصب مدل‌ها.lnk" "$INSTDIR\${GUIDE}" "" "$INSTDIR\ADOVE.ico" 0
    CreateShortcut "$SMPROGRAMS\ADOVE\نصب پیش‌نیازها.lnk" "$INSTDIR\install_prereqs.cmd" "" "$INSTDIR\ADOVE.ico" 0
    CreateShortcut "$DESKTOP\ADOVE.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\ADOVE.ico" 0

    WriteUninstaller "$INSTDIR\Uninstall.exe"
    CreateShortcut "$SMPROGRAMS\ADOVE\حذف ADOVE.lnk" "$INSTDIR\Uninstall.exe" "" "$INSTDIR\ADOVE.ico" 0

    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "DisplayName" "ADOVE"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "DisplayVersion" "${APP_VERSION}"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "Publisher" "${APP_PUBLISHER}"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "InstallLocation" "$INSTDIR"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "DisplayIcon" "$INSTDIR\ADOVE.ico"
    WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "UninstallString" "$\"$INSTDIR\Uninstall.exe$\""
    WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "NoModify" 1
    WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE" "NoRemove" 0
  !endif
SectionEnd

Section "Uninstall"
  Delete "$DESKTOP\ADOVE.lnk"
  Delete "$SMPROGRAMS\ADOVE\ADOVE.lnk"
  Delete "$SMPROGRAMS\ADOVE\راهنمای نصب مدل‌ها.lnk"
  Delete "$SMPROGRAMS\ADOVE\نصب پیش‌نیازها.lnk"
  Delete "$SMPROGRAMS\ADOVE\حذف ADOVE.lnk"
  RMDir "$SMPROGRAMS\ADOVE"

  RMDir /r "$INSTDIR\resources"
  RMDir /r "$INSTDIR\locales"
  RMDir /r "$INSTDIR\adove_cli"
  RMDir /r "$INSTDIR\Tools"

  Delete "$INSTDIR\ADOVE.exe"
  Delete "$INSTDIR\ADOVE.ico"
  Delete "$INSTDIR\*.dll"
  Delete "$INSTDIR\*.pak"
  Delete "$INSTDIR\*.bin"
  Delete "$INSTDIR\icudtl.dat"
  Delete "$INSTDIR\version"
  Delete "$INSTDIR\LICENSE"
  Delete "$INSTDIR\LICENSES.chromium.html"
  Delete "$INSTDIR\INSTALL_MODELS_FA.html"
  Delete "$INSTDIR\INSTALL_MODELS_FA.md"
  Delete "$INSTDIR\logo.png"
  Delete "$INSTDIR\install_prereqs.ps1"
  Delete "$INSTDIR\install_prereqs.cmd"
  Delete "$INSTDIR\Uninstall.exe"

  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ADOVE"
  DeleteRegKey HKCU "Software\ADOVE"
  ; Keep faster-whisper-large-v3 and any user files; remove the folder only if empty.
  RMDir "$INSTDIR"
SectionEnd
