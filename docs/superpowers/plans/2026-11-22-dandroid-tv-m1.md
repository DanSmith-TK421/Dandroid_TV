# Dandroid TV Milestone 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Safely back up and reversibly debloat the UK TCL `55C645K` (`192.168.86.41`) over ADB, deploy a custom native Kotlin Apple TV–style launcher (`Dandroid TV v1`) with Layout C Pure Aerial Dock, live VPN badge, and Wi-Fi QR photo uploader, and verify all 7 core apps with Surfshark Route-via-VPN for TiviMate only.

**Architecture:** Three clean subsystems: (1) PowerShell ADB backup, rollback, and denylist-enforced debloat scripts paired with REA MCP live device inspection, (2) a pure-Kotlin Android Views launcher (`com.dandroid.tv`) backed by `AppCatalogRepository`, `NetworkStatusMonitor`, `WallpaperStore`, and `PhotoUploadServer`, and (3) safe staged deployment where `Dandroid TV` is verified as default `HOME` before disabling bloat or the stock launcher.

**Tech Stack:** Windows PowerShell, Android Platform Tools (`adb`), REA MCP (`rea-agents@6.10.1`), OpenJDK 17 (`EclipseAdoptium.Temurin.17.JDK`), Android SDK 34 (`build-tools;34.0.0`), Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21, AndroidX Core `1.13.1` + AppCompat `1.7.0` (Views/XML, no Compose), ZXing Core `3.5.3`, NanoHTTPD `2.3.1`, JUnit `4.13.2` + Robolectric `4.13`.

**Spec:** `docs/superpowers/specs/2026-11-22-dandroid-tv-design.md`

---

## Global Constraints

- Target TV: UK TCL `55C645K`, `V8-R51MT02-LF1V903.021315`, Android TV 11 (`API 30`), 32-bit `armv7l` (`armeabi-v7a`), 2 GB RAM, 16 GB eMMC, wired Ethernet `192.168.86.41` (Wire MAC `08:c3:b3:5c:a7:cb`).
- Unrooted Android 11; never flash EU `R51MT05` firmware; never wipe or uninstall TiviMate (`ar.tvplayer.tv`); pull TiviMate Premium `.tmb` backup before changing anything.
- Debloat strictly via reversible `pm disable-user --user 0` (never `pm uninstall` system packages); never disable `com.google.android.gms`, Widevine DRM, UK Freeview/broadcast packages, Ambient Mode (`Backdrop`), TiviMate, Surfshark, `com.dandroid.tv`, or any core dock app.
- Native Kotlin + Android Views/XML (no Compose), `minSdk = 28`, `targetSdk = 34`, pure DEX (zero 64-bit-only `.so` native libs), target `< 5 MB` APK and `< 25 MB` RSS.
- Brand: `Dandroid TV`; hybrid Logo A mark/palette (`#67e8f9` → `#38bdf8` → `#6366f1` squircle `D` with play facet) + Logo B typography (bold `DANDROID` `#f8fafc` + ultra-thin `TV` `#7dd3fc`).
- Dock order: `TiviMate` (pre-focused default, emerald VPN micro-dot), `BBC iPlayer`, `Prime Video`, `YouTube`, `PXPlay`, `Amazon Luna`, `Surfshark` (emerald dot) | divider | `Wallpapers`, `Settings`. Top bar: hybrid logo left; `VPN ON`/`VPN OFF` (local `ConnectivityManager`), `LAN`/`Wi-Fi`, `Inputs` right; M2 `Home` slot `GONE` in M1.
- Cold boot & `Home` key land on `Dandroid TV` (TiviMate focused); TCL `Instant On` stays enabled so standby wake resumes last open app/input.
- Wallpaper guard: decoded bitmaps `<= 1920x1080`, max 2 active bitmaps during crossfade; 3 presets (*Dark Aurora*, *Warm Sunset Aerial*, *Deep Horizon*); Rotation intervals `1m`, `5m`, `15m`, `30m`; QR uploader binds LAN IP only while modal is open with per-session token and stops on close.
- Surfshark Bypasser: **Route via VPN (whitelist)** mode for **TiviMate only** + **Allow LAN access** enabled.
- Amazon Luna (`com.amazon.spiderpork`): source multi-arch (`arm64-v8a + armeabi-v7a`) Fire TV APK from APKMirror, inspect signature/ABI via REA before install; fall back to full-screen `luna.amazon.co.uk` WebView (`LunaFallbackActivity`) if Fire TV APK fails on 32-bit Android TV 11.

---

## Review Focus

1. **Debloat denylist breach:** Passing any protected package (`com.google.android.gms`, Widevine/DRM, Freeview/UK TV, `backdrop`, TiviMate, Surfshark, `com.dandroid.tv`, or any core app) into `tv-debloat.ps1` must throw before any ADB command runs. *(Pinned in Task 2.)*
2. **VPN `tun0` IP leaking into QR Uploader URL:** When Surfshark is active, `NetworkStatusMonitor.getLocalIpv4()` must prefer physical RFC1918 LAN interfaces (`eth0`/`wlan0`) over `tun0`/`ppp0` so the QR URL points to `192.168.x.x`. *(Pinned in Task 4.)*
3. **Oversized, invalid, or path-traversal photo uploads:** Uploading `> 20 MB` payloads, non-image bytes/MIME, bad/missing session tokens, or `../../evil.jpg` filenames to `PhotoUploadServer` must return `401`/`400`/`413`, save under UUID filenames inside app storage, and decode via `inJustDecodeBounds` + `inSampleSize` `<= 1920x1080`. *(Pinned in Tasks 4 & 5.)*
4. **Missing or alternate TV package names on dock launch:** Pressing OK on an uninstalled or UK-variant package must never crash `MainActivity`; `AppCatalogRepository` resolves ordered candidate IDs (verified in Task 3), routes Luna to `LunaFallbackActivity` when enabled, or shows a toast + Play Store deep link. *(Pinned in Tasks 4 & 6.)*
5. **Leaked upload server / rotation timers / trapped D-pad focus on lifecycle transitions:** Dismissing overlays or entering `onStop()` must stop `PhotoUploadServer`, pause rotation timers, and return D-pad focus cleanly to the dock instead of a `GONE` view. *(Pinned in Tasks 5, 6 & 7.)*

