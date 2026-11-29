[CmdletBinding()]
param(
    [string]$ActivityWatchDirectory,
    [string]$ConfigPath,
    [string]$PluginPath,
    [switch]$NoLaunch
)
$ErrorActionPreference = 'Stop'
$module = 'aw-timetracker-sync'

function Get-ExecutableProcess([string]$Path) {
    Get-Process -Name ([IO.Path]::GetFileNameWithoutExtension($Path)) -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -and $_.Path -eq $Path }
}

if (-not $ActivityWatchDirectory) {
    $running = Get-Process aw-qt -ErrorAction SilentlyContinue |
        Where-Object Path | Select-Object -First 1
    $candidates = @(
        $(if ($running) { Split-Path -Parent $running.Path }),
        $PSScriptRoot,
        "$env:LOCALAPPDATA\Programs\ActivityWatch",
        "$env:ProgramFiles\ActivityWatch",
        "${env:ProgramFiles(x86)}\ActivityWatch",
        'D:\ActivityWatch',
        'C:\ActivityWatch'
    )
    $ActivityWatchDirectory = $candidates | Where-Object {
        $_ -and (Test-Path -LiteralPath (Join-Path $_ 'aw-qt.exe') -PathType Leaf)
    } | Select-Object -First 1
    if (-not $ActivityWatchDirectory -and -not $NoLaunch) {
        Add-Type -AssemblyName System.Windows.Forms
        $picker = New-Object Windows.Forms.FolderBrowserDialog
        try {
            $picker.Description = 'Select the ActivityWatch folder containing aw-qt.exe'
            if ($picker.ShowDialog() -eq [Windows.Forms.DialogResult]::OK) {
                $ActivityWatchDirectory = $picker.SelectedPath
            }
        } finally { $picker.Dispose() }
    }
}
if (-not $ActivityWatchDirectory) { throw 'ActivityWatch was not found. Specify -ActivityWatchDirectory.' }
$hostDirectory = (Resolve-Path -LiteralPath $ActivityWatchDirectory).Path
$hostExe = Join-Path $hostDirectory 'aw-qt.exe'
if (-not (Test-Path -LiteralPath $hostExe -PathType Leaf)) { throw 'The selected folder does not contain aw-qt.exe.' }
$destination = Join-Path $hostDirectory "$module.exe"
if (-not $PluginPath) {
    $PluginPath = Join-Path $PSScriptRoot "$module.exe"
    if (-not (Test-Path -LiteralPath $PluginPath -PathType Leaf)) {
        $PluginPath = Join-Path $PSScriptRoot "build/$module.exe"
    }
}
if (-not (Test-Path -LiteralPath $PluginPath -PathType Leaf)) {
    throw "Place $module.exe beside this script, build the plugin, or specify -PluginPath."
}
$PluginPath = (Resolve-Path -LiteralPath $PluginPath).Path
if (-not $ConfigPath) { $ConfigPath = Join-Path $env:LOCALAPPDATA 'activitywatch/activitywatch/aw-qt/aw-qt.toml' }
$ConfigPath = [IO.Path]::GetFullPath($ConfigPath)
$utf8 = New-Object Text.UTF8Encoding($false, $true)

