function Get-ProtectedPackagePatterns {
    <#
    .SYNOPSIS
        Returns regex patterns for packages that must never be disabled on the TCL 55C645K.
    #>
    [CmdletBinding()]
    [OutputType([string[]])]
    param()

    return [string[]]@(
        '^com\.google\.android\.gms(\.|$)'
        '^com\.google\.android\.gsf(\.|$)'
        '^com\.android\.vending$'
        'backdrop'
        'widevine|drm'
        'freeview|dvb|hbbtv'
        '^ar\.tvplayer\.tv$'
        'surfshark'
        'iplayer'
        'amazonvideo'
        'youtube|smarttube'
        'psplay|pxplay'
        'spiderpork'
        '^com\.dandroid\.tv(\.|$)'
        '^com\.tcl\.tv$'
        '(^|[._-])ime($|[._-])|inputmethod|gboard'
        '^android\.ext\.services$'
        '^com\.android\.tv\.settings$'
    )
}

function Test-SafeToDisable {
    <#
    .SYNOPSIS
        Returns $true if a package is safe to disable, or $false if it matches the protected denylist.
    #>
    [CmdletBinding()]
    [OutputType([bool])]
    param(
        [Parameter(Mandatory = $true)]
        [AllowEmptyString()]
        [string]$PackageName,

        [string[]]$ExtraProtected = @()
    )

    if ([string]::IsNullOrWhiteSpace($PackageName)) {
        return $false
    }

    $trimmed = $PackageName.Trim()

    foreach ($pattern in (Get-ProtectedPackagePatterns)) {
        if ($trimmed -imatch $pattern) {
            return $false
        }
    }

    foreach ($extra in $ExtraProtected) {
        if ([string]::IsNullOrWhiteSpace($extra)) {
            continue
        }
        if ($trimmed -ieq $extra -or $trimmed -imatch $extra) {
            return $false
        }
    }

    return $true
}

function Assert-SafeToDisable {
    <#
    .SYNOPSIS
        Throws InvalidOperationException if any package in the list is protected.
    #>
    [CmdletBinding()]
    param(
        [string[]]$Packages = @(),
        [string[]]$ExtraProtected = @()
    )

    $blocked = New-Object System.Collections.Generic.List[string]
    foreach ($pkg in $Packages) {
        if ([string]::IsNullOrWhiteSpace($pkg)) {
            continue
        }
        if (-not (Test-SafeToDisable -PackageName $pkg -ExtraProtected $ExtraProtected)) {
            $blocked.Add($pkg.Trim())
        }
    }

    if ($blocked.Count -gt 0) {
        throw [System.InvalidOperationException]::new(
            "Refusing to disable protected package(s): $($blocked -join ', ')"
        )
    }
}

function Read-PackageListFile {
    <#
    .SYNOPSIS
        Reads non-empty, non-comment package names from a text file.
    #>
    [CmdletBinding()]
    [OutputType([string[]])]
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path
    )

    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw [System.IO.FileNotFoundException]::new("Packages file not found: $Path", $Path)
    }

    $result = New-Object System.Collections.Generic.List[string]
    foreach ($line in (Get-Content -LiteralPath $Path -Encoding UTF8)) {
        $clean = ($line -replace '#.*$', '').Trim()
        if (-not [string]::IsNullOrWhiteSpace($clean)) {
            $result.Add($clean)
        }
    }

    return [string[]]$result.ToArray()
}