---

## File Structure

```text
Smart TV/
├── .gitignore
├── docs/superpowers/
│   ├── specs/2026-11-22-dandroid-tv-design.md
│   └── plans/
│       ├── 2026-11-22-dandroid-tv-m1.md
│       ├── tv-audit-findings.md              # Task 3 live REA/ADB package & intent inventory
│       └── 2026-11-22-dandroid-tv-m1-verification.md
├── scripts/
│   ├── tv-common.ps1                         # Protected denylist & restore script generator
│   ├── tv-backup-and-audit.ps1               # Baseline dumps + TiviMate checksum + restore.ps1
│   ├── tv-debloat.ps1                        # Reversible pm disable-user + animation scale 0.5
│   └── verify-apk-compat.ps1                 # Checks APK size < 5 MB & 32-bit compatibility
├── tests/
│   └── Run-ScriptTests.ps1                   # Pure PowerShell unit tests for scripts/
└── launcher/                                 # Android Gradle project (com.dandroid.tv)
    ├── gradlew.bat / settings.gradle.kts / build.gradle.kts
    ├── gradle/wrapper/gradle-wrapper.properties
    └── app/
        ├── build.gradle.kts
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml
            │   ├── kotlin/com/dandroid/tv/
            │   │   ├── model/{DockAppSpec.kt,WallpaperConfig.kt}
            │   │   ├── data/{AppCatalogRepository.kt,NetworkStatusMonitor.kt,WallpaperStore.kt}
            │   │   ├── upload/{QrCodeRenderer.kt,PhotoUploadServer.kt}
            │   │   └── ui/{MainActivity.kt,LunaFallbackActivity.kt,DockController.kt,WallpaperController.kt,WallpaperOverlayView.kt,SettingsOverlayView.kt}
            │   └── res/{drawable,layout,values,xml}/...
            └── test/kotlin/com/dandroid/tv/...
```

---

### Task 1: Host Toolchain Setup & Git Initialization

**Files:**
- Create: `.gitignore`

**Interfaces:**
- Produces: Host `java` (Temurin JDK 17), `git`, `adb`, `ANDROID_HOME=C:\android-sdk` (`platforms;android-34`, `build-tools;34.0.0`), and git repository root.

- [ ] **Step 1: Install OpenJDK 17 and Git via winget**

Run:
```powershell
winget install --id EclipseAdoptium.Temurin.17.JDK --exact --accept-package-agreements --accept-source-agreements
winget install --id Git.Git --exact --accept-package-agreements --accept-source-agreements
```
Expected: Both exit `0`; opening a refreshed PATH reports `openjdk version "17.` and `git version 2.`.

- [ ] **Step 2: Download and install Android SDK CLI tools, Platform Tools (ADB), and API 34**

Run:
```powershell
New-Item -ItemType Directory -Force -Path "C:\android-sdk\cmdline-tools" | Out-Null
Invoke-WebRequest -Uri "https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip" -OutFile "$env:TEMP\cmdtools.zip"
Expand-Archive "$env:TEMP\cmdtools.zip" -DestinationPath "$env:TEMP\cmdtools-unpack" -Force
Move-Item "$env:TEMP\cmdtools-unpack\cmdline-tools" "C:\android-sdk\cmdline-tools\latest" -Force
Remove-Item "$env:TEMP\cmdtools.zip", "$env:TEMP\cmdtools-unpack" -Recurse -Force
[Environment]::SetEnvironmentVariable("ANDROID_HOME", "C:\android-sdk", "User")
$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
foreach ($p in @("C:\android-sdk\platform-tools", "C:\android-sdk\cmdline-tools\latest\bin")) {
  if ($userPath -notlike "*$p*") { $userPath = "$userPath;$p" }
}
[Environment]::SetEnvironmentVariable("Path", $userPath.TrimStart(';'), "User")
$env:ANDROID_HOME = "C:\android-sdk"
$env:Path = "$env:Path;C:\android-sdk\platform-tools;C:\android-sdk\cmdline-tools\latest\bin"
"y`ny`ny`ny`ny`ny`n" | sdkmanager.bat --sdk_root=C:\android-sdk --licenses
sdkmanager.bat --sdk_root=C:\android-sdk "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```
Expected: `adb version` prints `Android Debug Bridge version` and `sdkmanager.bat --list_installed` lists `platform-tools`, `platforms;android-34`, `build-tools;34.0.0`.

- [ ] **Step 3: Verify REA ADB client discovery**

