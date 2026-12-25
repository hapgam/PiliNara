param(
    [string]$OutDir = ''
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$pubspecPath = Join-Path $repoRoot 'pubspec.yaml'
$pubspecOriginal = [IO.File]::ReadAllBytes($pubspecPath)
$tempGhEnv = $null

if ([string]::IsNullOrWhiteSpace($env:GITHUB_ENV)) {
    $tempGhEnv = Join-Path ([IO.Path]::GetTempPath()) ("pilinara_gh_env_{0}.txt" -f [guid]::NewGuid().ToString('N'))
    Set-Content -Path $tempGhEnv -Value '' -Encoding utf8
    $env:GITHUB_ENV = $tempGhEnv
}
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $repoRoot 'build\hdr-release'
} elseif (![IO.Path]::IsPathRooted($OutDir)) {
    $OutDir = Join-Path $repoRoot $OutDir
}
$OutDir = [IO.Path]::GetFullPath($OutDir)
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$apkOut = Join-Path $repoRoot 'build\app\outputs\flutter-apk\app-release.apk'
$flutter = (Get-Command flutter -ErrorAction Stop).Source
Push-Location $repoRoot
try {
    & (Join-Path $PSScriptRoot 'build.ps1') android
    if ($LASTEXITCODE -ne 0) { throw "build.ps1 failed ($LASTEXITCODE)" }
    $meta = Get-Content (Join-Path $repoRoot 'pili_release.json') -Raw -Encoding utf8 | ConvertFrom-Json
    $name = [string]$meta.'pili.name'
    $code = [int]$meta.'pili.code'
    $commonArgs = @(
        'build', 'apk', '--release', '--target-platform', 'android-arm64',
        '--dart-define-from-file=pili_release.json'
    )
    $builds = @(
        @{ Asset = "PiliNara_${name}_hdr_majia_arm64-v8a.apk"; Args = @() },
        @{ Asset = "PiliNara_${name}_hdr_standalone_arm64-v8a.apk"; Args = @('--android-project-arg', 'hdrStandalone=1') }
    )
    $result = @()
    foreach ($b in $builds) {
        if (Test-Path $apkOut) { Remove-Item $apkOut -Force }
        $buildArgs = $commonArgs + @($b.Args)
        & $flutter @buildArgs
        if ($LASTEXITCODE -ne 0) { throw "flutter build apk failed ($LASTEXITCODE): $($b.Asset)" }
        if (!(Test-Path $apkOut)) { throw "APK missing: $apkOut" }
        $dst = Join-Path $OutDir $b.Asset
        Copy-Item $apkOut $dst -Force
        $result += [pscustomobject]@{
            asset = $b.Asset
            path = $dst
            size = (Get-Item $dst).Length
            sha256 = (Get-FileHash $dst -Algorithm SHA256).Hash.ToLower()
        }
    }
    "versionName=$name versionCode=$code"
    $result | ForEach-Object {
        "ASSET $($_.asset) size=$($_.size) sha256=$($_.sha256)"
    }
    "OUT_DIR=$OutDir"
} finally {
    Pop-Location
    [IO.File]::WriteAllBytes($pubspecPath, $pubspecOriginal)
    if ($tempGhEnv) { Remove-Item $tempGhEnv -ErrorAction SilentlyContinue }
}
