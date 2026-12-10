; BDDM installer (NSIS 3). Installs for the current user only: no admin
; rights, files in %LOCALAPPDATA%\Programs\BDDM. Settings and download
; history stay in %APPDATA%\BDDM.
;
; Build (from the BDDM folder, after building build\BDDM.exe and the
; extensions):   makensis installer\BDDM.nsi

Unicode true
Target amd64-unicode
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "FileFunc.nsh"
!include "Sections.nsh"
!include "WordFunc.nsh"
!insertmacro GetParameters
!insertmacro GetOptions
!insertmacro WordFind

!ifndef VERSION
  !define VERSION "1.6.5"
!endif
!define APP "BDDM"
!define APPNAME "BDDM Download Manager"
!define APP_USER_MODEL_ID "BDDM.DownloadManager"
!define UNKEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\BDDM"
!define RUNKEY "Software\Microsoft\Windows\CurrentVersion\Run"
!define MAGNET_PROGID "BDDM.Magnet"
!define MAGNET_USERCHOICE "Software\Microsoft\Windows\Shell\Associations\UrlAssociations\magnet\UserChoice"

Name "${APPNAME}"
OutFile "..\BDDM-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\BDDM"
InstallDirRegKey HKCU "Software\BDDM" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
BrandingText "BDDM ${VERSION}"

VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "${APPNAME}"
VIAddVersionKey "FileDescription" "BDDM Download Manager setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "BDDM"

!define MUI_ICON "BDDM.ico"
!define MUI_UNICON "BDDM.ico"
!define MUI_ABORTWARNING

!define MUI_WELCOMEPAGE_TEXT "This installs BDDM ${VERSION} for your Windows account (no administrator rights needed).$\r$\n$\r$\nIf BDDM is running, it is closed first; running downloads are paused and continue when BDDM starts again.$\r$\n$\r$\nYour settings and download history are kept."
!insertmacro MUI_PAGE_WELCOME
!define MUI_COMPONENTSPAGE_NODESC
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TEXT "BDDM is installed.$\r$\n$\r$\nNext, add the BDDM extension to your browser (Chrome, Edge, Brave, Firefox) so downloads go to BDDM. The guide shows how; it takes a minute."
!define MUI_FINISHPAGE_RUN "$INSTDIR\BDDM.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Start BDDM now"
!define MUI_FINISHPAGE_SHOWREADME
!define MUI_FINISHPAGE_SHOWREADME_TEXT "Show how to add the browser extension"
!define MUI_FINISHPAGE_SHOWREADME_FUNCTION ShowExtensionGuide
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "English"

; Run a BDDM.exe helper (GUI subsystem) without nsExec. nsExec waits on a
; console that a -H=windowsgui process never attaches, which froze Setup
; at "Extract: BDDM.exe" and could leave a white WebView2 flash. CreateProcess
; + WaitForSingleObject has a hard timeout and kills the helper if it hangs.
; The helper itself is also headless (-quit / -register never open a window).
!macro ExecBDDMHelper EXE ARGS TIMEOUTMS
  Push $0
  Push $1
  Push $2
  Push $3
  Push $4
  Push $5
  Push $6
  System::Alloc 104
  Pop $0
  System::Call "*$0(i 104)"
  System::Alloc 24
  Pop $1
  StrCpy $2 '"${EXE}" ${ARGS}'
  System::Call "kernel32::CreateProcessW(w `${EXE}`, t r2, p 0, p 0, i 0, i 0x08000000, p 0, p 0, p r0, p r1) i .r3"
  ${If} $3 != 0
    System::Call "*$1(p .r4, p .r5)"
    System::Call "kernel32::WaitForSingleObject(p r4, i ${TIMEOUTMS}) i .r6"
    IntCmp $6 258 0 +2 +2
      System::Call "kernel32::TerminateProcess(p r4, i 1)"
    System::Call "kernel32::CloseHandle(p r4)"
    System::Call "kernel32::CloseHandle(p r5)"
  ${EndIf}
  System::Free $0
  System::Free $1
  Pop $6
  Pop $5
  Pop $4
  Pop $3
  Pop $2
  Pop $1
  Pop $0
!macroend