Run REA MCP tool `inspect_adb_client` with `{}` (or set `REA_ADB_PATH=C:\android-sdk\platform-tools\adb.exe` in `~/.gemini/config/mcp_config.json` and restart client if MCP inherits stale PATH).
Expected: `inspect_adb_client` returns `adb` executable path and version cleanly.

- [ ] **Step 4: Initialize Git repository and `.gitignore`**

Create `.gitignore`:
```gitignore
backups/
.superpowers/
launcher/.gradle/
launcher/**/build/
launcher/local.properties
launcher/keystore/
*.tmb
*.apk
```
Run:
```powershell
git init
git add .gitignore docs/superpowers/
git commit -m "chore: initialize workspace and commit Dandroid TV spec and M1 plan"
```
Expected: `git status` clean except untracked/ignored runtime artifacts.

---

### Task 2: Backup, Rollback & Safe Debloat Scripts (TDD)

**Files:**
- Create: `scripts/tv-common.ps1`
- Create: `scripts/tv-backup-and-audit.ps1`
- Create: `scripts/tv-debloat.ps1`
- Create: `scripts/verify-apk-compat.ps1`
- Test: `tests/Run-ScriptTests.ps1`

**Interfaces:**
- Produces (`scripts/tv-common.ps1`):
  - `Get-ProtectedPackagePatterns` -> `[string[]]`
  - `Test-SafeToDisable([string]$PackageName, [string[]]$ExtraProtected = @())` -> `[bool]`
  - `Assert-SafeToDisable([string[]]$Packages, [string[]]$ExtraProtected = @())` (throws `[InvalidOperationException]` on violation)
  - `New-RestoreScriptContent([string[]]$DisabledPackages, [hashtable]$OriginalScales, [string]$PreviousHomeActivity)` -> `[string]`
- Produces (`scripts/tv-backup-and-audit.ps1`): parameters `([string]$Serial, [string]$BackupRoot = "backups")` -> captures packages, settings, `dumpsys meminfo`, `default-home.txt`, generates `restore.ps1`.
- Produces (`scripts/tv-debloat.ps1`): parameters `([string]$Serial, [string]$PackagesFile, [string]$BackupDir, [switch]$DryRun)`.
- Produces (`scripts/verify-apk-compat.ps1`): parameters `([string]$ApkPath, [int]$MaxSizeBytes = 5242880)`.

- [ ] **Step 1: Write failing PowerShell tests in `tests/Run-ScriptTests.ps1`**

Include assertions pinning **Review Focus #1** and rollback generation:
- `Test-DenylistRejectsProtectedPackages`: `Test-SafeToDisable` returns `$false` for `com.google.android.gms`, `com.google.android.backdrop`, `com.google.android.gsf`, `com.android.vending`, `ar.tvplayer.tv`, `com.surfshark.vpnclient.android`, `com.dandroid.tv`, `com.tcl.tv` (Freeview/live TV), and any package matching `widevine`, `drm`, `freeview`; `Assert-SafeToDisable @("com.tcl.promo", "com.google.android.gms")` throws `[InvalidOperationException]`.
- `Test-DenylistAllowsBloatCandidates`: `Test-SafeToDisable` returns `$true` for `com.tcl.ocean.instructions`, `com.tcl.exhibit`, `com.tcl.appmarket2`.
- `Test-RestoreScriptContainsAllReversals`: `New-RestoreScriptContent` emits `pm enable --user 0` for each package, `cmd package set-home-activity` for `$PreviousHomeActivity`, and `settings put global` for `1.0` animation scales.
- `Test-DebloatDryRunDoesNotInvokeAdb`: invoking `tv-debloat.ps1 -DryRun` against a test package list exits `0` without calling `adb`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests/Run-ScriptTests.ps1`
Expected: FAIL (missing `scripts/tv-common.ps1`).

- [ ] **Step 3: Implement `scripts/tv-common.ps1`, `scripts/tv-backup-and-audit.ps1`, `scripts/tv-debloat.ps1`, and `scripts/verify-apk-compat.ps1`**

- `tv-common.ps1`: implement regex + exact denylist covering `com.google.android.gms`, `com.google.android.gsf`, `com.android.vending`, `backdrop`, `widevine|drm`, `freeview|dvb|hbbtv`, `ar.tvplayer.tv`, `surfshark`, `iplayer`, `amazonvideo`, `youtube|smarttube`, `psplay|pxplay`, `spiderpork`, `com.dandroid.tv`, input method (`ime|gboard`), `android.ext.services`, `com.android.tv.settings`.
- `tv-backup-and-audit.ps1`: runs read-only ADB queries (`pm list packages -e`, `pm list packages -d`, `settings list system/secure/global`, `dumpsys meminfo`, `cmd shortcut/package resolve-activity` for `CATEGORY_HOME`) and writes timestamped folder + `restore.ps1`.
- `tv-debloat.ps1`: reads non-comment lines from `$PackagesFile`, calls `Assert-SafeToDisable`, logs plan in `-DryRun`, otherwise runs `adb -s $Serial shell pm disable-user --user 0 <pkg>`, sets animation scales (`window_animation_scale`, `transition_animation_scale`, `animator_duration_scale`) to `0.5`, and appends disabled packages to `$BackupDir\restore.ps1`.
- `verify-apk-compat.ps1`: opens APK with `[System.IO.Compression.ZipFile]::OpenRead($ApkPath)`, fails if file size `> $MaxSizeBytes`, missing `AndroidManifest.xml`, or any entry starts with `lib/arm64-v8a/` or `lib/x86_64/` without `lib/armeabi-v7a/`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests/Run-ScriptTests.ps1`
Expected: PASS (`All 4 tests passed`).

