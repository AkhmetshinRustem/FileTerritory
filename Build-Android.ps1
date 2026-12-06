param(
    [string[]]$Tasks = @(':app:assembleDebug'),
    [switch]$Online
)

$ErrorActionPreference = 'Stop'
$toolRoots = @(
    (Join-Path $PSScriptRoot '.android-tools')
    (Join-Path (Split-Path $PSScriptRoot) 'AndroidProjectKit/.android-tools')
)
$toolRoot = $toolRoots | Where-Object {
    Test-Path (Join-Path $_ 'gradle/gradle-8.10.2/bin/gradle.bat')
} | Select-Object -First 1
$gradle = Join-Path $PSScriptRoot 'gradlew.bat'
$localEnvironment = @{}
if ($toolRoot) {
    $gradle = Join-Path $toolRoot 'gradle/gradle-8.10.2/bin/gradle.bat'
    $sdk = Join-Path $toolRoot 'sdk'
    $cache = Join-Path $PSScriptRoot '.gradle-local'
    $oldCache = Join-Path $PSScriptRoot 'AndroidProjectKit/.gradle-local'
    if (Test-Path $oldCache) { $cache = $oldCache }
    $localEnvironment = @{
        JAVA_HOME = Join-Path $toolRoot 'jdk'
        GRADLE_USER_HOME = $cache
        ANDROID_HOME = $sdk
        ANDROID_SDK_ROOT = $sdk
        ANDROID_USER_HOME = Join-Path $PSScriptRoot '.tmp'
    }
    $oldKey = Join-Path $PSScriptRoot 'AndroidProjectKit/.android-tools/android-home/debug.keystore'
    if (!$env:FILETERRITORY_DEBUG_KEY -and (Test-Path $oldKey)) {
        $localEnvironment.FILETERRITORY_DEBUG_KEY = $oldKey
    }
    New-Item -ItemType Directory -Force -Path $localEnvironment.ANDROID_USER_HOME | Out-Null
}

$originalEnvironment = @{}
foreach ($key in $localEnvironment.Keys) {
    $originalEnvironment[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
Push-Location -LiteralPath $PSScriptRoot
try {
    foreach ($key in $localEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($key, $localEnvironment[$key], 'Process')
    }
    $options = @('--no-daemon', '--console=plain')
    if ($toolRoot -and !$Online) { $options += '--offline' }
    & $gradle @options @Tasks
    if ($LASTEXITCODE -ne 0) { throw "Gradle exited with code $LASTEXITCODE." }
} finally {
    Pop-Location
    foreach ($key in $originalEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($key, $originalEnvironment[$key], 'Process')
    }
}
