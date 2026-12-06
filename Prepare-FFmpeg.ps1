param([string]$Archive)

$ErrorActionPreference = 'Stop'
$version = '2.3.0'
$expectedHash = '42fd50cd5eb4d96402026979c6fe058622bad01977bfeeaedd7d3df32b0fc6b5'
$artifact = "ffmpeg-kit-full-gpl-$version"
$downloaded = !$Archive
if ($downloaded) {
    $Archive = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString() + '.aar')
}

try {
    if ($downloaded) {
        $base = 'https://repo.maven.apache.org/maven2/com/antonkarpenko/ffmpeg-kit-full-gpl'
        Invoke-WebRequest -UseBasicParsing -Uri "$base/$version/$artifact.aar" -OutFile $Archive
    }
    if ((Get-FileHash -LiteralPath $Archive -Algorithm SHA256).Hash -ne $expectedHash) {
        throw "SHA-256 verification failed for $artifact.aar."
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Archive).Path)
    try {
        $jar = $zip.GetEntry('classes.jar')
        $libraries = @($zip.Entries | Where-Object FullName -Match '^jni/(arm64-v8a|armeabi-v7a|x86|x86_64)/lib[a-z0-9_+]+\.so$')
        if (!$jar -or ($libraries | Group-Object { $_.FullName.Split('/')[1] }).Count -ne 4) {
            throw 'The AAR does not contain the expected Java and Android native libraries.'
        }
        [IO.Compression.ZipFileExtensions]::ExtractToFile($jar, (Join-Path $PSScriptRoot "app/libs/$artifact.jar"), $true)
        foreach ($library in $libraries) {
            $relative = $library.FullName.Substring(4)
            $target = Join-Path $PSScriptRoot "app/src/main/jniLibs/$relative"
            New-Item -ItemType Directory -Force -Path (Split-Path $target) | Out-Null
            [IO.Compression.ZipFileExtensions]::ExtractToFile($library, $target, $true)
        }
    } finally {
        $zip.Dispose()
    }
    Write-Output "Prepared $artifact ($($libraries.Count) native libraries)."
} finally {
    if ($downloaded -and (Test-Path -LiteralPath $Archive)) {
        Remove-Item -LiteralPath $Archive
    }
}
