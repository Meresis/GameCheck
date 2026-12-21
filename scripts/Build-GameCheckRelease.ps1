# Construit, signe (v2+v3) et contrôle la livraison locale GameCheck. Aucune opération Git ni publication.
[CmdletBinding()]
param([switch]$VerifyOnly)

$ErrorActionPreference = 'Stop'
$ExpectedSignerSha1 = '88cd7d0710f111d8fca4086a783f91617942fc90'

Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    $yaml = Get-Content -LiteralPath 'android-light/app/lightbuild.yaml' -Raw -Encoding UTF8
    $version = [regex]::Match($yaml, '(?m)^\s*versionName:\s*"(\d+\.\d+)"').Groups[1].Value
    $code = [regex]::Match($yaml, '(?m)^\s*versionCode:\s*(\d+)').Groups[1].Value
    if (!$version -or !$code) { throw 'Version Android introuvable dans android-light/app/lightbuild.yaml.' }

    # 1. Vérifier la cohérence stricte des numéros de version dans tout le dépôt
    $models = Get-Content -LiteralPath 'android-light/app-core/src/main/kotlin/com/gamecheck/app/model/GameModels.kt' -Raw -Encoding UTF8
    $mVer = [regex]::Match($models, 'const val APP_VERSION = "(\d+\.\d+)"').Groups[1].Value
    $mCode = [regex]::Match($models, 'const val APP_VERSION_CODE = (\d+)').Groups[1].Value
    if ($mVer -ne $version -or $mCode -ne $code) {
        throw "Incohérence GameModels.kt ($mVer/$mCode) vs lightbuild.yaml ($version/$code)."
    }

    $indexHtml = Get-Content -LiteralPath 'Index.html' -Raw -Encoding UTF8
    $hVer = [regex]::Match($indexHtml, "const APP_VERSION = '(\d+\.\d+)'").Groups[1].Value
    if ($hVer -ne $version) { throw "Incohérence Index.html ($hVer) vs lightbuild.yaml ($version)." }

    $codeGs = Get-Content -LiteralPath 'Code.gs' -Raw -Encoding UTF8
    $gVer = [regex]::Match($codeGs, "const APP_VERSION = '(\d+\.\d+)'").Groups[1].Value
    if ($gVer -ne $version) { throw "Incohérence Code.gs ($gVer) vs lightbuild.yaml ($version)." }

    # 2. Localiser Android SDK Build Tools & Keystore fixe
    $sdk = $env:ANDROID_HOME
    if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
    $tools = Get-ChildItem -LiteralPath "$sdk/build-tools" -Directory |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
    if (!$tools) { throw 'Android SDK Build Tools introuvables.' }

    $ksPropsPath = 'android-light/keystore/keystore.properties'
    if (!(Test-Path -LiteralPath $ksPropsPath)) {
        throw "Keystore de release absent ($ksPropsPath). Ne jamais substituer un APK debug."
    }
    $ksProps = @{}
    foreach ($line in (Get-Content -LiteralPath $ksPropsPath)) {
        if ($line -match '^\s*([^#=]+?)\s*=\s*(.+?)\s*$') {
            $ksProps[$Matches[1]] = $Matches[2]
        }
    }
    $storeFile = $ksProps['storeFile']
    if (!$storeFile -or !(Test-Path -LiteralPath $storeFile)) {
        throw "Fichier keystore introuvable : $storeFile"
    }

    $distDir = 'dist'
    if (!(Test-Path -LiteralPath $distDir)) { New-Item -ItemType Directory -Path $distDir -Force | Out-Null }
    $apk = "$distDir/GameCheck-v$version.apk"

    if (!$VerifyOnly) {
        # 3. Synchroniser Tailwind statique, assets Android et gas-dist/Index.html
        & powershell -ExecutionPolicy Bypass -File 'scripts/sync_assets.ps1'
        if ($LASTEXITCODE -ne 0) { throw "Échec sync_assets.ps1 ($LASTEXITCODE)" }

        # 4. Compiler le vrai APK release via Lightbuild
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue 'android-light/app-core/build', 'android-light/app/build'
        if (!$env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = 'C:\Users\romai\.gradle_gc' }
        if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Users\romai\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2' }
        $lbExe = Join-Path $sdk 'build\lightbuild\0.0.30\cli\lightbuild.exe'
        if (!(Test-Path -LiteralPath $lbExe)) { throw "Lightbuild CLI introuvable : $lbExe" }

        & $lbExe --plain build app:app-release.apk --project="$((Resolve-Path 'android-light').Path)"
        if ($LASTEXITCODE -ne 0) { throw "Échec compilation release Lightbuild ($LASTEXITCODE)" }

        $unsignedApk = @(
            'android-light/app/build/app-release.apk',
            'android-light/app/build/outputs/apk/release/app-release-unsigned.apk',
            'android-light/app/build/outputs/apk/release/app-release.apk'
        ) | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
        if (!$unsignedApk) { throw 'APK release introuvable après compilation.' }

        # 5. Aligner et signer avec la clé de release permanente (v2 + v3)
        $alignedApk = "$distDir/GameCheck-v$version-aligned.apk"
        & "$($tools.FullName)/zipalign.exe" -f -p 4 $unsignedApk $alignedApk
        if ($LASTEXITCODE -ne 0) { throw "Échec zipalign ($LASTEXITCODE)" }

        & "$($tools.FullName)/apksigner.bat" sign `
            --ks $storeFile `
            --ks-key-alias $ksProps['keyAlias'] `
            --ks-pass ("pass:" + $ksProps['storePassword']) `
            --key-pass ("pass:" + $ksProps['keyPassword']) `
            --v1-signing-enabled true `
            --v2-signing-enabled true `
            --v3-signing-enabled true `
            --out $apk `
            $alignedApk
        if ($LASTEXITCODE -ne 0) { throw "Échec apksigner ($LASTEXITCODE)" }
        Remove-Item -Force -ErrorAction SilentlyContinue $alignedApk
    }

    if (!(Test-Path -LiteralPath $apk)) { throw "APK final introuvable : $apk" }

    # 6. Contrôles qualité obligatoires (identiques à Litera)
    $badging = & "$($tools.FullName)/aapt.exe" dump badging $apk
    if ($LASTEXITCODE -ne 0 -or
        !$badging[0].StartsWith("package: name='com.gamecheck.app' versionCode='$code' versionName='$version'") -or
        ($badging -match '^application-debuggable')) {
        throw 'Paquet, version ou mode release incorrect (application-debuggable interdit).'
    }

    # Vérifier qu'aucune permission REQUEST_INSTALL_PACKAGES n'est présente dans l'APK release
    $usesPerms = & "$($tools.FullName)/aapt.exe" dump permissions $apk
    if ($LASTEXITCODE -ne 0 -or ($usesPerms -match 'android\.permission\.REQUEST_INSTALL_PACKAGES')) {
        throw 'Permission interdite détectée dans le manifeste release : REQUEST_INSTALL_PACKAGES.'
    }

    # Vérifier la signature officielle v2 + v3 et le SHA-1 constant
    $signatures = & "$($tools.FullName)/apksigner.bat" verify --verbose --print-certs $apk
    if ($LASTEXITCODE -ne 0 -or
        !($signatures -match '^Verified using v2 scheme .*: true$') -or
        !($signatures -match '^Verified using v3 scheme .*: true$') -or
        !($signatures -match "^Signer #1 certificate SHA-1 digest: $ExpectedSignerSha1$")) {
        throw "Vérification de la signature officielle v2/v3 ou SHA-1 ($ExpectedSignerSha1) impossible."
    }

    $digest = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    [pscustomobject]@{
        Version     = $version
        VersionCode = $code
        Apk         = $apk
        SizeBytes   = (Get-Item -LiteralPath $apk).Length
        SHA256      = $digest
    }
} finally {
    Pop-Location
}
