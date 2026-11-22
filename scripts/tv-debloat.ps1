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

function Save-DisabledPackagesToRestoreScript {
    param(
        [Parameter(Mandatory = $true)]
        [string]$TargetBackupDir,

        [string[]]$DisabledPackages = @()
    )

    if ($DisabledPackages.Count -eq 0 -or [string]::IsNullOrWhiteSpace($TargetBackupDir)) {
        return
    }

    if (-not (Test-Path -LiteralPath $TargetBackupDir -PathType Container)) {
        New-Item -ItemType Directory -Path $TargetBackupDir -Force | Out-Null
    }

    $restorePath = Join-Path $TargetBackupDir "restore.ps1"
    if (Test-Path -LiteralPath $restorePath -PathType Leaf) {
        $existing = Get-Content -LiteralPath $restorePath -Raw -Encoding UTF8
        if ($null -eq $existing) { $existing = "" }
        $toAppend = New-Object System.Collections.Generic.List[string]
        $seenNew = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)

        foreach ($pkg in $DisabledPackages) {
            $trimmed = $pkg.Trim()
            if ([string]::IsNullOrWhiteSpace($trimmed) -or -not $seenNew.Add($trimmed)) {
                continue
            }
            $enableCmd = "pm enable --user 0 $trimmed"
            $exactPattern = '(?m)(?:^|["\s])' + [regex]::Escape($enableCmd) + '(?:["\s]|$)'
            if ($existing -notmatch $exactPattern) {
                $toAppend.Add("Invoke-AdbShell `"$enableCmd`"")
            }
        }

        if ($toAppend.Count -gt 0) {
            if ($existing.Length -gt 0 -and -not $existing.EndsWith("`n")) {
                Add-Content -LiteralPath $restorePath -Value "" -Encoding UTF8
            }
            Add-Content -LiteralPath $restorePath -Value $toAppend -Encoding UTF8
        }
    }
    else {
        $restoreContent = New-RestoreScriptContent `
            -DisabledPackages $DisabledPackages `
            -OriginalScales @{} `
            -PreviousHomeActivity ""
        Set-Content -LiteralPath $restorePath -Value $restoreContent -Encoding UTF8
    }
}

$disabledPackages = New-Object System.Collections.Generic.List[string]
try {
    foreach ($pkg in $packages) {
        $cmd = "pm disable-user --user 0 $pkg"
        Write-Host "adb shell $cmd"
        [void](Invoke-AdbShellCommand -Serial $Serial -ShellCommand $cmd)
        $disabledPackages.Add($pkg)
    }

    foreach ($scale in $scaleSettings) {
        $cmd = "settings put global $($scale.Key) $($scale.Value)"
        Write-Host "adb shell $cmd"
        [void](Invoke-AdbShellCommand -Serial $Serial -ShellCommand $cmd)
    }
}
finally {
    if ($disabledPackages.Count -gt 0 -and -not [string]::IsNullOrWhiteSpace($BackupDir)) {
        Save-DisabledPackagesToRestoreScript -TargetBackupDir $BackupDir -DisabledPackages $disabledPackages.ToArray()
    }
}

Write-Host "Debloat complete: disabled $($disabledPackages.Count) package(s)."
