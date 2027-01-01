; ==========================================================================
; Espectral Client — Windows installer (NSIS 3, per-user).
;
; Drop-in compatible with the existing Espectral Client Windows installer:
;   - Installs into %LOCALAPPDATA%\Espectral Client (per-user, no UAC prompt)
;   - Uses the same Uninstall registry key, Start Menu / Desktop shortcuts,
;     AppUserModelId, and .mrpack + espectral:// associations
;   - Supports silent (/S), passive (/P), update (/UPDATE), relaunch (/R /ARGS),
;     and no-shortcut (/NS) flags for the in-app updater
;   - Uses /SOLID lzma compression by default, or zlib when -DFAST_COMPRESS
;
; Inputs (makensis -D):
;   VERSION       1.15.0                    (display version)
;   VI_VERSION    1.15.0.0                  (4-part numeric PE version)
;   SRC_EXE       .../espectral-client.exe  (staged static-CRT executable)
;   SRC_BRANDING  .../branding              (dir: *.jar + branding.json)
;   ICON          .../icon.ico
;   OUTFILE       .../EspectralClient_<ver>_x64-setup.exe
; Optional:
;   SRC_ASSETS    .../assets                (dir: backgrounds/, fonts/, images/)
;   HOMEPAGE      product URL
;   FAST_COMPRESS (defined) zlib instead of /SOLID lzma (dev builds only)
; ==========================================================================

Unicode true
ManifestDPIAware true

!ifdef FAST_COMPRESS
  SetCompressor zlib
!else
  SetCompressor /SOLID lzma
!endif

!include MUI2.nsh
!include LogicLib.nsh
!include FileFunc.nsh
!include x64.nsh
!include Win\COM.nsh
!include Win\Propkey.nsh
!include StrFunc.nsh
${StrStr}
${UnStrStr}

; ---- caller-provided ----
!ifndef VERSION
  !error "VERSION is required (-DVERSION=1.15.0)"
!endif
!ifndef VI_VERSION
  !define VI_VERSION "${VERSION}.0"
!endif
!ifndef SRC_EXE
  !error "SRC_EXE is required (-DSRC_EXE=.../espectral-client.exe)"
!endif
!ifndef SRC_BRANDING
  !error "SRC_BRANDING is required (-DSRC_BRANDING=.../branding)"
!endif
!ifndef ICON
  !error "ICON is required (-DICON=.../icon.ico)"
!endif
!ifndef OUTFILE
  !error "OUTFILE is required (-DOUTFILE=...setup.exe)"
!endif
!ifndef HOMEPAGE
  !define HOMEPAGE "https://espectral.uhce.top"
!endif

; ---- product identity ----
!define PRODUCTNAME      "Espectral Client"
!define MAINBINARYNAME   "espectral-client"
!define BUNDLEID         "es.spectral.launcher"
!define MANUFACTURER     "spectral"
!define COPYRIGHT        "© 2026 Espectral Client"

!define UNINSTKEY        "Software\Microsoft\Windows\CurrentVersion\Uninstall\${PRODUCTNAME}"
!define MANUKEY          "Software\${MANUFACTURER}"
!define MANUPRODUCTKEY   "${MANUKEY}\${PRODUCTNAME}"
!define TAURI_WEBVIEW_DIR "$LOCALAPPDATA\${BUNDLEID}"
!define PLACEHOLDER_DIR  "$LOCALAPPDATA\placeholder\${PRODUCTNAME}"

!define MAX_PATH         260
!define SLGP_RAWPATH     0x4

!define /ifndef SHCNE_ASSOCCHANGED 0x08000000
!define /ifndef SHCNF_FLUSH        0x00001000
!define MIME_ASSOC_EXT       "mrpack"
!define MIME_ASSOC_CLASS     "Espectral Modpack"
!define MIME_ASSOC_DESC      "Modrinth modpack (.mrpack)"
!define MIME_ASSOC_VERB_TEXT "Open with Espectral Client"

Name "${PRODUCTNAME}"
BrandingText "${COPYRIGHT}"
OutFile "${OUTFILE}"
RequestExecutionLevel user
InstallDir "${PLACEHOLDER_DIR}"

