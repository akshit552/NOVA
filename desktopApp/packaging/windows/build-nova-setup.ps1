param(
    [string]$AppImageDir = '',
    [string]$Version = '1.10.4',
    [string]$OutDir = ''
)

$ErrorActionPreference = 'Stop'
$winDir = $PSScriptRoot
$projectDir = (Resolve-Path "$winDir\..\..").Path
$repoRoot = (Resolve-Path "$projectDir\..").Path

if ([string]::IsNullOrWhiteSpace($AppImageDir)) {
    $AppImageDir = Join-Path $projectDir 'build\compose\binaries\main\app\Nova'
}
if (-not (Test-Path -LiteralPath (Join-Path $AppImageDir 'Nova.exe') -PathType Leaf)) {
    throw "No Nova app image found at $AppImageDir"
}
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $projectDir 'build\installer'
}

$stageDir = Join-Path $OutDir 'stage'
$image = Join-Path $stageDir 'Nova'
New-Item -ItemType Directory -Force $OutDir | Out-Null
if (Test-Path -LiteralPath $stageDir) { Remove-Item -LiteralPath $stageDir -Recurse -Force }
New-Item -ItemType Directory -Force $stageDir | Out-Null
Copy-Item -LiteralPath $AppImageDir -Destination $image -Recurse

$runtime = '21.0.12.1'
$releaseFile = Join-Path $image 'runtime\release'
if (Test-Path -LiteralPath $releaseFile -PathType Leaf) {
    $m = Select-String -Path $releaseFile -Pattern '^JAVA_VERSION="([^"]+)"'
    if ($m -and $m.Matches.Count -gt 0) { $runtime = $m.Matches[0].Groups[1].Value }
}

$audioEngine = '7.1.1'
$ffmpegJar = Get-ChildItem -Path (Join-Path $image 'app') -Filter '*ffmpeg-*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($ffmpegJar -and $ffmpegJar.Name -match 'ffmpeg-(\d+\.\d+\.\d+)') {
    $audioEngine = $Matches[1]
}

$asmVer = ($Version -replace '[^0-9.]', '')
if (-not ($asmVer -match '^\d+\.\d+\.\d+(\.\d+)?$')) { $asmVer = '1.10.4.0' }
elseif (($asmVer.Split('.').Count) -eq 3) { $asmVer = "$asmVer.0" }

$verCs = Join-Path $OutDir 'Version.cs'
Set-Content -Encoding UTF8 -Path $verCs -Value (
    "namespace NovaSetup { static partial class Product { " +
    "public const string Version = `"$Version`"; " +
    "public const string AssemblyVer = `"$asmVer`"; " +
    "public const string RuntimeVersion = `"$runtime`"; " +
    "public const string AudioEngineVersion = `"$audioEngine`"; } }"
)

$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$csc = "$fw\csc.exe"
if (-not (Test-Path -LiteralPath $csc -PathType Leaf)) {
    throw "csc.exe not found at $csc"
}

$refs = @(
    "$fw\WPF\PresentationFramework.dll",
    "$fw\WPF\PresentationCore.dll",
    "$fw\WPF\WindowsBase.dll",
    "$fw\System.Xaml.dll",
    "$fw\System.IO.Compression.dll",
    "$fw\System.IO.Compression.FileSystem.dll",
    "$fw\System.Windows.Forms.dll",
    "$fw\Microsoft.CSharp.dll",
    "$fw\System.Core.dll"
) | ForEach-Object { "/r:$_" }

$iconIco = Join-Path $projectDir 'packaging\icons\AppIcon.ico'
$logoPng = Join-Path $projectDir 'src\main\composeResources\drawable\app_icon.png'
if (-not (Test-Path -LiteralPath $logoPng -PathType Leaf)) {
    $logoPng = Join-Path $projectDir 'packaging\icons\AppIcon.png'
}
$fontTtf = Join-Path $winDir 'linotte.ttf'
$manifest = Join-Path $winDir 'nova.manifest'
$setupCs = Join-Path $winDir 'NovaSetup.cs'

$common = @(
    '/nologo', '/target:winexe', '/optimize+', '/platform:anycpu', '/utf8output',
    "/win32icon:$iconIco",
    "/win32manifest:$manifest",
    "/resource:$logoPng,nova.png",
    "/resource:$logoPng,nova-tray.png",
    "/resource:$fontTtf,linotte.ttf"
)
$sources = @($setupCs, $verCs)

$uninstaller = Join-Path $OutDir 'Uninstall Nova.exe'
$stagedUninstaller = Join-Path $stageDir 'Uninstall Nova.exe'
Write-Host "Compiling Uninstall Nova.exe..."
& $csc @common @refs '/define:UNINSTALLER' "/out:$stagedUninstaller" @sources
if ($LASTEXITCODE -ne 0) { throw "Uninstaller compilation failed" }
Copy-Item -LiteralPath $stagedUninstaller -Destination $uninstaller -Force

$zip = Join-Path $OutDir 'payload.zip'
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem
Write-Host "Packing app image into payload.zip..."
[IO.Compression.ZipFile]::CreateFromDirectory($image, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)

$setupVersioned = Join-Path $OutDir "Nova-Setup-$Version.exe"
$setupGeneric = Join-Path $OutDir 'Nova-Setup.exe'
Write-Host "Compiling Nova-Setup-$Version.exe..."
& $csc @common @refs "/resource:$stagedUninstaller,uninstaller.exe" "/resource:$zip,payload.zip" "/out:$setupVersioned" @sources
if ($LASTEXITCODE -ne 0) { throw "Nova Setup compilation failed" }
Copy-Item -LiteralPath $setupVersioned -Destination $setupGeneric -Force
Unblock-File $setupVersioned, $setupGeneric, $uninstaller -ErrorAction SilentlyContinue

Write-Host ("Built {0} ({1:N1} MB)" -f $setupVersioned, ((Get-Item $setupVersioned).Length / 1MB))
