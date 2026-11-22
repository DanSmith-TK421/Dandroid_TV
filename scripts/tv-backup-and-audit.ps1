[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$BackupRoot = "backups"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "tv-common.ps1")

$adbArgs = if ([string]::IsNullOrWhiteSpace($Serial)) { @() } else { @("-s", $Serial) }

function Invoke-AdbShellQuery {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ShellCommand,
        [switch]$Optional
    )

    $output = & adb @script:adbArgs shell $ShellCommand 2>&1
    if ($LASTEXITCODE -ne 0) {
        if ($Optional) {
            Write-Warning "Optional ADB query failed ($LASTEXITCODE): $ShellCommand"
            return @()
        }
        throw "ADB query failed ($LASTEXITCODE): $ShellCommand`n$($output | Out-String)"
    }
    return $output
}

function Get-AnimationScalesFromSettings {
    param([string[]]$GlobalSettingsLines)

    $keys = @(
        'window_animation_scale',
        'transition_animation_scale',
        'animator_duration_scale'
    )
    $scales = @{}
    foreach ($key in $keys) {
        $scales[$key] = '1.0'
    }

    foreach ($line in $GlobalSettingsLines) {
        if ($line -match '^([^=]+)=(.*)$') {
            $k = $Matches[1].Trim()
            $v = $Matches[2].Trim()
            if ($scales.ContainsKey($k) -and -not [string]::IsNullOrWhiteSpace($v) -and $v -ne 'null') {
                $scales[$k] = $v
            }
        }
    }

    return $scales
}

function Get-HomeActivityFromOutput {
    param([string[]]$Lines)

    foreach ($line in $Lines) {
        $trimmed = $line.Trim()
        if ($trimmed -match '^[^\s=]+/[^\s=]+$') {
            return $trimmed
        }
    }
    return ""
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$backupDir = Join-Path $BackupRoot $timestamp
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null

$queries = @(
    @{ File = "packages-enabled.txt"; Command = "pm list packages -e"; Optional = $false },
    @{ File = "packages-disabled.txt"; Command = "pm list packages -d"; Optional = $false },
    @{ File = "settings-system.txt"; Command = "settings list system"; Optional = $false },
    @{ File = "settings-secure.txt"; Command = "settings list secure"; Optional = $false },
    @{ File = "settings-global.txt"; Command = "settings list global"; Optional = $false },
    @{ File = "meminfo.txt"; Command = "dumpsys meminfo"; Optional = $false }
)

$captured = @{}
foreach ($q in $queries) {
    $result = Invoke-AdbShellQuery -ShellCommand $q.Command -Optional:($q.Optional)
    $captured[$q.File] = @($result)
    Set-Content -Path (Join-Path $backupDir $q.File) -Value $result -Encoding UTF8
}

$homeResolve = @(Invoke-AdbShellQuery -ShellCommand "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
$shortcutLauncher = @(Invoke-AdbShellQuery -ShellCommand "cmd shortcut get-default-launcher" -Optional)
$defaultHomeContent = @($homeResolve)
if ($shortcutLauncher.Count -gt 0) {
    $defaultHomeContent += ""
    $defaultHomeContent += "# cmd shortcut get-default-launcher"
    $defaultHomeContent += $shortcutLauncher
}
Set-Content -Path (Join-Path $backupDir "default-home.txt") -Value $defaultHomeContent -Encoding UTF8

$originalScales = Get-AnimationScalesFromSettings -GlobalSettingsLines $captured["settings-global.txt"]
$previousHome = Get-HomeActivityFromOutput -Lines $homeResolve

$restoreContent = New-RestoreScriptContent `
    -DisabledPackages @() `
    -OriginalScales $originalScales `
    -PreviousHomeActivity $previousHome

$restorePath = Join-Path $backupDir "restore.ps1"
Set-Content -Path $restorePath -Value $restoreContent -Encoding UTF8

Write-Host "Backup and audit captured in: $backupDir"
Write-Output $backupDir