VIProductVersion "${VI_VERSION}"
VIAddVersionKey "ProductName" "${PRODUCTNAME}"
VIAddVersionKey "FileDescription" "${PRODUCTNAME} installer"
VIAddVersionKey "LegalCopyright" "${COPYRIGHT}"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "CompanyName" "${MANUFACTURER}"

!define MUI_ICON "${ICON}"
!define MUI_UNICON "${ICON}"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "${PRODUCTNAME}"
!define MUI_DIRECTORYPAGE_TEXT_TOP "$(instDirTitle)"

; ---- state ----
Var PassiveMode
Var UpdateMode
Var NoShortcutMode
Var PrevVersion
Var InstallChoice
Var CloseAttempts
Var Closed
Var LauncherRunning
Var KeepRadio
Var UninstallRadio

; ==========================================================================
; Pages
; ==========================================================================
!define MUI_PAGE_CUSTOMFUNCTION_PRE SkipIfPassive
!insertmacro MUI_PAGE_WELCOME

!define MUI_PAGE_CUSTOMFUNCTION_PRE SkipIfPassive
Page custom PageReinstall PageLeaveReinstall
!undef MUI_PAGE_CUSTOMFUNCTION_PRE

!define MUI_PAGE_CUSTOMFUNCTION_PRE SkipIfPassive
!insertmacro MUI_PAGE_DIRECTORY

!insertmacro MUI_PAGE_INSTFILES

!define MUI_FINISHPAGE_NOAUTOCLOSE
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "$(runApp)"
!define MUI_FINISHPAGE_RUN_FUNCTION RunMainBinary
!define MUI_FINISHPAGE_SHOWREADME
!define MUI_FINISHPAGE_SHOWREADME_TEXT "$(createDesktop)"
!define MUI_FINISHPAGE_SHOWREADME_FUNCTION CreateOrUpdateDesktopShortcut
!define MUI_PAGE_CUSTOMFUNCTION_PRE SkipIfPassive
!insertmacro MUI_PAGE_FINISH

!define MUI_UNCONFIRMPAGE_TEXT_TOP "$(uninstallConfirm)"
!define MUI_PAGE_CUSTOMFUNCTION_PRE un.SkipIfPassive
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Spanish"

; ---- Localized strings (English + Spanish) ----
LangString appRunning            ${LANG_ENGLISH} "Espectral Client is running. It must be closed to replace the launcher.$\n$\nClose it and try again?"
LangString appRunningKillFailed  ${LANG_ENGLISH} "Espectral Client could not be closed. Close it manually and run the installer again."
LangString appClosing            ${LANG_ENGLISH} "Closing the running launcher…"
LangString appClosingForce       ${LANG_ENGLISH} "The launcher did not close on its own; forcing it to stop…"
LangString alreadyInstalled      ${LANG_ENGLISH} "Already installed"
LangString alreadyInstalledBody  ${LANG_ENGLISH} "Espectral Client $R0 is already installed.$\n$\nChoose what to do and click Next."
LangString optInstallKeep        ${LANG_ENGLISH} "Install ${VERSION} (keeps your accounts, instances and settings)"
LangString optUninstallFirst     ${LANG_ENGLISH} "Uninstall the installed version first"
LangString uninstallFailed       ${LANG_ENGLISH} "The previous version could not be uninstalled. Nothing was changed."
LangString createDesktop         ${LANG_ENGLISH} "Create a desktop shortcut"
LangString runApp                ${LANG_ENGLISH} "Run Espectral Client"
LangString removingOldFiles      ${LANG_ENGLISH} "Removing files from the previous launcher…"
LangString instDirTitle          ${LANG_ENGLISH} "Choose where to install Espectral Client"
LangString uninstallConfirm      ${LANG_ENGLISH} "This removes Espectral Client ${VERSION} from this account.$\n$\nYour launcher data (accounts, instances, settings) is kept."
LangString uninstallWait         ${LANG_ENGLISH} "Uninstalling Espectral Client…"
LangString uninstallDone         ${LANG_ENGLISH} "Espectral Client was uninstalled."
LangString keepingUserData       ${LANG_ENGLISH} "Your data folder was left untouched."