- [ ] **Step 5: Commit scripts and tests**

Run:
```powershell
git add scripts/ tests/
git commit -m "feat: add ADB backup, rollback, APK compat, and denylist-guarded debloat scripts"
```

---

### Task 3: Live TCL `55C645K` ADB Connection, REA Audit & Pre-Change Backup Snapshot *(Hardware Gate)*

**Files:**
- Create: `docs/superpowers/plans/tv-audit-findings.md`
- Create: `docs/superpowers/plans/bloat-candidates.txt`

**Interfaces:**
- Consumes: `scripts/tv-backup-and-audit.ps1`
- Produces: `docs/superpowers/plans/tv-audit-findings.md` (exact package IDs for the 7 core apps, stock launcher, Ambient Mode `Backdrop`, TCL HDMI Input Intent/component, baseline RAM stats) + `docs/superpowers/plans/bloat-candidates.txt` + local `backups/<timestamp>/` snapshot + SHA-256-verified TiviMate `.tmb` backup.

- [ ] **Step 1: Guide user to enable Developer Options & connect ADB**

Ask the user to enable **Settings > System > About > Android TV OS Build (7 clicks) > Developer options > USB/Network debugging**, then run:
```powershell
adb connect 192.168.86.41:5555
```
Ask user to tick *Always allow from this computer* and select **Allow** on the TV screen. Verify via REA `list_adb_devices` and `inspect_adb_device` (`serial: "192.168.86.41:5555"`).
Expected: Device model `55C645K` (`TCL-EU-RTD51M-S1`), Android 11 (`SDK 30`), `armeabi-v7a`.

- [ ] **Step 2: Capture full baseline backup & REA live inspection**

