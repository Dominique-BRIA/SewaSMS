@echo off
chcp 65001 > nul
setlocal EnableDelayedExpansion
title Installer SewaChat
rem Installe la dernière version de SewaChat sur chaque téléphone branché en USB.

set "ADB="
for %%A in ("%ANDROID_HOME%\platform-tools\adb.exe" "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" "D:\Android\sdk\platform-tools\adb.exe" "%~dp0platform-tools\adb.exe") do if not defined ADB if exist "%%~A" set "ADB=%%~A"
if not defined ADB for /f "delims=" %%A in ('where adb 2^> nul') do if not defined ADB set "ADB=%%A"
if not defined ADB (
  echo L'outil adb est introuvable. Téléchargez-le ici, puis décompressez-le à côté de ce fichier :
  echo https://developer.android.com/tools/releases/platform-tools
  goto fin
)

echo Recherche des téléphones branchés...
"%ADB%" start-server > nul 2>&1
set /a essais=0
:chercher
set /a prets=0
set /a refus=0
for /f "skip=1 tokens=1,2" %%A in ('""%ADB%" devices"') do (
  if "%%B"=="device" set /a prets+=1
  if "%%B"=="unauthorized" set /a refus+=1
)
if %prets% gtr 0 if %refus%==0 goto telecharger
set /a essais+=1
if %essais%==1 (
  if %refus% gtr 0 (echo Sur le téléphone, acceptez « Autoriser le débogage USB ».) else (echo Aucun téléphone trouvé. Branchez-le et activez « Débogage USB ».)
)
if %essais% lss 60 (
  timeout /t 2 /nobreak > nul 2>&1 || ping -n 3 127.0.0.1 > nul
  goto chercher
)
if %prets%==0 (
  echo Aucun téléphone n'est prêt. Vérifiez le câble, puis relancez ce fichier.
  goto fin
)

:telecharger
set "APK=%TEMP%\SewaChat.apk"
echo Téléchargement de SewaChat...
curl -fsSL -o "%APK%" https://github.com/Dominique-BRIA/SewaSMS/releases/latest/download/SewaChat.apk
if errorlevel 1 (
  echo Le téléchargement a échoué. Vérifiez la connexion Internet, puis relancez ce fichier.
  goto fin
)

for /f "skip=1 tokens=1,2" %%A in ('""%ADB%" devices"') do if "%%B"=="device" (
  echo Installation sur le téléphone %%A...
  "%ADB%" -s %%A install -r -g "%APK%"
  if errorlevel 1 (
    echo L'installation a échoué. Le message ci-dessus en donne la raison.
    echo Sur un Xiaomi, activez aussi « Installer via USB » dans les options pour les développeurs.
  ) else (
    echo SewaChat est installé.
    "%ADB%" -s %%A shell am start -n com.dominiquebria.sewachat/sewachat.app.MainActivity > nul 2>&1
  )
)

:fin
echo.
if not defined SANS_PAUSE pause
