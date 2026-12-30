# Builds the Android app (an .apk to install on a phone) into dist\.
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1              # phones and tablets (64- and 32-bit ARM)
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1 -Emulator    # + x86_64, for the emulator
# Needs a JDK 17 or later and the Android SDK (the same setup Plexora uses). No Rust: the Android app is
# the Kotlin project in android\. Its version number is in android\app\build.gradle.kts.
#
# The first run makes a signing key in signing\. Keep that folder safe (and private): Android only
# installs an update over the app when it's signed with the same key.

param([switch]$Emulator)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not $env:JAVA_HOME) {
    $java = Get-Command java -ErrorAction SilentlyContinue
    if ($java) { $env:JAVA_HOME = Split-Path (Split-Path $java.Source) }
}
if (-not ($env:JAVA_HOME -and (Test-Path $env:ANDROID_HOME))) {
    throw 'The Android toolchain is missing (JDK 17 and Android SDK).'
}

# Release signing key, made once.
$signing = Join-Path $root 'signing'
$props = Join-Path $signing 'keystore.properties'
if (-not (Test-Path $props)) {
    New-Item -ItemType Directory -Force $signing | Out-Null
    $chars = [char[]]'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pw = -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
    & (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -genkeypair -keystore (Join-Path $signing 'shellcraft-release.jks') `
        -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 10000 -alias shellcraft `
        -storepass $pw -keypass $pw -dname 'CN=Shellcraft'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
    Set-Content -Path $props -Encoding ascii -Value @(
        'storeFile=shellcraft-release.jks'
        'keyAlias=shellcraft'
        "password=$pw"
    )
    Write-Host "Made a signing key in $signing. Back it up: updates must be signed with it."
}

# arm64 for current phones; armv7 for 32-bit devices (older or budget phones, tablets).
$android = Join-Path $root 'android'
$tasks = @(':app:assembleRelease')
if ($Emulator) { $tasks += '-Pemulator' }
Push-Location $android
& (Join-Path $android 'gradlew.bat') @tasks
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { throw "The Android build failed ($code)" }

$built = Join-Path $android 'app\build\outputs\apk\release'
$version = (Get-Content (Join-Path $built 'output-metadata.json') -Raw | ConvertFrom-Json).elements[0].versionName
$apk = Join-Path $built 'app-release.apk' # signed ("app-release-unsigned.apk" isn't, and won't install)
if (-not (Test-Path $apk)) { throw 'No signed APK was produced.' }
New-Item -ItemType Directory -Force (Join-Path $root 'dist') | Out-Null
$out = Join-Path $root "dist\Shellcraft-$version-android.apk"
Copy-Item $apk $out -Force
Write-Host ''
Write-Host "Android app: $out"