; Asks a running BDDM to save and quit, then waits for it to exit.
; Force-kill only if it is still running after that wait, so an in-app
; update is not reported as "BDDM stopped working".
!macro StopBDDM EXE
  !define StopBDDM_ID ${__LINE__}
  IfFileExists "${EXE}" 0 skip_quit_${StopBDDM_ID}
    !insertmacro ExecBDDMHelper "${EXE}" "-quit" 8000
  skip_quit_${StopBDDM_ID}:
  StrCpy $R9 0
  loop_wait_${StopBDDM_ID}:
    nsExec::ExecToStack 'cmd /c tasklist /FI "IMAGENAME eq BDDM.exe" /NH | find /I "BDDM.exe"'
    Pop $R8
    Pop $R7
    IntCmp $R8 0 still_${StopBDDM_ID} done_${StopBDDM_ID} still_${StopBDDM_ID}
  still_${StopBDDM_ID}:
    IntCmp $R9 16 force_${StopBDDM_ID} wait_${StopBDDM_ID} force_${StopBDDM_ID}
  wait_${StopBDDM_ID}:
    Sleep 500
    IntOp $R9 $R9 + 1
    Goto loop_wait_${StopBDDM_ID}
  force_${StopBDDM_ID}:
    nsExec::Exec 'taskkill /IM BDDM.exe /F'
    Sleep 500
  done_${StopBDDM_ID}:
  !undef StopBDDM_ID
!macroend

Section "BDDM (required)" SecMain
  SectionIn RO
  InitPluginsDir
  SetOutPath "$PLUGINSDIR"
  File "..\build\BDDM.exe"
  !insertmacro StopBDDM "$PLUGINSDIR\BDDM.exe"

  SetOutPath "$INSTDIR"
  File "..\build\BDDM.exe"
  File "..\INSTALL.txt"
  File "BDDM.ico"
  File "/oname=BDDM.png" "..\ui\icon.png"

  ; The browser extension: a folder for "Load unpacked" (Chrome, Edge,
  ; Brave, Opera, Vivaldi) and the Firefox package.
  RMDir /r "$INSTDIR\extension"
  SetOutPath "$INSTDIR\extension\chromium"
  File /r "..\extension\dist\chromium\*.*"
  SetOutPath "$INSTDIR\extension"
  File "..\BDDM-firefox.xpi"
  File /nonfatal "..\BDDM-firefox-signed.xpi" ; only after extension\sign-firefox
  SetOutPath "$INSTDIR"

  CreateDirectory "$SMPROGRAMS\BDDM"
  CreateShortcut "$SMPROGRAMS\BDDM\BDDM.lnk" "$INSTDIR\BDDM.exe" "" "$INSTDIR\BDDM.ico"
  CreateShortcut "$SMPROGRAMS\BDDM\Browser extension guide.lnk" "$INSTDIR\INSTALL.txt"
  CreateShortcut "$SMPROGRAMS\BDDM\Browser extension folder.lnk" "$INSTDIR\extension"
  CreateShortcut "$SMPROGRAMS\BDDM\Uninstall BDDM.lnk" "$INSTDIR\Uninstall.exe"

  WriteRegStr HKCU "Software\BDDM" "InstallDir" "$INSTDIR"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  WriteRegStr HKCU "${UNKEY}" "DisplayName" "${APPNAME}"
  WriteRegStr HKCU "${UNKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNKEY}" "Publisher" "BDDM"
  WriteRegStr HKCU "${UNKEY}" "DisplayIcon" "$INSTDIR\BDDM.exe"
  WriteRegStr HKCU "${UNKEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "${UNKEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNKEY}" "NoRepair" 1
  WriteRegDWORD HKCU "${UNKEY}" "EstimatedSize" 20000

  ; magnet: links open in BDDM (item 142). BDDM is always listed in
  ; Windows "Default apps"; it becomes the magnet handler only when no
  ; other app has magnet links, so another torrent app is never replaced.
  WriteRegStr HKCU "Software\Classes\${MAGNET_PROGID}" "" "URL:Magnet Protocol"
  WriteRegStr HKCU "Software\Classes\${MAGNET_PROGID}" "URL Protocol" ""
  WriteRegStr HKCU "Software\Classes\${MAGNET_PROGID}\DefaultIcon" "" '"$INSTDIR\BDDM.exe",0'
  WriteRegStr HKCU "Software\Classes\${MAGNET_PROGID}\shell\open\command" "" '"$INSTDIR\BDDM.exe" -protocol -- "%1"'
  WriteRegStr HKCU "Software\BDDM\Capabilities" "ApplicationName" "${APPNAME}"
  WriteRegStr HKCU "Software\BDDM\Capabilities" "ApplicationDescription" "Downloads files, videos and torrents."
  WriteRegStr HKCU "Software\BDDM\Capabilities\URLAssociations" "magnet" "${MAGNET_PROGID}"
  WriteRegStr HKCU "Software\RegisteredApplications" "BDDM" "Software\BDDM\Capabilities"

  StrCpy $R0 "1" ; 1 = BDDM may use the magnet key
  ReadRegStr $R1 HKCU "${MAGNET_USERCHOICE}" "ProgId"
  ${If} $R1 != ""
  ${AndIf} $R1 != "${MAGNET_PROGID}"
    StrCpy $R0 "0" ; the user chose another app in Default apps
  ${EndIf}
  ReadRegStr $R2 HKCR "magnet\shell\open\command" ""
  ${If} $R2 != ""
    ClearErrors
    ${WordFind} "$R2" "BDDM.exe" "E+1" $R3
    ${If} ${Errors}
      StrCpy $R0 "0" ; another app has magnet links
    ${EndIf}
  ${EndIf}
  ${If} $R0 == "1"
    WriteRegStr HKCU "Software\Classes\magnet" "" "URL:Magnet Protocol"
    WriteRegStr HKCU "Software\Classes\magnet" "URL Protocol" ""
    WriteRegStr HKCU "Software\Classes\magnet\DefaultIcon" "" '"$INSTDIR\BDDM.exe",0'
    WriteRegStr HKCU "Software\Classes\magnet\shell\open\command" "" '"$INSTDIR\BDDM.exe" -protocol -- "%1"'
  ${EndIf}
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
SectionEnd