LangString appRunning            ${LANG_SPANISH} "Espectral Client se está ejecutando. Hay que cerrarlo para reemplazar el lanzador.$\n$\n¿Cerrarlo e intentarlo de nuevo?"
LangString appRunningKillFailed  ${LANG_SPANISH} "No se ha podido cerrar Espectral Client. Ciérrelo manualmente y vuelva a ejecutar el instalador."
LangString appClosing            ${LANG_SPANISH} "Cerrando el lanzador en ejecución…"
LangString appClosingForce       ${LANG_SPANISH} "El lanzador no se cerró por sí solo; forzando su cierre…"
LangString alreadyInstalled      ${LANG_SPANISH} "Ya está instalado"
LangString alreadyInstalledBody  ${LANG_SPANISH} "Espectral Client $R0 ya está instalado.$\n$\nElija qué hacer y pulse Siguiente."
LangString optInstallKeep        ${LANG_SPANISH} "Instalar ${VERSION} (conserva cuentas, instancias y ajustes)"
LangString optUninstallFirst     ${LANG_SPANISH} "Desinstalar primero la versión instalada"
LangString uninstallFailed       ${LANG_SPANISH} "No se ha podido desinstalar la versión anterior. No se ha cambiado nada."
LangString createDesktop         ${LANG_SPANISH} "Crear acceso directo en el escritorio"
LangString runApp                ${LANG_SPANISH} "Ejecutar Espectral Client"
LangString removingOldFiles      ${LANG_SPANISH} "Eliminando archivos del lanzador anterior…"
LangString instDirTitle          ${LANG_SPANISH} "Elija dónde instalar Espectral Client"
LangString uninstallConfirm      ${LANG_SPANISH} "Esto elimina Espectral Client ${VERSION} de esta cuenta.$\n$\nSus datos del lanzador (cuentas, instancias, ajustes) se conservan."
LangString uninstallWait         ${LANG_SPANISH} "Desinstalando Espectral Client…"
LangString uninstallDone         ${LANG_SPANISH} "Espectral Client se ha desinstalado."
LangString keepingUserData       ${LANG_SPANISH} "La carpeta de datos no se ha tocado."

; ==========================================================================
; File & URI Associations (HKCU, no admin required)
; ==========================================================================
!macro MRPACK_ASSOCIATE
  ReadRegStr $R0 HKCU "Software\Classes\.${MIME_ASSOC_EXT}" ""
  StrCmp $R0 "${MIME_ASSOC_CLASS}" +2
    WriteRegStr HKCU "Software\Classes\.${MIME_ASSOC_EXT}" "${MIME_ASSOC_CLASS}_backup" "$R0"
  WriteRegStr HKCU "Software\Classes\.${MIME_ASSOC_EXT}" "" "${MIME_ASSOC_CLASS}"

  WriteRegStr HKCU "Software\Classes\${MIME_ASSOC_CLASS}" "" "${MIME_ASSOC_DESC}"
  WriteRegStr HKCU "Software\Classes\${MIME_ASSOC_CLASS}\DefaultIcon" "" "$\"$INSTDIR\${MAINBINARYNAME}.exe$\",0"
  WriteRegStr HKCU "Software\Classes\${MIME_ASSOC_CLASS}\shell" "" "open"
  WriteRegStr HKCU "Software\Classes\${MIME_ASSOC_CLASS}\shell\open" "" "${MIME_ASSOC_VERB_TEXT}"
  WriteRegStr HKCU "Software\Classes\${MIME_ASSOC_CLASS}\shell\open\command" "" "$\"$INSTDIR\${MAINBINARYNAME}.exe$\" $\"%1$\""

  System::Call 'shell32::SHChangeNotify(i ${SHCNE_ASSOCCHANGED}, i ${SHCNF_FLUSH}, p 0, p 0)'
!macroend