function Get-UpdatedConfig([string]$Text) {
    $newline = if ($Text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $section = [regex]::Match($Text, '(?m)^[ \t]*\[aw-qt\][ \t]*(?:#[^\r\n]*)?(?=\r?$)')
    $defaults = 'autostart_modules = ["aw-server", "aw-watcher-afk", "aw-watcher-window", "aw-timetracker-sync"]'
    if (-not $section.Success) {
        return $Text.TrimEnd("`r", "`n") + $(if ($Text.Length) { $newline + $newline }) +
            '[aw-qt]' + $newline + $defaults + $newline
    }
    $bodyStart = $section.Index + $section.Length
    $after = $Text.Substring($bodyStart)
    $next = [regex]::Match($after, '(?m)^[ \t]*\[')
    $body = if ($next.Success) { $after.Substring(0, $next.Index) } else { $after }
    $key = [regex]::Match($body, '(?m)^[ \t]*autostart_modules[ \t]*=[ \t]*')
    if (-not $key.Success) { return $Text.Insert($bodyStart, $newline + $defaults) }
    $tail = $body.Substring($key.Index + $key.Length)
    $array = [regex]::Match($tail, '^\[(?<items>(?:"(?:\\.|[^"\\])*"|''[^'']*''|#[^\r\n]*|[^\]"''#])*)\]')
    if (-not $array.Success) { throw 'Unsupported autostart_modules value. The configuration was left intact.' }
    $items = $array.Groups['items'].Value
    $tokens = [regex]::Matches($items, '"(?:\\.|[^"\\])*"|''[^'']*''|#[^\r\n]*')
    $members = @($tokens | Where-Object { -not $_.Value.StartsWith('#') })
    if ($members | Where-Object { $_.Value.Trim('"', "'") -ceq $module }) { return $Text }
    $separator = if ($members.Count -or $items.TrimStart().StartsWith('#')) { ',' } else { '' }
    return $Text.Insert($bodyStart + $key.Index + $key.Length + 1, '"' + $module + '"' + $separator + ' ')
}

function Write-ProjectFile([string]$Path, [byte[]]$Bytes) {
    [IO.Directory]::CreateDirectory((Split-Path -Parent $Path)) | Out-Null
    $temporary = $Path + '.' + [guid]::NewGuid().ToString('N') + '.tmp'
    try {
        [IO.File]::WriteAllBytes($temporary, $Bytes)
        if ([IO.File]::Exists($Path)) {
            $backup = $Path + '.' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '.bak'
            [IO.File]::Replace($temporary, $Path, $backup)
        } else { [IO.File]::Move($temporary, $Path) }
    } finally {
        if ([IO.File]::Exists($temporary)) { Remove-Item -LiteralPath $temporary }
    }
}

function Get-PluginHash([string]$Path) {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        try { return (Get-FileHash -LiteralPath $Path -ErrorAction Stop).Hash }
        catch {
            if ($attempt -eq 7) { throw }
            Start-Sleep -Milliseconds 250
        }
    }
}

$existing = if (Test-Path -LiteralPath $ConfigPath) { [IO.File]::ReadAllText($ConfigPath, $utf8) } else { '' }
$updated = Get-UpdatedConfig $existing
$replacePlugin = -not (Test-Path -LiteralPath $destination -PathType Leaf) -or
    (Get-PluginHash $PluginPath) -ne (Get-PluginHash $destination)
$restart = $replacePlugin -or $updated -cne $existing -or (-not (Get-ExecutableProcess $destination) -and -not $NoLaunch)
if ($restart) {
    while ((Get-ExecutableProcess $hostExe) -or (Get-ExecutableProcess $destination)) {
        if ($NoLaunch) { throw 'Exit ActivityWatch from the tray before editing its configuration.' }
        [void](Read-Host 'Exit ActivityWatch from its tray menu, then press Enter')
    }
}
if ($replacePlugin) { Write-ProjectFile $destination ([IO.File]::ReadAllBytes($PluginPath)) }
if ($updated -cne $existing) { Write-ProjectFile $ConfigPath ($utf8.GetBytes($updated)) }
Write-Host "Plugin ready: $destination"
Write-Host "ActivityWatch configuration: $ConfigPath"
if ($NoLaunch) { exit 0 }
if (-not (Get-ExecutableProcess $hostExe)) {
    Start-Process -FilePath $hostExe -WorkingDirectory $hostDirectory -WindowStyle Hidden
}
$deadline = (Get-Date).AddSeconds(15)
while (-not (Get-ExecutableProcess $destination) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 250 }
if (-not (Get-ExecutableProcess $destination)) {
    throw 'ActivityWatch did not start the plugin. Enable aw-timetracker-sync from the tray Modules menu.'
}
Start-Process -FilePath $destination -ArgumentList '--configure' -WorkingDirectory $hostDirectory
