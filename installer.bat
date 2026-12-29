<# : Installe SewaChat par USB. Double-cliquez sur ce fichier.
@echo off
title SewaChat
set "FICHIER=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "Invoke-Expression ([IO.File]::ReadAllText($env:FICHIER, [Text.Encoding]::UTF8))"
echo.
if not defined SANS_PAUSE pause
exit /b
#>
# Installe la dernière version de SewaChat sur chaque téléphone branché.
$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Get-Telephones($adb, $etat) {
    & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\t$etat" } | ForEach-Object { ($_ -split "\t")[0] }
}

function Install-SewaChat {
    $dossier = Split-Path $env:FICHIER
    $adb = @("$env:ANDROID_HOME\platform-tools\adb.exe", "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe", 'D:\Android\sdk\platform-tools\adb.exe', "$dossier\platform-tools\adb.exe") |
        Where-Object { Test-Path -LiteralPath $_ -ErrorAction SilentlyContinue } | Select-Object -First 1
    if ($env:ADB) { $adb = $env:ADB }
    if (-not $adb) { $adb = (Get-Command adb -ErrorAction SilentlyContinue).Source }
    if (-not $adb) {
        "L'outil adb est introuvable. Téléchargez-le, puis décompressez-le à côté de ce fichier :"
        'https://developer.android.com/tools/releases/platform-tools'
        return
    }

    'Recherche des téléphones branchés'
    $dit = ''
    $fin = (Get-Date).AddMinutes(3)
    while ($true) {
        $prets = @(Get-Telephones $adb 'device')
        $refus = @(Get-Telephones $adb 'unauthorized')
        if ($prets.Count -and -not $refus.Count -or (Get-Date) -gt $fin) { break }
        $conseil = if ($refus.Count) { 'Sur le téléphone, acceptez « Autoriser le débogage USB ».' } else { 'Aucun téléphone trouvé. Branchez-le et activez « Débogage USB ».' }
        if ($conseil -ne $dit) { $conseil; $dit = $conseil }
        Start-Sleep 2
    }
    if (-not $prets.Count) { "Aucun téléphone n'est prêt. Vérifiez le câble, puis relancez ce fichier."; return }

    'Téléchargement de SewaChat'
    $apk = Join-Path $env:TEMP 'SewaChat.apk'
    try { Invoke-WebRequest 'https://github.com/Dominique-BRIA/SewaSMS/releases/latest/download/SewaChat.apk' -OutFile $apk -UseBasicParsing }
    catch { 'Le téléchargement a échoué. Vérifiez la connexion Internet, puis relancez ce fichier.'; return }

    foreach ($t in $prets) {
        "Installation sur le téléphone $t"
        & $adb -s $t install -r -g $apk
        if ($LASTEXITCODE) {
            "L'installation a échoué. Le message ci-dessus en donne la raison."
            'Sur un Xiaomi, activez aussi « Installer via USB » dans les options pour les développeurs.'
        } else {
            'SewaChat est installé.'
            & $adb -s $t shell am start -n com.dominiquebria.sewachat/sewachat.app.MainActivity | Out-Null
        }
    }
}
Install-SewaChat