Section "Desktop shortcut" SecDesktop
  CreateShortcut "$DESKTOP\BDDM.lnk" "$INSTDIR\BDDM.exe" "" "$INSTDIR\BDDM.ico"
SectionEnd

Section "Start BDDM with Windows (in the background)" SecAutostart
  WriteRegStr HKCU "${RUNKEY}" "BDDM" '"$INSTDIR\BDDM.exe" -nowindow'
SectionEnd

Var StartAfter

Function .onInit
  StrCpy $StartAfter "0"
  ${GetParameters} $0
  ClearErrors
  ${GetOptions} $0 "/run" $1
  IfErrors +2
    StrCpy $StartAfter "1"

  ; Silent upgrade of an existing install: leave the desktop shortcut
  ; and "Start with Windows" choices as the user already set them.
  IfSilent 0 done_init
  ReadRegStr $2 HKCU "Software\BDDM" "InstallDir"
  IfErrors done_init
    !insertmacro UnselectSection ${SecDesktop}
    !insertmacro UnselectSection ${SecAutostart}
  done_init:
FunctionEnd

Function .onInstSuccess
  ; Stamp Start menu / desktop shortcuts with BDDM's AppUserModelID so
  ; notifications and the taskbar show BDDM, not Windows PowerShell.
  ; Shortcuts were just (re)created, including on an update of an older install.
  !insertmacro ExecBDDMHelper "$INSTDIR\BDDM.exe" "-register" 8000
  ${If} $StartAfter == "1"
    Exec '"$INSTDIR\BDDM.exe"'
  ${EndIf}
FunctionEnd

Function ShowExtensionGuide
  ExecShell "open" "$INSTDIR\INSTALL.txt"
  ExecShell "open" "$INSTDIR\extension"
FunctionEnd

Section "Uninstall"
  !insertmacro StopBDDM "$INSTDIR\BDDM.exe"
  Delete "$INSTDIR\BDDM.exe"
  Delete "$INSTDIR\INSTALL.txt"
  Delete "$INSTDIR\BDDM.ico"
  Delete "$INSTDIR\BDDM.png"
  RMDir /r "$INSTDIR\extension"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  RMDir /r "$SMPROGRAMS\BDDM"
  Delete "$DESKTOP\BDDM.lnk"
  DeleteRegValue HKCU "${RUNKEY}" "BDDM"
  DeleteRegKey HKCU "${UNKEY}"
  ; Give magnet links back, but only when they still point to BDDM.
  ReadRegStr $R2 HKCU "Software\Classes\magnet\shell\open\command" ""
  ${If} $R2 != ""
    ClearErrors
    ${WordFind} "$R2" "BDDM.exe" "E+1" $R3
    ${IfNot} ${Errors}
      DeleteRegKey HKCU "Software\Classes\magnet"
    ${EndIf}
  ${EndIf}
  DeleteRegKey HKCU "Software\Classes\${MAGNET_PROGID}"
  DeleteRegValue HKCU "Software\RegisteredApplications" "BDDM"
  DeleteRegKey HKCU "Software\BDDM"
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
  DeleteRegKey HKCU "Software\Classes\AppUserModelId\${APP_USER_MODEL_ID}"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Notifications\Settings\${APP_USER_MODEL_ID}"
  ; Settings, history and the video tools are in %APPDATA%\BDDM.
  ; Downloaded files are never touched.
  IfSilent done
  MessageBox MB_YESNO|MB_ICONQUESTION|MB_DEFBUTTON2 "Also delete BDDM's settings, download history and video tools ($APPDATA\BDDM)?$\r$\n$\r$\nYour downloaded files are not deleted either way." IDNO done
  RMDir /r "$APPDATA\BDDM"
  done:
SectionEnd