Run:
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-backup-and-audit.ps1 -Serial 192.168.86.41:5555
```
Also call REA tools on `192.168.86.41:5555`: `list_adb_packages` (`scope: "all"`), `list_adb_processes`, `list_adb_services`, `read_adb_setting` (`window_animation_scale`, `transition_animation_scale`, `animator_duration_scale`), and `capture_adb_screen` (baseline before-screenshot saved into `backups/<timestamp>/before-home.png`).

- [ ] **Step 3: Export and pull TiviMate Premium `.tmb` backup**

Ask user to trigger `TiviMate > Settings > General > Backup data` on the TV and note the saved path (or find newest `*.tmb` via `list_adb_directory`). Pull it via REA `pull_adb_file` into `backups/<timestamp>/` and verify non-zero size + SHA-256 digest in `backups/<timestamp>/tivimate-backup.sha256`.

- [ ] **Step 4: Write `docs/superpowers/plans/tv-audit-findings.md` and `bloat-candidates.txt`, then commit**

Document:
1. Exact installed package names (or mark `[not-installed]`) for: TiviMate, BBC iPlayer, Prime Video, YouTube, PXPlay, Amazon Luna, Surfshark.
2. Exact stock launcher package/activity, Ambient Mode package, and exact TCL HDMI Input chooser `ComponentName` / `Intent` action discovered via `pm query-activities` / `dumpsys package`.
3. Curated, non-core TCL telemetry/promo bloat packages written one-per-line into `docs/superpowers/plans/bloat-candidates.txt` and validated via `Assert-SafeToDisable`.
4. Baseline `dumpsys meminfo` free/used RAM totals and exact `backups/<timestamp>/` path.

Run:
```powershell
git add docs/superpowers/plans/tv-audit-findings.md docs/superpowers/plans/bloat-candidates.txt
git commit -m "docs: record live TCL 55C645K REA audit findings and bloat candidates"
```
*(Verify `backups/` stays untracked via `.gitignore`.)*

---

### Task 4: Android TV Project Scaffold, Models & Core Data Layer (TDD)

**Files:**
- Create: `launcher/settings.gradle.kts`, `launcher/build.gradle.kts`, `launcher/gradle.properties`, `launcher/gradle/wrapper/gradle-wrapper.properties`, `launcher/gradlew.bat`, `launcher/gradle/wrapper/gradle-wrapper.jar`, `launcher/app/build.gradle.kts`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/model/DockAppSpec.kt`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/model/WallpaperConfig.kt`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/data/AppCatalogRepository.kt`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/data/NetworkStatusMonitor.kt`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/data/WallpaperStore.kt`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/data/AppCatalogRepositoryTest.kt`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/data/NetworkStatusMonitorTest.kt`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/data/WallpaperStoreTest.kt`

**Interfaces:**
- Consumes: Package IDs & TCL HDMI Input Intent from `docs/superpowers/plans/tv-audit-findings.md`.
- Produces (`model/DockAppSpec.kt`): `DockItemId`, `DockAppSpec`, `InstalledApp`.
- Produces (`model/WallpaperConfig.kt`): `WallpaperMode`, `RotationInterval`, `BuiltinPreset`, `WallpaperConfig`, `UploadedPhoto`.
- Produces (`data/AppCatalogRepository.kt`):
  - `sealed class LaunchTarget { PackageIntent(packageName, intent); WebFallback(url); MissingApp(primaryPackageId) }`
  - `fun dockApps(): List<DockAppSpec>`
  - `fun resolveLaunchTarget(spec: DockAppSpec): LaunchTarget`
  - `fun resolveTvInputsIntent(preferredComponent: String): Intent?`
  - `fun listAllLaunchableApps(): List<InstalledApp>`
- Produces (`data/NetworkStatusMonitor.kt`):
  - `enum class NetworkTransport { ETHERNET, WIFI, NONE }`
  - `data class NetworkState(val vpnActive: Boolean, val transport: NetworkTransport, val lanIpv4: String?)`
  - `fun currentState(): NetworkState`, `fun getLocalIpv4(): String?`, `fun registerListener((NetworkState) -> Unit)`, `fun unregisterListener()`
- Produces (`data/WallpaperStore.kt`):
  - `fun getConfig(): WallpaperConfig`, `fun saveConfig(config: WallpaperConfig)`
  - `fun listUploadedPhotos(): List<UploadedPhoto>`, `fun importPhoto(bytes: ByteArray): Result<UploadedPhoto>`, `fun deletePhoto(photoId: String): Boolean`
  - `fun decodeSampledBitmap(file: File, maxWidth: Int = 1920, maxHeight: Int = 1080): Bitmap?`

- [ ] **Step 1: Scaffold Gradle 8.9 wrapper + `launcher/app/build.gradle.kts`**

Configure `applicationId = "com.dandroid.tv"`, `minSdk = 28`, `targetSdk = 34`, `compileSdk = 34`, `viewBinding = true`, Kotlin `2.0.21`, AGP `8.7.3`, `androidx.core:core-ktx:1.13.1`, `androidx.appcompat:appcompat:1.7.0`, `com.google.zxing:core:3.5.3`, `org.nanohttpd:nanohttpd:2.3.1`, test deps `junit:junit:4.13.2`, `org.robolectric:robolectric:4.13`, `testOptions.unitTests.isIncludeAndroidResources = true`. Bootstrap `gradle-wrapper.jar` via system Gradle or Gradle wrapper download.

- [ ] **Step 2: Write failing unit tests for `AppCatalogRepository`, `NetworkStatusMonitor`, and `WallpaperStore`**

Pin **Review Focus #2, #3 (decode guard), and #4**:
- `AppCatalogRepositoryTest`:
  - `dockApps_returnsExactNineItemsInSpecOrder`: asserts `TIVIMATE, IPLAYER, PRIME, YOUTUBE, PXPLAY, LUNA, SURFSHARK, WALLPAPERS, SETTINGS`.
  - `resolveLaunchTarget_returnsPackageIntentWhenInstalled` & `resolveLaunchTarget_returnsMissingAppWithoutThrowingWhenAbsent`.
  - `resolveLaunchTarget_routesLunaToWebFallbackWhenEnabled`: asserts `LaunchTarget.WebFallback("https://luna.amazon.co.uk")`.
  - `listAllLaunchableApps_excludesSelfPackageAndSortsAlphabetically`.
- `NetworkStatusMonitorTest`:
  - `getLocalIpv4_prefersPhysicalLanOverTun0`: supplies simulated `tun0` (`10.14.0.2`) and `eth0` (`192.168.86.41`) addresses; asserts `192.168.86.41` returned (**Review Focus #2**).
- `WallpaperStoreTest`:
  - `importPhoto_rejectsNonImageBytesAndGeneratesUuidFilename`: invalid bytes return failure; valid PNG bytes save as `<uuid>.img` inside `photosDir`.
  - `decodeSampledBitmap_downsamplesOversizedImageBelow1920x1080`: creates 3840x2160 test bitmap bytes, decodes via `decodeSampledBitmap`, asserts `width <= 1920 && height <= 1080` (**Review Focus #3**).
  - `configRoundTrip_persistsModeIntervalAndPreset`.

- [ ] **Step 3: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest` (inside `launcher/`)
Expected: FAIL (unimplemented classes).

- [ ] **Step 4: Implement models and data layer classes**

Seed `AppCatalogRepository` candidate lists with the exact package IDs and TCL HDMI Input component discovered in `docs/superpowers/plans/tv-audit-findings.md`. Implement `NetworkStatusMonitor` filtering out `tun*`, `ppp*`, `wg*`, loopback, and link-local addresses in `getLocalIpv4()`. Implement `WallpaperStore` using `BitmapFactory.Options` `inJustDecodeBounds` + power-of-two `inSampleSize` + JPEG/PNG magic header validation.

- [ ] **Step 5: Run tests to verify they pass**

Run: `.\gradlew.bat :app:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 6: Commit scaffold, models, and data layer**

Run:
```powershell
git add launcher/
git commit -m "feat: scaffold Dandroid TV launcher and implement core data layer"
```

---

### Task 5: On-Demand Wi-Fi QR Photo Upload Server & QR Renderer (TDD)

**Files:**
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/upload/QrCodeRenderer.kt`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/upload/PhotoUploadServer.kt`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/upload/PhotoUploadServerTest.kt`

**Interfaces:**
- Consumes: `WallpaperStore` (`importPhoto(bytes: ByteArray)`).
- Produces (`upload/QrCodeRenderer.kt`): `object QrCodeRenderer { fun render(content: String, sizePx: Int = 512): Bitmap }`.
- Produces (`upload/PhotoUploadServer.kt`):
  - `fun startSession(): String` (returns `http://<hostAddress>:<boundPort>/?token=<token>`)
  - `fun stopSession()`
  - `fun isRunning(): Boolean`
  - `val activeToken: String?`
  - `val boundPort: Int`

