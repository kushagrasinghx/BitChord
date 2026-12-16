; electron-builder's NSIS hooks (it includes build/installer.nsh by default).
;
; This app succeeds the Compose desktop app (desktopApp, 1.7 to 1.8.x, removed
; in e4dd63d8), so installing it replaces that one, as an update would. The old
; app was an MSI with a fixed upgrade code (desktopApp/build.gradle.kts,
; upgradeUuid), so Windows Installer lists every installed version of it
; exactly; nothing else matches. Left in place it would stay in Apps and the
; Start menu next to this one.
;
; It's removed once the user has chosen to install, before this app's files and
; shortcuts are written. If Windows asks for permission to remove it and that's
; declined, the old app stays and this install carries on.

!define OLD_DESKTOP_UPGRADE_CODE "{8F3C1D24-6A2B-4F5E-9C17-2B8D54E0A913}"

!macro removeOldDesktopApp
  Push $0
  Push $1
  Push $2
  StrCpy $2 ""
  ${Do}
    ; Index 0 each time: the list shrinks as each version is removed.
    System::Call 'msi::MsiEnumRelatedProductsW(w "${OLD_DESKTOP_UPGRADE_CODE}", i 0, i 0, w .r0) i .r1'
    ; None left, or the same product again: its removal failed or was declined.
    ${If} $1 != 0
    ${OrIf} $0 == $2
      ${Break}
    ${EndIf}
    StrCpy $2 $0
    DetailPrint "Removing the previous BitChord desktop app ($0)"
    ${If} ${Silent}
      ExecWait '"$SYSDIR\msiexec.exe" /x $0 /qn /norestart'
    ${Else}
      ExecWait '"$SYSDIR\msiexec.exe" /x $0 /passive /norestart'
    ${EndIf}
  ${Loop}
  Pop $2
  Pop $1
  Pop $0
!macroend

; A section declared here comes before electron-builder's own "install" section, so it
; runs once the user has chosen to install and before any file is written. That
; order matters if this app is installed into the old app's folder
; (%LOCALAPPDATA%\BitChord): the old uninstall deletes that whole folder.
!ifndef BUILD_UNINSTALLER
  !include LogicLib.nsh
  Section "-removeOldDesktopApp"
    !insertmacro removeOldDesktopApp
  SectionEnd
!endif
