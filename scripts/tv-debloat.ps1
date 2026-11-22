[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$PackagesFile = "",
    [string]$BackupDir = "",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "tv-common.ps1")

if ([string]::IsNullOrWhiteSpace($PackagesFile)) {
    throw [System.ArgumentException]::new("PackagesFile is required.", "PackagesFile")
}

$packages = Read-PackageListFile -Path $PackagesFile

# Always enforce denylist before any ADB invocation or state mutation.
Assert-SafeToDisable -Packages $packages

$scaleSettings = @(
    @{ Key = "window_animation_scale"; Value = "0.5" },
    @{ Key = "transition_animation_scale"; Value = "0.5" },
    @{ Key = "animator_duration_scale"; Value = "0.5" }
)

if ($DryRun) {
    Write-Host "[DRY-RUN] Verified $($packages.Count) package(s) against denylist."
    foreach ($pkg in $packages) {
        Write-Host "[DRY-RUN] Would run: adb shell pm disable-user --user 0 $pkg"
    }
    foreach ($scale in $scaleSettings) {
        Write-Host "[DRY-RUN] Would run: adb shell settings put global $($scale.Key) $($scale.Value)"
    }
    if (-not [string]::IsNullOrWhiteSpace($BackupDir)) {
        Write-Host "[DRY-RUN] Would update restore script: $(Join-Path $BackupDir 'restore.ps1')"
    }
    return
}

$adbArgs = if ([string]::IsNullOrWhiteSpace($Serial)) { @() } else { @("-s", $Serial) }

function Invoke-AdbShellMutate {
    param([Parameter(Mandatory = $true)][string]$Command)

    Write-Host "adb shell $Command"
    $output = & adb @script:adbArgs shell $Command 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "ADB command failed ($LASTEXITCODE): $Command`n$($output | Out-String)"
    }
}

$disabledPackages = New-Object System.Collections.Generic.List[string]
foreach ($pkg in $packages) {
    Invoke-AdbShellMutate -Command "pm disable-user --user 0 $pkg"
    $disabledPackages.Add($pkg)
}

foreach ($scale in $scaleSettings) {
    Invoke-AdbShellMutate -Command "settings put global $($scale.Key) $($scale.Value)"
}

if (-not [string]::IsNullOrWhiteSpace($BackupDir)) {
    if (-not (Test-Path -LiteralPath $BackupDir -PathType Container)) {
        New-Item -ItemType Directory -Path $BackupDir -Force | Out-Null
    }
    $restorePath = Join-Path $BackupDir "restore.ps1"
    if (Test-Path -LiteralPath $restorePath -PathType Leaf) {
        $existing = Get-Content -LiteralPath $restorePath -Raw -Encoding UTF8
        $toAppend = New-Object System.Collections.Generic.List[string]
        foreach ($pkg in $disabledPackages) {
            $enableCmd = "pm enable --user 0 $pkg"
            if ($existing -notlike "*$enableCmd*") {
                $toAppend.Add("Invoke-AdbShell `"$enableCmd`"")
            }
        }
        if ($toAppend.Count -gt 0) {
            Add-Content -LiteralPath $restorePath -Value $toAppend -Encoding UTF8
        }
    }
    else {
        $restoreContent = New-RestoreScriptContent `
            -DisabledPackages $disabledPackages.ToArray() `
            -OriginalScales @{} `
            -PreviousHomeActivity ""
        Set-Content -LiteralPath $restorePath -Value $restoreContent -Encoding UTF8
    }
}

Write-Host "Debloat complete: disabled $($disabledPackages.Count) package(s)."