- [ ] **Step 1: Write failing tests in `PhotoUploadServerTest.kt`**

Pin **Review Focus #3 and #5**:
- `qrCodeRenderer_producesSquareBitmapForUploadUrl`: asserts `bitmap.width == 256 && bitmap.height == 256`.
- `getRoot_rejectsMissingOrWrongTokenWith401` and `getRoot_servesUploadFormWithValidToken`.
- `postUpload_rejectsBadToken401_rejectsTraversalAndNonImage400_rejectsOver20Mb413`.
- `postUpload_validPngStoresUuidFileInWallpaperStoreAndTriggersCallback`: verifies client filename `../../evil.png` never escapes `photosDir` and stored file exists with UUID name.
- `stopSession_closesSocketImmediatelyAndMarksNotRunning`: asserts `isRunning() == false` and subsequent TCP connect refuses.

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.dandroid.tv.upload.*"`
Expected: FAIL.

- [ ] **Step 3: Implement `QrCodeRenderer` and `PhotoUploadServer`**

Use ZXing `QRCodeWriter` for crisp high-contrast QR rendering. Subclass `NanoHTTPD` in `PhotoUploadServer` with `SecureRandom` 16-byte hex token per `startSession()`, enforce 20 MiB content-length/body cap before allocating full byte arrays, ignore client filenames in favor of `WallpaperStore.importPhoto()`, and bind cleanly to `0` if `preferredPort` is busy (`8080` default).

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.dandroid.tv.upload.*"`
Expected: PASS.

- [ ] **Step 5: Commit upload server and QR renderer**

Run:
```powershell
git add launcher/app/src/main/kotlin/com/dandroid/tv/upload/ launcher/app/src/test/kotlin/com/dandroid/tv/upload/
git commit -m "feat: add on-demand Wi-Fi QR photo upload server and QR renderer"
```

---

### Task 6: Visual Assets, Pure Aerial Dock UI, `MainActivity` & Luna WebView Fallback (TDD)

**Files:**
- Create: `launcher/app/src/main/AndroidManifest.xml`
- Create: `launcher/app/src/main/res/drawable/` (`ic_dandroid_mark.xml`, `ic_dock_{tivimate,iplayer,prime,youtube,pxplay,luna,surfshark,wallpapers,settings}.xml`, `tv_banner.xml`, `bg_dock_glass.xml`, `bg_chip_glass.xml`, `bg_squircle_focus.xml`, `wp_{aurora,sunset,horizon}.xml`)
- Create: `launcher/app/src/main/res/layout/` (`activity_main.xml`, `item_dock_app.xml`, `activity_luna_fallback.xml`)
- Create: `launcher/app/src/main/res/values/{colors.xml,styles.xml,strings.xml}`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/ui/{WallpaperController.kt,DockController.kt,LunaFallbackActivity.kt,MainActivity.kt}`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/ui/{DockControllerTest.kt,MainActivityTest.kt}`

**Interfaces:**
- Consumes: `AppCatalogRepository`, `NetworkStatusMonitor`, `WallpaperStore`.
- Produces (`ui/WallpaperController.kt`): `fun applyConfig(config: WallpaperConfig)`, `fun startRotation()`, `fun stopRotation()`.
- Produces (`ui/DockController.kt`): `fun bind(apps: List<DockAppSpec>, vpnActive: Boolean)`, `fun focusDefault(): Boolean`, `fun updateVpnIndicator(vpnActive: Boolean)`.
- Produces (`ui/LunaFallbackActivity.kt`): launches `https://luna.amazon.co.uk` in full-screen hardware-accelerated `WebView` supporting `KEYCODE_BACK` & gamepad input.
- Produces (`ui/MainActivity.kt`): Layout C Pure Aerial Dock Home activity with `focusDefault()` on cold start / `onNewIntent` `HOME`.

- [ ] **Step 1: Write failing UI unit tests in `DockControllerTest.kt` and `MainActivityTest.kt`**

Pin **Review Focus #4 and #5**:
- `DockControllerTest`:
  - `bind_renders7AppsDividerAnd2Utilities_focusesTivimateByDefault`
  - `updateVpnIndicator_togglesEmeraldDotVisibility`
