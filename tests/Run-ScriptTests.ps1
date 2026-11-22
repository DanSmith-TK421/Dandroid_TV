$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$ScriptsDir = Join-Path $RepoRoot "scripts"
$CommonScript = Join-Path $ScriptsDir "tv-common.ps1"
$BackupScript = Join-Path $ScriptsDir "tv-backup-and-audit.ps1"
$DebloatScript = Join-Path $ScriptsDir "tv-debloat.ps1"
$VerifyApkScript = Join-Path $ScriptsDir "verify-apk-compat.ps1"

function Assert-True {
    param(
        [bool]$Condition,
        [string]$Message
    )
    if (-not $Condition) {
        throw "Assertion failed: $Message"
    }
}

function Test-DenylistRejectsProtectedPackages {
    . $CommonScript

    $protectedSamples = @(
        "com.google.android.gms",
        "com.google.android.backdrop",
        "com.google.android.gsf",
        "com.android.vending",
        "ar.tvplayer.tv",
        "com.surfshark.vpnclient.android",
        "com.dandroid.tv",
        "com.tcl.tv",
        "com.qualcomm.widevine.service",
        "com.tcl.drm.agent",
        "uk.co.freeview.explore",
        "com.tcl.dvb.tuner",
        "com.tcl.hbbtv",
        "uk.co.bbc.iplayer",
        "com.amazon.amazonvideo.livingroom",
        "com.google.android.youtube.tv",
        "com.liskovsoft.smarttubetv",
        "com.grill.psplay",
        "com.grill.pxplay",
        "com.example.spiderpork",
        "com.google.android.inputmethod.latin",
        "com.example.ime",
        "com.google.android.gboard",
        "android.ext.services",
        "com.android.tv.settings"
    )

    foreach ($pkg in $protectedSamples) {
        $safe = Test-SafeToDisable -PackageName $pkg
        Assert-True (-not $safe) "Expected protected package '$pkg' to be rejected by Test-SafeToDisable."
    }

    $extraRejected = Test-SafeToDisable -PackageName "com.custom.critical" -ExtraProtected @("com.custom.critical")
    Assert-True (-not $extraRejected) "Expected ExtraProtected package to be rejected."

    $threwInvalidOp = $false
    try {
        Assert-SafeToDisable -Packages @("com.tcl.promo", "com.google.android.gms")
    }
    catch [System.InvalidOperationException] {
        $threwInvalidOp = $true
    }
    Assert-True $threwInvalidOp "Expected Assert-SafeToDisable to throw InvalidOperationException for com.google.android.gms."

    # Review Focus #1: tv-debloat.ps1 must reject protected packages before running ADB
    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-deny-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    $origPath = $env:Path
    try {
        $binDir = Join-Path $tempDir "bin"
        New-Item -ItemType Directory -Path $binDir -Force | Out-Null
        $marker = Join-Path $tempDir "adb-called.txt"
        Set-Content -Path (Join-Path $binDir "adb.cmd") -Value "@echo off`r`necho called > `"$marker`"`r`nexit /b 99" -Encoding ASCII

        $pkgFile = Join-Path $tempDir "bad-packages.txt"
        Set-Content -Path $pkgFile -Value "com.tcl.exhibit`ncom.google.android.gms" -Encoding UTF8

        $env:Path = "$binDir;$origPath"
        $debloatThrew = $false
        try {
            & $DebloatScript -Serial "192.168.86.41:5555" -PackagesFile $pkgFile -DryRun
        }
        catch [System.InvalidOperationException] {
            $debloatThrew = $true
        }
        Assert-True $debloatThrew "Expected tv-debloat.ps1 to throw InvalidOperationException for protected package."
        Assert-True (-not (Test-Path $marker)) "Expected adb NOT to be invoked when denylist check fails."
    }
    finally {
        $env:Path = $origPath
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

function Test-DenylistAllowsBloatCandidates {
    . $CommonScript

    $candidates = @(
        "com.tcl.ocean.instructions",
        "com.tcl.exhibit",
        "com.tcl.appmarket2"
    )

    foreach ($pkg in $candidates) {
        $safe = Test-SafeToDisable -PackageName $pkg
        Assert-True $safe "Expected bloat candidate '$pkg' to be allowed by Test-SafeToDisable."
    }

    Assert-SafeToDisable -Packages $candidates
}

function Test-RestoreScriptContainsAllReversals {
    . $CommonScript

    $scales = @{
        window_animation_scale     = "1.0"
        transition_animation_scale = "1.0"
        animator_duration_scale    = "1.0"
    }
    $content = New-RestoreScriptContent `
        -DisabledPackages @("com.tcl.exhibit", "com.tcl.appmarket2") `
        -OriginalScales $scales `
        -PreviousHomeActivity "com.google.android.tvlauncher/.MainActivity"

    Assert-True ($content -like "*pm enable --user 0 com.tcl.exhibit*") "Missing pm enable for com.tcl.exhibit."
    Assert-True ($content -like "*pm enable --user 0 com.tcl.appmarket2*") "Missing pm enable for com.tcl.appmarket2."
    Assert-True ($content -like "*cmd package set-home-activity com.google.android.tvlauncher/.MainActivity*") "Missing cmd package set-home-activity."
    Assert-True ($content -like "*settings put global window_animation_scale 1.0*") "Missing window_animation_scale 1.0."
    Assert-True ($content -like "*settings put global transition_animation_scale 1.0*") "Missing transition_animation_scale 1.0."
    Assert-True ($content -like "*settings put global animator_duration_scale 1.0*") "Missing animator_duration_scale 1.0."

    $tokens = $null
    $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseInput($content, [ref]$tokens, [ref]$errors)
    Assert-True ($errors.Count -eq 0) "Generated restore script had PowerShell parse errors: $($errors | Out-String)"
}

function Test-DebloatDryRunDoesNotInvokeAdb {
    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-dryrun-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    $origPath = $env:Path
    try {
        $binDir = Join-Path $tempDir "bin"
        New-Item -ItemType Directory -Path $binDir -Force | Out-Null
        $marker = Join-Path $tempDir "adb-called.txt"
        Set-Content -Path (Join-Path $binDir "adb.cmd") -Value "@echo off`r`necho called > `"$marker`"`r`nexit /b 99" -Encoding ASCII

        $pkgFile = Join-Path $tempDir "packages.txt"
        @"
# Safe TCL bloat packages
com.tcl.ocean.instructions

com.tcl.exhibit # inline comment
com.tcl.appmarket2
"@ | Set-Content -Path $pkgFile -Encoding UTF8

        $env:Path = "$binDir;$origPath"
        $output = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $DebloatScript `
            -Serial "192.168.86.41:5555" `
            -PackagesFile $pkgFile `
            -BackupDir $tempDir `
            -DryRun 2>&1
        $exitCode = $LASTEXITCODE

        Assert-True ($exitCode -eq 0) "Expected DryRun exit code 0, got $exitCode. Output: $($output | Out-String)"
        Assert-True (-not (Test-Path $marker)) "Expected adb NOT to be invoked during -DryRun."
        Assert-True (-not (Test-Path (Join-Path $tempDir "restore.ps1"))) "Expected -DryRun not to write restore.ps1."
    }
    finally {
        $env:Path = $origPath
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

function New-SyntheticApk {
    param(
        [string]$Path,
        [string[]]$EntryNames
    )
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    if (Test-Path $Path) { Remove-Item -Force $Path }
    $zip = [System.IO.Compression.ZipFile]::Open($Path, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($name in $EntryNames) {
            $entry = $zip.CreateEntry($name)
            $writer = [System.IO.StreamWriter]::new($entry.Open())
            try {
                $writer.Write("stub-$name")
            }
            finally {
                $writer.Dispose()
            }
        }
    }
    finally {
        $zip.Dispose()
    }
}

function Invoke-VerifyApk {
    param(
        [string]$ApkPath,
        [int]$MaxSizeBytes = 5242880
    )
    try {
        & $VerifyApkScript -ApkPath $ApkPath -MaxSizeBytes $MaxSizeBytes *> $null
        return 0
    }
    catch {
        return 1
    }
}

function Test-VerifyApkCompatChecksSizeManifestAndAbi {
    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-apk-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    try {
        $pureDex = Join-Path $tempDir "pure-dex.apk"
        New-SyntheticApk -Path $pureDex -EntryNames @("AndroidManifest.xml", "classes.dex")
        Assert-True ((Invoke-VerifyApk -ApkPath $pureDex) -eq 0) "Expected pure DEX APK to pass."

        $noManifest = Join-Path $tempDir "no-manifest.apk"
        New-SyntheticApk -Path $noManifest -EntryNames @("classes.dex")
        Assert-True ((Invoke-VerifyApk -ApkPath $noManifest) -ne 0) "Expected APK missing AndroidManifest.xml to fail."

        $arm64Only = Join-Path $tempDir "arm64-only.apk"
        New-SyntheticApk -Path $arm64Only -EntryNames @("AndroidManifest.xml", "classes.dex", "lib/arm64-v8a/libnative.so")
        Assert-True ((Invoke-VerifyApk -ApkPath $arm64Only) -ne 0) "Expected arm64-v8a-only APK to fail."

        $x64Only = Join-Path $tempDir "x64-only.apk"
        New-SyntheticApk -Path $x64Only -EntryNames @("AndroidManifest.xml", "classes.dex", "lib/x86_64/libnative.so")
        Assert-True ((Invoke-VerifyApk -ApkPath $x64Only) -ne 0) "Expected x86_64-only APK to fail."

        $dualAbi = Join-Path $tempDir "dual-abi.apk"
        New-SyntheticApk -Path $dualAbi -EntryNames @("AndroidManifest.xml", "classes.dex", "lib/arm64-v8a/libnative.so", "lib/armeabi-v7a/libnative.so")
        Assert-True ((Invoke-VerifyApk -ApkPath $dualAbi) -eq 0) "Expected APK with both arm64-v8a and armeabi-v7a to pass."

        Assert-True ((Invoke-VerifyApk -ApkPath $pureDex -MaxSizeBytes 10) -ne 0) "Expected oversized APK to fail."
    }
    finally {
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

function Test-AdbRunnerHandlesBenignStderrAndOptionalFailure {
    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-stderr-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    $origPath = $env:Path
    try {
        $binDir = Join-Path $tempDir "bin"
        $backupRoot = Join-Path $tempDir "backups"
        New-Item -ItemType Directory -Path $binDir -Force | Out-Null

        $adbMock = @'
@echo off
echo %* | findstr /C:"cmd shortcut" >nul
if %errorlevel%==0 (
    echo Unknown command: shortcut 1>&2
    exit /b 1
)
echo * daemon started successfully 1>&2
echo %* | findstr /C:"resolve-activity" >nul
if %errorlevel%==0 (
    echo com.google.android.tvlauncher/.MainActivity
    exit /b 0
)
echo %* | findstr /C:"settings list global" >nul
if %errorlevel%==0 (
    echo window_animation_scale=1.0
    echo transition_animation_scale=1.0
    echo animator_duration_scale=1.0
    exit /b 0
)
echo package:com.tcl.tv
exit /b 0
'@
        Set-Content -Path (Join-Path $binDir "adb.cmd") -Value $adbMock -Encoding ASCII

        $env:Path = "$binDir;$origPath"
        . $CommonScript
        $stdoutLines = Invoke-AdbShellCommand -Serial "192.168.86.41:5555" -ShellCommand "pm list packages -e"
        Assert-True (($stdoutLines -join "`n") -eq "package:com.tcl.tv") "Expected clean stdout without stderr pollution when exit code is 0."

        $optionalLines = @(Invoke-AdbShellCommand -Serial "192.168.86.41:5555" -ShellCommand "cmd shortcut get-default-launcher" -Optional 3>$null)
        Assert-True ($optionalLines.Count -eq 0) "Expected -Optional ADB failure writing to stderr to return empty array rather than aborting."

        $createdBackupDir = & $BackupScript -Serial "192.168.86.41:5555" -BackupRoot $backupRoot 3>$null

        Assert-True (Test-Path (Join-Path $createdBackupDir "packages-enabled.txt")) "Expected backup script to succeed despite benign ADB stderr and optional shortcut failure."
        Assert-True (Test-Path (Join-Path $createdBackupDir "restore.ps1")) "Expected restore.ps1 to be created."
        $restoreText = Get-Content -LiteralPath (Join-Path $createdBackupDir "restore.ps1") -Raw -Encoding UTF8
        Assert-True ($restoreText -like "*cmd package set-home-activity com.google.android.tvlauncher/.MainActivity*") "Expected restore.ps1 to preserve home activity."
    }
    finally {
        $env:Path = $origPath
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

function Test-DebloatPartialFailurePersistsRolledBackPackages {
    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-partial-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    $origPath = $env:Path
    try {
        $binDir = Join-Path $tempDir "bin"
        $backupDir = Join-Path $tempDir "backup"
        New-Item -ItemType Directory -Path $binDir -Force | Out-Null
        New-Item -ItemType Directory -Path $backupDir -Force | Out-Null

        $adbMock = @'
@echo off
echo * daemon notice 1>&2
echo %* | findstr /C:"com.tcl.exhibit" >nul
if %errorlevel%==0 (
    echo Failure [not-installed] 1>&2
    exit /b 1
)
exit /b 0
'@
        Set-Content -Path (Join-Path $binDir "adb.cmd") -Value $adbMock -Encoding ASCII

        $pkgFile = Join-Path $tempDir "packages.txt"
        Set-Content -Path $pkgFile -Value "com.tcl.ocean.instructions`r`ncom.tcl.exhibit" -Encoding UTF8

        $env:Path = "$binDir;$origPath"
        $threw = $false
        try {
            & $DebloatScript -Serial "192.168.86.41:5555" -PackagesFile $pkgFile -BackupDir $backupDir *> $null
        }
        catch {
            $threw = $true
        }

        Assert-True $threw "Expected tv-debloat.ps1 to throw when second package fails."
        $restorePath = Join-Path $backupDir "restore.ps1"
        Assert-True (Test-Path $restorePath) "Expected restore.ps1 to be created even on partial failure."
        $restoreText = Get-Content -LiteralPath $restorePath -Raw -Encoding UTF8
        Assert-True ($restoreText -like "*pm enable --user 0 com.tcl.ocean.instructions*") "Expected succeeded package com.tcl.ocean.instructions to be persisted in restore.ps1."
        Assert-True ($restoreText -notlike "*pm enable --user 0 com.tcl.exhibit*") "Expected failed package com.tcl.exhibit NOT to be persisted in restore.ps1."
    }
    finally {
        $env:Path = $origPath
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

function Test-DebloatAppendHandlesPrefixOverlappingPackages {
    . $CommonScript

    $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("dandroid-test-prefix-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    $origPath = $env:Path
    try {
        $binDir = Join-Path $tempDir "bin"
        $backupDir = Join-Path $tempDir "backup"
        New-Item -ItemType Directory -Path $binDir -Force | Out-Null
        New-Item -ItemType Directory -Path $backupDir -Force | Out-Null

        Set-Content -Path (Join-Path $binDir "adb.cmd") -Value "@echo off`r`nexit /b 0" -Encoding ASCII

        $restorePath = Join-Path $backupDir "restore.ps1"
        $initialRestore = New-RestoreScriptContent -DisabledPackages @("com.tcl.appmarket2") -OriginalScales @{} -PreviousHomeActivity ""
        Set-Content -Path $restorePath -Value $initialRestore -Encoding UTF8

        $pkgFile = Join-Path $tempDir "packages.txt"
        Set-Content -Path $pkgFile -Value "com.tcl.app" -Encoding UTF8

        $env:Path = "$binDir;$origPath"
        & $DebloatScript -Serial "192.168.86.41:5555" -PackagesFile $pkgFile -BackupDir $backupDir *> $null
        & $DebloatScript -Serial "192.168.86.41:5555" -PackagesFile $pkgFile -BackupDir $backupDir *> $null

        $restoreText = Get-Content -LiteralPath $restorePath -Raw -Encoding UTF8
        Assert-True ($restoreText -match 'pm enable --user 0 com\.tcl\.appmarket2(?=["\s]|$)') "Expected existing com.tcl.appmarket2 entry to remain."
        $appMatches = [regex]::Matches($restoreText, 'pm enable --user 0 com\.tcl\.app(?=["\s]|$)')
        Assert-True ($appMatches.Count -eq 1) "Expected com.tcl.app to be appended exactly once (found $($appMatches.Count))."
    }
    finally {
        $env:Path = $origPath
        if (Test-Path $tempDir) { Remove-Item -Recurse -Force $tempDir }
    }
}

$tests = @(
    "Test-DenylistRejectsProtectedPackages",
    "Test-DenylistAllowsBloatCandidates",
    "Test-RestoreScriptContainsAllReversals",
    "Test-DebloatDryRunDoesNotInvokeAdb",
    "Test-VerifyApkCompatChecksSizeManifestAndAbi",
    "Test-AdbRunnerHandlesBenignStderrAndOptionalFailure",
    "Test-DebloatPartialFailurePersistsRolledBackPackages",
    "Test-DebloatAppendHandlesPrefixOverlappingPackages"
)

$failures = 0
foreach ($testName in $tests) {
    try {
        & $testName
        Write-Host "PASS: $testName"
    }
    catch {
        $failures++
        Write-Host "FAIL: $testName - $($_.Exception.Message)"
    }
}

if ($failures -gt 0) {
    Write-Host "$failures of $($tests.Count) tests failed"
    exit 1
}

Write-Host "All $($tests.Count) tests passed"
exit 0