!macro MRPACK_UNASSOCIATE
  ReadRegStr $R0 HKCU "Software\Classes\.${MIME_ASSOC_EXT}" "${MIME_ASSOC_CLASS}_backup"
  StrCmp $R0 "" 0 +2
    DeleteRegValue HKCU "Software\Classes\.${MIME_ASSOC_EXT}" ""
  StrCmp $R0 "" +2
    WriteRegStr HKCU "Software\Classes\.${MIME_ASSOC_EXT}" "" "$R0"
  DeleteRegValue HKCU "Software\Classes\.${MIME_ASSOC_EXT}" "${MIME_ASSOC_CLASS}_backup"
  DeleteRegKey /ifempty HKCU "Software\Classes\.${MIME_ASSOC_EXT}"
  DeleteRegKey HKCU "Software\Classes\${MIME_ASSOC_CLASS}"
  System::Call 'shell32::SHChangeNotify(i ${SHCNE_ASSOCCHANGED}, i ${SHCNF_FLUSH}, p 0, p 0)'
!macroend

!macro ESPECTRAL_URI_ASSOCIATE
  WriteRegStr HKCU "Software\Classes\espectral" "" "URL:Espectral Client"
  WriteRegStr HKCU "Software\Classes\espectral" "URL Protocol" ""
  WriteRegStr HKCU "Software\Classes\espectral\DefaultIcon" "" "$\"$INSTDIR\${MAINBINARYNAME}.exe$\",0"
  WriteRegStr HKCU "Software\Classes\espectral\shell" "" "open"
  WriteRegStr HKCU "Software\Classes\espectral\shell\open\command" "" "$\"$INSTDIR\${MAINBINARYNAME}.exe$\" $\"%1$\""
!macroend

!macro ESPECTRAL_URI_UNASSOCIATE
  DeleteRegKey HKCU "Software\Classes\espectral"
!macroend

; ==========================================================================
; Helpers
; ==========================================================================
Function SkipIfPassive
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    Abort
  ${EndIf}
FunctionEnd

Function un.SkipIfPassive
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    Abort
  ${EndIf}
FunctionEnd

Function RestorePreviousInstallLocation
  ReadRegStr $4 HKCU "${MANUPRODUCTKEY}" ""
  StrCmp $4 "" +2 0
    StrCpy $INSTDIR $4
FunctionEnd

Function RunMainBinary
  Exec '"$INSTDIR\${MAINBINARYNAME}.exe"'
FunctionEnd

Function PageReinstall
  ReadRegStr $0 HKCU "${UNINSTKEY}" "DisplayVersion"
  ReadRegStr $1 HKCU "${UNINSTKEY}" "UninstallString"
  StrCpy $PrevVersion $0
  StrCmp "$0$1" "" reinstall_done
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    Abort
  ${EndIf}
  StrCpy $R0 $PrevVersion
  !insertmacro MUI_HEADER_TEXT "$(alreadyInstalled)" "$(alreadyInstalledBody)"
  nsDialogs::Create 1018
  Pop $0
  ${If} $0 == error
    Abort
  ${EndIf}
  ${NSD_CreateLabel} 0 0 100% 36u "$(alreadyInstalledBody)"
  Pop $0
  ${NSD_CreateRadioButton} 10u 44u -10u 12u "$(optInstallKeep)"
  Pop $KeepRadio
  ${NSD_CreateRadioButton} 10u 62u -10u 12u "$(optUninstallFirst)"
  Pop $UninstallRadio
  ${If} $InstallChoice = 2
    ${NSD_SetState} $UninstallRadio ${BST_CHECKED}
  ${Else}
    ${NSD_SetState} $KeepRadio ${BST_CHECKED}
  ${EndIf}
  nsDialogs::Show
reinstall_done:
  StrCmp $PrevVersion "" 0 +2
    Abort
FunctionEnd