function New-RestoreScriptContent {
    <#
    .SYNOPSIS
        Generates a reversible PowerShell restore script for packages, animation scales, and home activity.
    #>
    [CmdletBinding()]
    [OutputType([string])]
    param(
        [string[]]$DisabledPackages = @(),
        [hashtable]$OriginalScales = @{},
        [string]$PreviousHomeActivity = ""
    )

    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add('# Auto-generated Dandroid TV restore script')
    $lines.Add('param(')
    $lines.Add('    [string]$Serial = ""')
    $lines.Add(')')
    $lines.Add('')
    $lines.Add('$ErrorActionPreference = "Continue"')
    $lines.Add('$adbArgs = if ([string]::IsNullOrWhiteSpace($Serial)) { @() } else { @("-s", $Serial) }')
    $lines.Add('')
    $lines.Add('function Invoke-AdbShell {')
    $lines.Add('    param([string]$Command)')
    $lines.Add('    Write-Host "adb shell $Command"')
    $lines.Add('    & adb @script:adbArgs shell $Command')
    $lines.Add('    if ($LASTEXITCODE -ne 0) {')
    $lines.Add('        Write-Warning "Command exited with ${LASTEXITCODE}: $Command"')
    $lines.Add('    }')
    $lines.Add('}')
    $lines.Add('')

    $scaleKeys = @(
        'window_animation_scale',
        'transition_animation_scale',
        'animator_duration_scale'
    )

    $effectiveScales = [ordered]@{}
    if ($null -eq $OriginalScales -or $OriginalScales.Count -eq 0) {
        foreach ($key in $scaleKeys) {
            $effectiveScales[$key] = '1.0'
        }
    }
    else {
        foreach ($key in $scaleKeys) {
            if ($OriginalScales.ContainsKey($key)) {
                $val = [string]$OriginalScales[$key]
                $effectiveScales[$key] = if ([string]::IsNullOrWhiteSpace($val) -or $val -eq 'null') { '1.0' } else { $val.Trim() }
            }
        }
        foreach ($key in ($OriginalScales.Keys | Sort-Object)) {
            if (-not $effectiveScales.Contains($key)) {
                $val = [string]$OriginalScales[$key]
                $effectiveScales[$key] = if ([string]::IsNullOrWhiteSpace($val) -or $val -eq 'null') { '1.0' } else { $val.Trim() }
            }
        }
    }

    if ($effectiveScales.Count -gt 0) {
        $lines.Add('# Restore animation scales')
        foreach ($entry in $effectiveScales.GetEnumerator()) {
            $lines.Add("Invoke-AdbShell `"settings put global $($entry.Key) $($entry.Value)`"")
        }
        $lines.Add('')
    }

    if (-not [string]::IsNullOrWhiteSpace($PreviousHomeActivity)) {
        $lines.Add('# Restore previous default home activity')
        $lines.Add("Invoke-AdbShell `"cmd package set-home-activity $($PreviousHomeActivity.Trim())`"")
        $lines.Add('')
    }

    $lines.Add('# Re-enable disabled packages')
    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($pkg in $DisabledPackages) {
        if ([string]::IsNullOrWhiteSpace($pkg)) {
            continue
        }
        $trimmed = $pkg.Trim()
        if ($seen.Add($trimmed)) {
            $lines.Add("Invoke-AdbShell `"pm enable --user 0 $trimmed`"")
        }
    }

    return ($lines -join "`r`n") + "`r`n"
}

function Invoke-AdbShellCommand {
    <#
    .SYNOPSIS
        Executes an ADB shell command safely under ErrorActionPreference=Continue so stderr does not abort before checking LASTEXITCODE.
    #>
    [CmdletBinding()]
    [OutputType([string[]])]
    param(
        [string]$Serial = "",

        [Parameter(Mandatory = $true)]
        [string]$ShellCommand,

        [switch]$Optional
    )

    $adbArgs = if ([string]::IsNullOrWhiteSpace($Serial)) { @() } else { @("-s", $Serial) }
    $prevPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $rawOutput = & adb @adbArgs shell $ShellCommand 2>&1
        $exitCode = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $prevPreference
    }

    $stdout = New-Object System.Collections.Generic.List[string]
    $stderr = New-Object System.Collections.Generic.List[string]
    foreach ($item in @($rawOutput)) {
        if ($null -eq $item) {
            continue
        }
        if ($item -is [System.Management.Automation.ErrorRecord]) {
            $stderr.Add($item.ToString())
        }
        else {
            $stdout.Add([string]$item)
        }
    }

    if ($exitCode -ne 0) {
        if ($Optional) {
            Write-Warning "Optional ADB command failed ($exitCode): $ShellCommand"
            return [string[]]@()
        }
        $allLines = @($stdout.ToArray()) + @($stderr.ToArray())
        throw "ADB command failed ($exitCode): $ShellCommand`n$($allLines -join "`n")"
    }

    return [string[]]$stdout.ToArray()
}
