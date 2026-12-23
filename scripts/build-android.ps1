# Builds the Android app (an .apk to install on a phone) into dist\.
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1              # phones and tablets (64- and 32-bit ARM)
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1 -Emulator    # + x86_64, for the emulator
# Needs a JDK 17, the Android SDK + NDK and the Rust Android targets (the same setup Plexora uses).
#
# The first run makes a signing key in signing\. Keep that folder safe (and private): Android only
# installs an update over the app when it's signed with the same key.

param([switch]$Emulator)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not $env:NDK_HOME) {
    $ndk = Get-ChildItem (Join-Path $env:ANDROID_HOME 'ndk') -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
    if ($ndk) { $env:NDK_HOME = $ndk.FullName }
}
if (-not $env:JAVA_HOME) {
    $java = Get-Command java -ErrorAction SilentlyContinue
    if ($java) { $env:JAVA_HOME = Split-Path (Split-Path $java.Source) }
}
if (-not ($env:JAVA_HOME -and (Test-Path $env:ANDROID_HOME) -and $env:NDK_HOME)) {
    throw 'The Android toolchain is missing (JDK 17, Android SDK and NDK).'
}

# The Android project (app\gen\android), made once, then our own files copied over it.
$gen = Join-Path $root 'app\gen\android'
if (-not (Test-Path $gen)) {
    Push-Location app
    cargo tauri android init --ci
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { throw "Making the Android project failed ($code)" }
}
$main = Join-Path $gen 'app\src\main'
Copy-Item (Join-Path $root 'android-src\MainActivity.kt') (Join-Path $main 'java\com\shellcraft\studio\MainActivity.kt') -Force
Copy-Item (Join-Path $root 'android-src\build.gradle.kts') (Join-Path $gen 'app\build.gradle.kts') -Force
# The app icon (made by `cargo tauri icon app\app-icon.svg` into app\icons\android).
Copy-Item (Join-Path $root 'app\icons\android\*') (Join-Path $main 'res') -Recurse -Force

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
$targets = @('--target', 'aarch64', '--target', 'armv7')
if ($Emulator) { $targets += @('--target', 'x86_64') }
Push-Location app
cargo tauri android build --apk @targets
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { throw "The Android build failed ($code)" }

$version = (Get-Content (Join-Path $root 'app\tauri.conf.json') -Raw | ConvertFrom-Json).version
$apk = Get-ChildItem (Join-Path $gen 'app\build\outputs\apk') -Recurse -Filter '*-release.apk' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $apk) { throw 'No APK was produced.' }
New-Item -ItemType Directory -Force (Join-Path $root 'dist') | Out-Null
$out = Join-Path $root "dist\Shellcraft-$version-android.apk"
Copy-Item $apk.FullName $out -Force
Write-Host ''
Write-Host "Android app: $out"