Function PageLeaveReinstall
  StrCmp $PrevVersion "" reinstall_done
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    StrCpy $InstallChoice 1
    Return
  ${EndIf}
  ${NSD_GetState} $UninstallRadio $0
  ${If} $0 == ${BST_CHECKED}
    StrCpy $InstallChoice 2
  ${Else}
    StrCpy $InstallChoice 1
  ${EndIf}
  ${If} $InstallChoice = 2
    HideWindow
    ReadRegStr $0 HKCU "${UNINSTKEY}" "UninstallString"
    ReadRegStr $1 HKCU "${MANUPRODUCTKEY}" ""
    StrCmp $1 "" 0 +2
      StrCpy $1 $INSTDIR
    ExecWait '$0 /P _?=$1' $2
    BringToFront
    ${If} $2 <> 0
    ${AndIf} ${FileExists} "$INSTDIR\${MAINBINARYNAME}.exe"
      MessageBox MB_ICONEXCLAMATION "$(uninstallFailed)"
      Abort
    ${EndIf}
  ${EndIf}
reinstall_done:
FunctionEnd

; --- shortcut helpers ---
!macro SetLnkAppUserModelId shortcut
  !insertmacro ComHlpr_CreateInProcInstance ${CLSID_ShellLink} ${IID_IShellLink} r0 ""
  ${If} $0 P<> 0
    ${IUnknown::QueryInterface} $0 '("${IID_IPersistFile}",.r1)'
    ${If} $1 P<> 0
      ${IPersistFile::Load} $1 '("${shortcut}", ${STGM_READWRITE})'
      ${IUnknown::QueryInterface} $0 '("${IID_IPropertyStore}",.r2)'
      ${If} $2 P<> 0
        System::Call 'Oleaut32::SysAllocString(w "${BUNDLEID}") i.r3'
        System::Call '*${SYSSTRUCT_PROPERTYKEY}(${PKEY_AppUserModel_ID})p.r4'
        System::Call '*${SYSSTRUCT_PROPVARIANT}(${VT_BSTR},,&i4 $3)p.r5'
        ${IPropertyStore::SetValue} $2 '($4,$5)'
        System::Call 'Oleaut32::SysFreeString($3)'
        System::Free $4
        System::Free $5
        ${IPropertyStore::Commit} $2 ""
        ${IUnknown::Release} $2 ""
        ${IPersistFile::Save} $1 '("${shortcut}",1)'
      ${EndIf}
      ${IUnknown::Release} $1 ""
    ${EndIf}
    ${IUnknown::Release} $0 ""
  ${EndIf}
!macroend

!macro UnpinShortcut shortcut
  !insertmacro ComHlpr_CreateInProcInstance ${CLSID_StartMenuPin} ${IID_IStartMenuPinnedList} r0 ""
  ${If} $0 P<> 0
    System::Call 'SHELL32::SHCreateItemFromParsingName(w "${shortcut}", p0, g "${IID_IShellItem}", *p0r1)'
    ${If} $1 P<> 0
      ${IStartMenuPinnedList::RemoveFromList} $0 '(r1)'
      ${IUnknown::Release} $1 ""
    ${EndIf}
    ${IUnknown::Release} $0 ""
  ${EndIf}
!macroend

!macro IsShortcutTarget shortcut target
  StrCpy $9 0
  !insertmacro ComHlpr_CreateInProcInstance ${CLSID_ShellLink} ${IID_IShellLink} r0 ""
  ${If} $0 P<> 0
    ${IUnknown::QueryInterface} $0 '("${IID_IPersistFile}",.r1)'
    ${If} $1 P<> 0
      ${IPersistFile::Load} $1 '("${shortcut}", ${STGM_READ})'
      System::Alloc ${MAX_PATH}
      Pop $2
      ${IShellLink::GetPath} $0 '(.r2, ${MAX_PATH}, 0, ${SLGP_RAWPATH})'
      ${If} $2 == "${target}"
        StrCpy $9 1
      ${EndIf}
      System::Free $2
      ${IUnknown::Release} $1 ""
    ${EndIf}
    ${IUnknown::Release} $0 ""
  ${EndIf}
!macroend

