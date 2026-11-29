[CmdletBinding()]
param([switch]$Test)

$ErrorActionPreference = 'Stop'
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
if (-not (Test-Path -LiteralPath $compiler)) {
    throw 'The Windows .NET Framework 4.x compiler was not found.'
}
$build = Join-Path $PSScriptRoot 'build'
New-Item -ItemType Directory -Force -Path $build | Out-Null
$references = @(
    '/r:System.Core.dll', '/r:System.Xml.dll', '/r:System.Xml.Linq.dll',
    '/r:System.Web.Extensions.dll', '/r:System.Security.dll',
    '/r:System.Windows.Forms.dll', '/r:System.Drawing.dll'
)
$sources = @((Join-Path $PSScriptRoot 'Sync.cs'), (Join-Path $PSScriptRoot 'Program.cs'))
$exe = Join-Path $build 'aw-timetracker-sync.exe'
& $compiler /nologo /optimize+ /target:winexe /codepage:65001 "/out:$exe" @references @sources
if ($LASTEXITCODE -ne 0) { throw 'Module compilation failed.' }
Write-Output $exe

if ($Test) {
    $tests = Join-Path $build 'sync-tests.exe'
    & $compiler /nologo /target:exe /main:TimeTrackerSync.Tests /codepage:65001 "/out:$tests" @references @sources (Join-Path $PSScriptRoot 'Tests.cs')
    if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
    & $tests
    if ($LASTEXITCODE -ne 0) { throw 'Tests failed.' }
}
