# Contributing to Dandroid TV

Thank you for helping improve **Dandroid TV**! This project targets resource-constrained **32-bit Android TV (`armeabi-v7a`)** televisions, so keeping builds lightweight, deterministic, and reversible is a top priority.

## Development Principles

- **Native Android Views only:** Avoid heavy UI frameworks or native `.so` bloat so the R8 release APK stays pure DEX under **5 MB** (`~1.1 MB` today) and memory footprint stays minimal.
- **Test-first & strict verification:** Add or update Robolectric unit tests under `launcher/app/src/test/` for launcher changes, and update `tests/Run-ScriptTests.ps1` for PowerShell ADB tooling changes.
- **No destructive TV commands in scripts:** All ADB debloat tooling must remain strictly reversible (`pm disable-user --user 0`), enforce the protected package denylist (`Assert-SafeToDisable`), and update the generated `restore.ps1`.
- **Keep secrets & device artifacts untracked:** Never commit `*.apk`, `*.tmb` backups, `*.jks` / `*.keystore` signing keys, `launcher/local.properties`, or `backups/`.

## Local Verification Checklist

Before opening a pull request or pushing changes:

1. **Android unit tests & APK build:**
   ```powershell
   cd launcher
   .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
   ```
2. **32-bit / pure-DEX compatibility check:**
   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/verify-apk-compat.ps1 -ApkPath launcher/app/build/outputs/apk/release/app-release.apk
   ```
3. **PowerShell script test suite:**
   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests/Run-ScriptTests.ps1
   ```
4. **Live TV check (if UI/focus changed):** Verify 100% D-pad navigation, Back-button focus recovery, and clean `logcat` (`AndroidRuntime:E`) on hardware.