; --- process handling ---
!macro ProbeLauncher prefix
  StrCpy $LauncherRunning 0
  nsExec::ExecToStack 'tasklist /FI "IMAGENAME eq ${MAINBINARYNAME}.exe" /NH'
  Pop $0
  Pop $1
  ${StrStr} $2 "$1" "${MAINBINARYNAME}.exe"
  ${If} $2 != ""
    StrCpy $LauncherRunning 1
  ${EndIf}
!macroend

!macro un.ProbeLauncher prefix
  StrCpy $LauncherRunning 0
  nsExec::ExecToStack 'tasklist /FI "IMAGENAME eq ${MAINBINARYNAME}.exe" /NH'
  Pop $0
  Pop $1
  ${UnStrStr} $2 "$1" "${MAINBINARYNAME}.exe"
  ${If} $2 != ""
    StrCpy $LauncherRunning 1
  ${EndIf}
!macroend

!macro CloseLauncherBody prefix probe
  StrCpy $Closed 0
  !insertmacro ${probe} ${prefix}
  ${If} $LauncherRunning = 0
    StrCpy $Closed 1
    Return
  ${EndIf}
  IfSilent ${prefix}_kill 0
  ${If} $PassiveMode != 1
    MessageBox MB_OKCANCEL|MB_ICONQUESTION "$(appRunning)" IDOK ${prefix}_kill
    Return
  ${EndIf}
${prefix}_kill:
  DetailPrint "$(appClosing)"
  StrCpy $CloseAttempts 0
${prefix}_wait:
  nsExec::ExecToStack 'taskkill /IM ${MAINBINARYNAME}.exe'
  Pop $0
  Pop $1
  Sleep 500
  !insertmacro ${probe} ${prefix}
  ${If} $LauncherRunning = 0
    StrCpy $Closed 1
    Return
  ${EndIf}
  IntOp $CloseAttempts $CloseAttempts + 1
  IntCmp $CloseAttempts 20 ${prefix}_force ${prefix}_wait ${prefix}_force
${prefix}_force:
  DetailPrint "$(appClosingForce)"
  nsExec::ExecToStack 'taskkill /F /IM ${MAINBINARYNAME}.exe'
  Pop $0
  Pop $1
  Sleep 1000
  !insertmacro ${probe} ${prefix}
  ${If} $LauncherRunning = 0
    StrCpy $Closed 1
  ${EndIf}
!macroend

Function CloseRunningLauncher
  !insertmacro CloseLauncherBody launcher ProbeLauncher
FunctionEnd

Function un.CloseRunningLauncher
  !insertmacro CloseLauncherBody unlauncher un.ProbeLauncher
FunctionEnd

; ==========================================================================
; .onInit
; ==========================================================================
Function .onInit
  ${GetOptions} $CMDLINE "/P" $R0
  ${IfNot} ${Errors}
    StrCpy $PassiveMode 1
  ${EndIf}
  ${GetOptions} $CMDLINE "/NS" $R0
  ${IfNot} ${Errors}
    StrCpy $NoShortcutMode 1
  ${EndIf}
  ${GetOptions} $CMDLINE "/UPDATE" $R0
  ${IfNot} ${Errors}
    StrCpy $UpdateMode 1
  ${EndIf}
  StrCpy $InstallChoice 1
  StrCpy $PrevVersion ""

  SetShellVarContext current
  ${If} ${RunningX64}
    SetRegView 64
  ${EndIf}

  StrCmp $INSTDIR "${PLACEHOLDER_DIR}" 0 oninit_done
  StrCpy $INSTDIR "$LOCALAPPDATA\${PRODUCTNAME}"
  Call RestorePreviousInstallLocation
oninit_done:
FunctionEnd

Function un.onInit
  SetShellVarContext current
  ${If} ${RunningX64}
    SetRegView 64
  ${EndIf}
  ${GetOptions} $CMDLINE "/P" $R0
  ${IfNot} ${Errors}
    StrCpy $PassiveMode 1
  ${EndIf}
  !insertmacro MUI_UNGETLANGUAGE
FunctionEnd