- `MainActivityTest` (Robolectric):
  - `onCreate_showsHybridBrandingVpnPillInputsChipAndHidesM2HomeSlot` (`R.id.homeChipSlot.visibility == View.GONE`)
  - `missingAppLaunch_showsToastWithoutCrashing` (**Review Focus #4**)
  - `onStop_pausesWallpaperRotationAndClosesActiveOverlays` (**Review Focus #5**)

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.dandroid.tv.ui.*"`
Expected: FAIL.

- [ ] **Step 3: Create vector assets, Layout C XML, `AndroidManifest.xml`, and UI controllers**

- `AndroidManifest.xml`: declare `CATEGORY_HOME`, `CATEGORY_DEFAULT`, `CATEGORY_LEANBACK_LAUNCHER`, `android:banner="@drawable/tv_banner"`, `launchMode="singleTask"`, `touchscreen required="false"`, `android.software.leanback required="false"`, `INTERNET`, `ACCESS_NETWORK_STATE`, `QUERY_ALL_PACKAGES`.
- `activity_main.xml`: double-buffered `ImageView` wallpaper canvas + vertical gradient contrast scrim (`#85060911` → `#1f060911` → `#ad060911`), top bar (`ic_dandroid_mark` + `DANDROID` bold / `TV` thin `#7dd3fc` left; `vpnPill`, `networkChip`, `inputsChip`, `GONE` `homeChipSlot` right), centered `TextClock` (`HH:mm`, light weight) + mode/date line, caption pill, centered frosted dock.
- Wire `DockController` `onItemLongPress` to a D-pad quick-action dialog (**Launch** / **Android App Info** / **Uninstall** for user apps), ensure `onCreate` & `onNewIntent` (when `CATEGORY_HOME` fires) focus TiviMate cleanly without overriding normal `onResume` on `Instant On` wake, and configure `LunaFallbackActivity` WebView with JavaScript, DOM storage, and hardware acceleration enabled.

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat :app:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit Pure Aerial Dock UI**

Run:
```powershell
git add launcher/app/
git commit -m "feat: implement Dandroid TV Layout C home screen, assets, and Luna fallback"
```

---

### Task 7: Wallpaper Picker Overlay, QR Upload Modal, Settings/All-Apps Overlay & APK Build Verification (TDD)

**Files:**
- Create: `launcher/app/src/main/res/layout/{overlay_wallpapers.xml,overlay_settings.xml}`
- Create: `launcher/app/src/main/kotlin/com/dandroid/tv/ui/{WallpaperOverlayView.kt,SettingsOverlayView.kt}`
- Modify: `launcher/app/src/main/kotlin/com/dandroid/tv/ui/MainActivity.kt`
- Modify: `launcher/app/src/main/res/layout/activity_main.xml`
- Test: `launcher/app/src/test/kotlin/com/dandroid/tv/ui/OverlaysTest.kt`

**Interfaces:**
- Consumes: `WallpaperStore`, `PhotoUploadServer`, `QrCodeRenderer`, `AppCatalogRepository`, `NetworkStatusMonitor`.
- Produces (`ui/WallpaperOverlayView.kt`): `fun open(store: WallpaperStore, networkMonitor: NetworkStatusMonitor, onConfigChanged: (WallpaperConfig) -> Unit, onClose: () -> Unit)`, `fun close()`.
- Produces (`ui/SettingsOverlayView.kt`): `fun open(catalog: AppCatalogRepository, networkMonitor: NetworkStatusMonitor, inputsComponent: String, onOpenWallpapers: () -> Unit, onLaunchApp: (InstalledApp) -> Unit, onClose: () -> Unit)`, `fun close()`.

- [ ] **Step 1: Write failing tests in `OverlaysTest.kt`**

Pin **Review Focus #5**:
- `wallpaperOverlay_qrModalStartsPhotoUploadServerOnOpenAndStopsOnClose`
- `settingsOverlay_listsInstalledAppsAndDisplaysSystemDiagnostics`
- `closingOverlay_returnsDpadFocusToDockWithoutTrappingFocusInGoneView`

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.dandroid.tv.ui.OverlaysTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `WallpaperOverlayView`, `SettingsOverlayView`, and wire into `MainActivity`**

- `WallpaperOverlayView`: Static/Rotation toggle, `1m`/`5m`/`15m`/`30m` interval chips, 3 presets + uploaded photo thumbnails (with D-pad delete), and **Add Photos from Phone** QR modal (owns `PhotoUploadServer` lifecycle strictly inside modal open/dismiss and Activity `onStop`).
- `SettingsOverlayView`: D-pad scrollable **All Apps** grid (standard Android launcher icons), **Android System Settings**, **TV HDMI Inputs**, **Wallpaper Settings**, **Manage Default Launcher**, and live RAM / LAN IP / VPN / version diagnostics.
- Wire dock `WALLPAPERS` and `SETTINGS` actions + `Back` key handling in `MainActivity`.

- [ ] **Step 4: Build APK and run unit tests + compatibility checks**

Run:
```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ..\scripts\verify-apk-compat.ps1 -ApkPath app\build\outputs\apk\debug\app-debug.apk
```
Also inspect `app-debug.apk` with REA `inspect_artifact` and `inspect_android_package` to confirm `< 5 MB` size, `CATEGORY_HOME` intent filter, and zero incompatible native `.so` binaries.

- [ ] **Step 5: Commit overlays and verified build**

Run:
```powershell
git add launcher/app/
git commit -m "feat: add wallpaper picker, QR phone upload modal, and Settings/All-Apps overlay"
```

---

### Task 8: Safe Staged TV Deployment, Default Home Switch & Reversible Debloat

**Files:**
- Modify: `docs/superpowers/plans/tv-audit-findings.md` (record confirmed safe disable list)

**Interfaces:**
- Consumes: `launcher/app/build/outputs/apk/debug/app-debug.apk`, `scripts/tv-debloat.ps1`, `docs/superpowers/plans/bloat-candidates.txt`, and `backups/<timestamp>/restore.ps1` (path recorded in `tv-audit-findings.md`).

- [ ] **Step 1: Install and test Dandroid TV while stock launcher is still active**

Install `app-debug.apk` using REA `install_adb_package` (`serial: "192.168.86.41:5555"`, `replace: true`). Launch `com.dandroid.tv/.ui.MainActivity` via `adb shell am start` and test on the TV with the user: D-pad across all 7 tiles, `Inputs` chip, `Wallpapers` + QR upload from a phone, and `Settings → All Apps`.

- [ ] **Step 2: Set Dandroid TV as default `HOME` activity**

Run `adb -s 192.168.86.41:5555 shell cmd package set-home-activity com.dandroid.tv/.ui.MainActivity` (or select Dandroid TV → *Always* on TV Home prompt) and press the remote `Home` button to confirm Dandroid TV launches with TiviMate focused.

- [ ] **Step 3: Review `bloat-candidates.txt` with user and run reversible debloat**

Review `docs/superpowers/plans/bloat-candidates.txt` with the user (confirming zero protected packages). Using the backup directory path recorded in `docs/superpowers/plans/tv-audit-findings.md`, run `-DryRun` first, then apply:
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-debloat.ps1 -Serial 192.168.86.41:5555 -PackagesFile docs/superpowers/plans/bloat-candidates.txt -BackupDir <backup_dir_from_audit> -DryRun
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-debloat.ps1 -Serial 192.168.86.41:5555 -PackagesFile docs/superpowers/plans/bloat-candidates.txt -BackupDir <backup_dir_from_audit>
```
Verify `restore.ps1` inside `<backup_dir_from_audit>` now contains every disabled package, and reboot the TV to verify cold boot lands directly on Dandroid TV (with `Instant On` standby still resuming the last open app).

---

### Task 9: Core 7 Apps, REA-Verified Amazon Luna, Surfshark Route-via-VPN & End-to-End Verification

**Files:**
- Create: `docs/superpowers/plans/2026-11-22-dandroid-tv-m1-verification.md`

**Interfaces:**
- Consumes: Installed `com.dandroid.tv` + debloated TV at `192.168.86.41:5555`.
- Produces: Verified 7-app + VPN setup and `docs/superpowers/plans/2026-11-22-dandroid-tv-m1-verification.md`.

- [ ] **Step 1: Provision missing Play Store apps (`PXPlay`, `Surfshark`, `BBC iPlayer`, `Prime Video`, `YouTube`)**

For any core app missing from Task 3's audit, install via the TV's signed-in Google Play Store (easily reachable from **Settings → All Apps**).

- [ ] **Step 2: Verify and sideload Amazon Luna (`com.amazon.spiderpork`) or activate WebView fallback**

Download the latest multi-arch (`arm64-v8a + armeabi-v7a`) Fire TV / Android TV APK (`com.amazon.spiderpork`) from APKMirror. Inspect locally using REA `inspect_apk_signature` and `inspect_android_package` before installing via REA `install_adb_package`. Test launch with a Bluetooth controller on the TV; if the Fire TV APK fails on unrooted Android TV 11, enable `LunaFallbackActivity` (`luna.amazon.co.uk`) for the Luna tile, rebuild, and reinstall.

- [ ] **Step 3: Configure Surfshark Route-via-VPN & Allow LAN Access**

Sign into Surfshark on the TV, connect to UK, open **Settings > Bypasser**, set mode to **Route via VPN (whitelist)** and select **only TiviMate**, and enable **Allow LAN access**. Confirm Dandroid TV's top-right badge switches live to green `VPN ON`.

- [ ] **Step 4: Run complete end-to-end verification & record results**

Run and verify every check, saving outputs and before/after comparison into `docs/superpowers/plans/2026-11-22-dandroid-tv-m1-verification.md`:
1. Post-debloat `dumpsys meminfo` vs Task 3 baseline + `adb shell dumpsys meminfo com.dandroid.tv` (`< 25 MB` PSS/RSS).
2. Capture after-screenshots via REA `capture_adb_screen` (home screen + wallpaper picker/QR modal + Settings/All-Apps).
3. Functional checks with user:
   - TiviMate streams cleanly (existing playlists intact, routed over UK VPN).
   - BBC iPlayer, Prime Video (4K HDR), and YouTube stream directly without VPN blocks.
   - PXPlay connects to LAN PS5 with Bluetooth controller; Amazon Luna launches with Bluetooth controller.
   - Phone scans QR code over Wi-Fi and uploads a photo while Surfshark VPN is active; photo rotates/displays on home screen.
   - Cold boot & `Home` button land on Dandroid TV (TiviMate focused); `Instant On` standby wake resumes the last open app.
4. Commit `docs/superpowers/plans/2026-11-22-dandroid-tv-m1-verification.md` (and any Luna fallback config update).

---

## Self-Review

- **Spec coverage:** Every section in `2026-11-22-dandroid-tv-design.md` maps directly to Tasks 1–9 (host setup, backup/rollback + `.tmb`, REA audit + reversible debloat + `0.5` animations, hybrid logo + Layout C + live `VPN ON`/`LAN`/`Inputs`, Wallpaper Picker + 3 presets + QR phone uploader + Ambient Mode preserved, Settings/All-Apps overlay, core 7 apps + REA-checked Luna + Surfshark Route-via-VPN + Allow LAN, cold boot vs `Instant On`).
- **Type & signature consistency:** Verified `Test-SafeToDisable`, `Assert-SafeToDisable`, `New-RestoreScriptContent`, `DockAppSpec`, `WallpaperConfig`, `AppCatalogRepository` (`LaunchTarget`), `NetworkStatusMonitor` (`NetworkState`), `WallpaperStore`, `QrCodeRenderer`, `PhotoUploadServer` (`startSession`/`stopSession`), `WallpaperController`, `DockController`, `WallpaperOverlayView`, `SettingsOverlayView`, and `LunaFallbackActivity` match identically across every task.
- **Review Focus coverage:** All 5 edge cases are explicitly tested in Tasks 2, 4, 5, 6, and 7.
