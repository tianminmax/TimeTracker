param(
    [Parameter(Mandatory = $true)]
    [string] $Apk
)

$ErrorActionPreference = 'Stop'
$releaseArchitectures = @{
    'C95210F8B7CCEFF6951052F03A6A64E11687AFF44A7298E00940670598C279D3' = 'arm64-v8a'
    '1046AB75EAED0B1AD032F9BA2CD4E47C95A367167B289EFF2DAADD58510A1412' = 'x86_64'
}
$apkPath = (Resolve-Path -LiteralPath $Apk).Path
$hash = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash
$architecture = $releaseArchitectures[$hash]
if (-not $architecture) {
    throw 'Expected an official ActivityWatch v0.14.3 ARM64 or x86_64 APK.'
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($apkPath)
try {
    $library = $archive.GetEntry("lib/$architecture/libaw_server.so")
    if ($null -eq $library) {
        throw "The APK does not contain libaw_server.so for $architecture."
    }
    $directory = Join-Path $PSScriptRoot "../mobile/src/main/jniLibs/$architecture"
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
    $destination = Join-Path (Resolve-Path -LiteralPath $directory).Path 'libaw_server.so'
    [IO.Compression.ZipFileExtensions]::ExtractToFile($library, $destination, $true)
    Write-Output $destination
} finally {
    $archive.Dispose()
}