; ==========================================================================
; Install
; ==========================================================================
Section "Install"
  Call CloseRunningLauncher
  ${If} $Closed = 0
    MessageBox MB_ICONSTOP "$(appRunningKillFailed)"
    SetErrorLevel 1
    Quit
  ${EndIf}

  SetOutPath $INSTDIR

  ; ---- main binary (static CRT /MT — 0 extra runtime DLLs) ----
  File "${SRC_EXE}"

  ; Remove any leftover dynamic VC runtime DLLs from older preview installs
  Delete /REBOOTOK "$INSTDIR\vcruntime140.dll"
  Delete /REBOOTOK "$INSTDIR\vcruntime140_1.dll"

  ; ---- branding (assets/branding: mod jars + branding.json) ----
  RMDir /r "$INSTDIR\branding"
  CreateDirectory "$INSTDIR\branding"
  SetOutPath "$INSTDIR\branding"
  File /r "${SRC_BRANDING}\*"

  ; ---- UI assets (blood/assets: fonts, backgrounds, images) ----
!ifdef SRC_ASSETS
  RMDir /r "$INSTDIR\assets"
  CreateDirectory "$INSTDIR\assets"
  SetOutPath "$INSTDIR\assets"
  File /r "${SRC_ASSETS}\*"
!endif

  SetOutPath $INSTDIR

  ; ---- clean legacy Tauri 1.6.x files if upgrading in place ----
  DetailPrint "$(removingOldFiles)"
  RMDir /r /REBOOTOK "$INSTDIR\node-bin"
  RMDir /r /REBOOTOK "$INSTDIR\engine"
  RMDir /r /REBOOTOK "$INSTDIR\node_modules"
  Delete /REBOOTOK "$INSTDIR\package.json"
  Delete /REBOOTOK "$INSTDIR\WebView2Loader.dll"
  RMDir /r /REBOOTOK "${TAURI_WEBVIEW_DIR}"

  ; ---- uninstaller & registry ----
  WriteUninstaller "$INSTDIR\uninstall.exe"
  WriteRegStr HKCU "${MANUPRODUCTKEY}" "" $INSTDIR

  WriteRegStr HKCU "${UNINSTKEY}" "DisplayName" "${PRODUCTNAME}"
  WriteRegStr HKCU "${UNINSTKEY}" "DisplayIcon" '"$INSTDIR\${MAINBINARYNAME}.exe"'
  WriteRegStr HKCU "${UNINSTKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTKEY}" "Publisher" "${MANUFACTURER}"
  WriteRegStr HKCU "${UNINSTKEY}" "InstallLocation" '"$INSTDIR"'
  WriteRegStr HKCU "${UNINSTKEY}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINSTKEY}" "MainBinaryName" "${MAINBINARYNAME}.exe"
  WriteRegDWORD HKCU "${UNINSTKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTKEY}" "NoRepair" 1
  WriteRegStr HKCU "${UNINSTKEY}" "URLInfoAbout" "${HOMEPAGE}"
  WriteRegStr HKCU "${UNINSTKEY}" "HelpLink" "${HOMEPAGE}"

  ${GetSize} "$INSTDIR" "/S=0K /G=1" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKCU "${UNINSTKEY}" "EstimatedSize" "$0"

  !insertmacro MRPACK_ASSOCIATE
  !insertmacro ESPECTRAL_URI_ASSOCIATE

  Call CreateOrUpdateStartMenuShortcut
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    Call CreateOrUpdateDesktopShortcut
  ${EndIf}

  ${If} $PassiveMode = 1
    SetAutoClose true
  ${EndIf}
SectionEnd

Function CreateOrUpdateStartMenuShortcut
  ${If} $NoShortcutMode = 1
    Return
  ${EndIf}
  StrCpy $R0 "$SMPROGRAMS\${PRODUCTNAME}.lnk"
  ${If} $UpdateMode = 1
    !insertmacro IsShortcutTarget "$R0" "$INSTDIR\${MAINBINARYNAME}.exe"
    ${If} $9 = 1
      Return
    ${EndIf}
    ${IfNot} ${FileExists} "$R0"
      Return
    ${EndIf}
  ${EndIf}
  Delete "$R0"
  CreateShortcut "$R0" "$INSTDIR\${MAINBINARYNAME}.exe" "" "$INSTDIR\${MAINBINARYNAME}.exe" 0 SW_SHOWNORMAL "" "${PRODUCTNAME}"
  !insertmacro SetLnkAppUserModelId "$R0"
