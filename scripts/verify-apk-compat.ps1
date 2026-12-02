[CmdletBinding()]
param(
    [string]$ApkPath = "",
    [int]$MaxSizeBytes = 5242880
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    throw [System.ArgumentException]::new("ApkPath is required.", "ApkPath")
}

if (-not (Test-Path -LiteralPath $ApkPath -PathType Leaf)) {
    throw [System.IO.FileNotFoundException]::new("APK file not found: $ApkPath", $ApkPath)
}

$resolvedPath = (Resolve-Path -LiteralPath $ApkPath).Path
$sizeBytes = (Get-Item -LiteralPath $resolvedPath).Length

if ($sizeBytes -gt $MaxSizeBytes) {
    throw "APK size ($sizeBytes bytes) exceeds MaxSizeBytes ($MaxSizeBytes bytes): $resolvedPath"
}

Add-Type -AssemblyName System.IO.Compression.FileSystem

$zip = [System.IO.Compression.ZipFile]::OpenRead($resolvedPath)
try {
    $hasManifest = $false
    $hasArm64OrX64 = $false
    $hasArmeabiV7a = $false

    foreach ($entry in $zip.Entries) {
        $name = $entry.FullName
        if ($name -eq "AndroidManifest.xml") {
            $hasManifest = $true
        }
        if ($name.StartsWith("lib/arm64-v8a/", [System.StringComparison]::Ordinal) -or
            $name.StartsWith("lib/x86_64/", [System.StringComparison]::Ordinal)) {
            $hasArm64OrX64 = $true
        }
        if ($name.StartsWith("lib/armeabi-v7a/", [System.StringComparison]::Ordinal)) {
            $hasArmeabiV7a = $true
        }
    }

    if (-not $hasManifest) {
        throw "APK is missing AndroidManifest.xml: $resolvedPath"
    }

    if ($hasArm64OrX64 -and -not $hasArmeabiV7a) {
        throw "APK contains 64-bit native libraries (lib/arm64-v8a/ or lib/x86_64/) without lib/armeabi-v7a/: $resolvedPath"
    }
}
finally {
    $zip.Dispose()
}

Write-Host "PASS: $resolvedPath ($sizeBytes bytes <= $MaxSizeBytes bytes, AndroidManifest.xml present, 32-bit armeabi-v7a/pure-DEX compatible)"
