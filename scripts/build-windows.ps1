# Builds the Windows app into dist\: an installer, and the same app as a single exe that runs without
# installing (Windows 10/11 already have the WebView2 it uses).
#   powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1
# Needs Rust (rustup.rs, MSVC toolchain) and the Tauri CLI: cargo install tauri-cli --version "^2" --locked

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

Push-Location app
cargo tauri build
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { throw "The Windows build failed ($code)" }

$version = (Get-Content (Join-Path $root 'app\tauri.conf.json') -Raw | ConvertFrom-Json).version
$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null

$exe = @('target\release\Shellcraft.exe', 'target\release\shellcraft.exe') |
    ForEach-Object { Join-Path $root $_ } | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $exe) { throw 'No exe was produced.' }
Copy-Item $exe (Join-Path $dist "Shellcraft-$version-windows.exe") -Force

$setup = Get-ChildItem (Join-Path $root 'target\release\bundle\nsis') -Filter '*-setup.exe' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($setup) { Copy-Item $setup.FullName (Join-Path $dist "Shellcraft-$version-windows-setup.exe") -Force }

Write-Host ''
Write-Host "Windows app: $(Join-Path $dist "Shellcraft-$version-windows.exe")"
if ($setup) { Write-Host "Installer:   $(Join-Path $dist "Shellcraft-$version-windows-setup.exe")" }