FunctionEnd

Function CreateOrUpdateDesktopShortcut
  ${If} $UpdateMode = 1
  ${OrIf} $NoShortcutMode = 1
    Return
  ${EndIf}
  StrCpy $R0 "$DESKTOP\${PRODUCTNAME}.lnk"
  Delete "$R0"
  CreateShortcut "$R0" "$INSTDIR\${MAINBINARYNAME}.exe" "" "$INSTDIR\${MAINBINARYNAME}.exe" 0 SW_SHOWNORMAL "" "${PRODUCTNAME}"
  !insertmacro SetLnkAppUserModelId "$R0"
FunctionEnd

Function .onInstSuccess
  ${If} $PassiveMode = 1
  ${OrIf} ${Silent}
    ${GetOptions} $CMDLINE "/R" $R0
    ${IfNot} ${Errors}
      StrCpy $R1 ""
      ${GetOptions} $CMDLINE "/ARGS" $R1
      ${If} ${Errors}
        StrCpy $R1 ""
      ${EndIf}
      ${If} $R1 == ""
        Exec '"$INSTDIR\${MAINBINARYNAME}.exe"'
      ${Else}
        Exec '"$INSTDIR\${MAINBINARYNAME}.exe" $R1'
      ${EndIf}
    ${EndIf}
  ${EndIf}
FunctionEnd

; ==========================================================================
; Uninstall
; ==========================================================================
Section "Uninstall"
  DetailPrint "$(uninstallWait)"
  Call un.CloseRunningLauncher
  ${If} $Closed = 0
    MessageBox MB_ICONSTOP "$(appRunningKillFailed)"
    SetErrorLevel 1
    Quit
  ${EndIf}

  !insertmacro IsShortcutTarget "$SMPROGRAMS\${PRODUCTNAME}.lnk" "$INSTDIR\${MAINBINARYNAME}.exe"
  ${If} $9 = 1
    !insertmacro UnpinShortcut "$SMPROGRAMS\${PRODUCTNAME}.lnk"
    Delete "$SMPROGRAMS\${PRODUCTNAME}.lnk"
  ${EndIf}
  !insertmacro IsShortcutTarget "$DESKTOP\${PRODUCTNAME}.lnk" "$INSTDIR\${MAINBINARYNAME}.exe"
  ${If} $9 = 1
    !insertmacro UnpinShortcut "$DESKTOP\${PRODUCTNAME}.lnk"
    Delete "$DESKTOP\${PRODUCTNAME}.lnk"
  ${EndIf}

  !insertmacro MRPACK_UNASSOCIATE
  !insertmacro ESPECTRAL_URI_UNASSOCIATE

  RMDir /r "$INSTDIR\branding"
  RMDir /r "$INSTDIR\assets"
  Delete "$INSTDIR\${MAINBINARYNAME}.exe"
  Delete "$INSTDIR\vcruntime140.dll"
  Delete "$INSTDIR\vcruntime140_1.dll"
  Delete "$INSTDIR\uninstall.exe"
  RMDir /r /REBOOTOK "$INSTDIR\node-bin"
  RMDir /r /REBOOTOK "$INSTDIR\engine"
  RMDir /r /REBOOTOK "$INSTDIR\node_modules"
  Delete /REBOOTOK "$INSTDIR\package.json"
  Delete /REBOOTOK "$INSTDIR\WebView2Loader.dll"
  RMDir /r /REBOOTOK "${TAURI_WEBVIEW_DIR}"
  RMDir "$INSTDIR"

  DeleteRegKey HKCU "${UNINSTKEY}"
  DeleteRegKey HKCU "${MANUPRODUCTKEY}"
  DeleteRegKey /ifempty HKCU "${MANUKEY}"

  DetailPrint "$(keepingUserData)"
  ${If} $PassiveMode = 1
    SetAutoClose true
  ${EndIf}
SectionEnd
