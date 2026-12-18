; scripts/ci/windows.nsi v1.9.13 | author: Peter | copyright (c) 2026 Peter
; created: 2026-12-18T15:21:58+08:00
; updated: 2026-12-18T15:21:58+08:00
; desc: 按用户安装播放器，卸载时只移除本次打包的文件。

Unicode true
!include "MUI2.nsh"
!include "x64.nsh"
Name "PPlayer"
OutFile "../release/PPlayer-${VERSION}-Windows-x64-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\PPlayer"
RequestExecutionLevel user
SetCompressor /SOLID zlib
ShowInstDetails show
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "PPlayer"
VIAddVersionKey "FileDescription" "PPlayer Installer"
VIAddVersionKey "LegalCopyright" "${COPYRIGHT}"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
!define MUI_ICON "../ports-work/app.ico"
!define MUI_UNICON "../ports-work/app.ico"
!define MUI_ABORTWARNING
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_LICENSE "license.txt"
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\PPlayer.exe"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"
!insertmacro MUI_LANGUAGE "English"
Function .onInit
  ${If} ${RunningX64}
  ${Else}
    MessageBox MB_ICONSTOP "PPlayer requires 64-bit Windows."
    Abort
  ${EndIf}
FunctionEnd
Section
  SetShellVarContext current
  SetOutPath "$INSTDIR"
  File /r "../ports-work/packed/PPlayer-win32-x64/*"
  File /oname=PPlayer-LICENSE.txt "../../LICENSE"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\PPlayer.lnk" "$INSTDIR\PPlayer.exe" "" "$INSTDIR\PPlayer.exe" 0
  CreateShortcut "$DESKTOP\PPlayer.lnk" "$INSTDIR\PPlayer.exe" "" "$INSTDIR\PPlayer.exe" 0
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "DisplayName" "PPlayer"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "Publisher" "${AUTHOR}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "DisplayIcon" "$INSTDIR\PPlayer.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer" "NoRepair" 1
SectionEnd
Section "Uninstall"
  SetShellVarContext current
  Delete "$SMPROGRAMS\PPlayer.lnk"
  Delete "$DESKTOP\PPlayer.lnk"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\PPlayer"
  Delete "$INSTDIR\PPlayer-LICENSE.txt"
  Delete "$INSTDIR\Uninstall.exe"
  !include "remove-files.nsh"
  RMDir "$INSTDIR"
SectionEnd
