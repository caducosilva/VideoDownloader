# Run from a clean checkout on the Windows machine holding the original signing key.
[CmdletBinding()]
param([switch]$Publicar, [switch]$Instalar)
$ErrorActionPreference = 'Stop'
$repo = 'caducosilva/VideoDownloader'
$version = '1.19.0'
$expected = 'e6d02120bd2265a75dcd519137825565718e244da53790e0beadaf020fe1a4c9'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    $commit = git rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or (git status --porcelain)) { throw 'Use um clone limpo do repositorio.' }
    $sdk = $env:ANDROID_HOME
    if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $env:ANDROID_HOME = $sdk
    $tools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory |
        Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } |
        Sort-Object Name -Descending | Select-Object -First 1
    if (!$tools) { throw 'Instale Android SDK Build-Tools.' }
    $signer = Join-Path $tools.FullName 'apksigner.bat'
    $aapt = Join-Path $tools.FullName 'aapt.exe'
    & .\gradlew.bat --no-configuration-cache -PnoSplits :app:testDebugUnitTest :app:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Falha nos testes ou na compilacao.' }
    $apks = @(Get-ChildItem 'app\build\outputs\apk\release\*.apk')
    if ($apks.Count -ne 1) { throw 'Esperava um APK arm64-v8a. Use um clone limpo.' }
    $apk = $apks[0].FullName
    $cert = & $signer verify --print-certs $apk
    if ($LASTEXITCODE -ne 0 -or !($cert -match "certificate SHA-256 digest: $expected$")) {
        throw 'Assinatura diferente do APK 1.18.2. Confira o debug.keystore original. Nada foi publicado.'
    }
    $info = & $aapt dump badging $apk
    if ($LASTEXITCODE -ne 0 -or !($info -match "^package: name='com\.abobi\.video\.downloader' versionCode='20190002' versionName='1\.19\.0'")) {
        throw 'Pacote ou versao inesperados.'
    }
    $output = Join-Path $apks[0].DirectoryName "..\VideoDownloader-$version-arm64-v8a-release.apk"
    Copy-Item $apk $output -Force
    Get-FileHash $output
    if ($Instalar) {
        & (Join-Path $sdk 'platform-tools\adb.exe') install -r $output
        if ($LASTEXITCODE -ne 0) { throw 'Falha na instalacao. Confira o dispositivo USB.' }
    }
    if ($Publicar) {
        $main = gh api "repos/$repo/commits/main" --jq '.sha'
        if ($LASTEXITCODE -ne 0 -or $main -ne $commit) { throw 'O clone precisa estar no commit atual de main.' }
        gh release create "v$version" $output --repo $repo --target $commit --title $version --latest --notes-file scripts/versao-1.19.0.md
        if ($LASTEXITCODE -ne 0) { throw 'Nao foi possivel publicar no GitHub.' }
    }
} finally {
    Pop-Location
}
