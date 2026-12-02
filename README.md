# Dandroid TV

[![Android CI](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml/badge.svg)](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)
![Android TV](https://img.shields.io/badge/Android%20TV-API%2028--34-3DDC84?logo=android&logoColor=white)
![APK Size](https://img.shields.io/badge/R8%20APK-1.15%20MB-38BDF8)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

A fast, bloat-free, Apple tvOS–inspired native Android TV launcher and safe ADB debloat toolkit purpose-built for the **TCL 55C645K** (`V8-R51MT02`, Android TV 11 / 32-bit `armv7l` / 2 GB RAM) and compatible Android TV devices.

---

## Key Features

- **Pure Aerial Dock Layout:** Unobstructed full-bleed wallpaper canvas, centered ultra-light clock + date, top-left Prism Glass **DANDROID TV** lockup (click or press **Left** from column 0 to open the floating sidebar), and top-right live `VPN ON`/`VPN OFF`, `LAN`/`Wi-Fi`, native TCL **Inputs**, and **Settings** chips.
- **Customizable 6-Tile Frosted Dock & Aligned App Drawer:** Dock and 6-column App Drawer share identical `16:9` `126dp × 72dp` landscape tiles with `22dp` horizontal negative space and `14dp` vertical breathing room (`1.08×` focus zoom, Leanback banners preferred, system-stub filtering and Freeview ITVX deduplication). Row 0 peeks cleanly beneath the dock and slides up on **Down**; dock apps (defaulting to `TiviMate`, `BBC iPlayer`, `Prime Video`, `YouTube`, `PXPlay`, and `Amazon Luna` with automatic native/`https://luna.amazon.co.uk` WebView fallback) omit labels inside the frosted dock pill and include **Live D-pad Move Mode** plus long-press menus to reorder, pin, swap dock slots, or remove tiles (with **Reset Tile Order** in Settings).
- **Apple tvOS–Style Floating Left Sidebar:** Frosted translucent slide-out sidebar (`QuickSidebarView`) with quick controls (**HDMI Inputs**, **Wallpapers & QR**, **Surfshark VPN**, **Ambient Mode**, **Settings & Stats**) and up to 5 persisted **Recent Apps**.
- **On-Demand Wi-Fi QR Phone Photo Uploader:** Embedded NanoHTTPD + ZXing server that runs **strictly while the QR modal is open**, secures uploads with an ephemeral per-session token, downsamples photos to `<= 1920x1080` max two active bitmaps, and works offline alongside offline aerial presets (*Dark Aurora*, *Warm Sunset Aerial*, *Deep Horizon*) and timed rotation (`1m`–`30m`).
- **2×2 Live Hardware & Settings Dashboard:** Displays used/free/total RAM & `%` bar, Dandroid TV PSS/Private Dirty footprint, ZRAM swap, internal storage usage, active wallpaper disk stats, live LAN IPv4 / VPN tunnel status, CPU cores, uptime, installed app count, plus shortcuts to **Wallpapers & QR Upload**, **Reset Tile Order**, **Android System Settings**, **HDMI Inputs**, and **Default Launcher**.
- **Safe Reversible Debloat & One-Command Rollback:** PowerShell ADB suite enforces a strict protected-package denylist (protecting GMS, Play Store, Widevine DRM, UK Freeview, Backdrop Ambient Mode, `com.tcl.tv`, IMEs, and core apps), uses reversible `pm disable-user --user 0`, sets animation scales to `0.5`, and maintains an exact `backups/<timestamp>/restore.ps1` script.

---

## Repository Structure

```text
├── launcher/                  # Native Kotlin / Android Views launcher APK (com.dandroid.tv)
│   ├── app/src/main/          # Activities, UI controllers, data repositories, NanoHTTPD/ZXing upload, XML/vectors
│   └── app/src/test/          # 12 Robolectric/JUnit unit test suites (54 tests)
├── scripts/                   # PowerShell ADB backup, audit, denylist-guarded debloat, and APK compat checks
│   ├── tv-common.ps1
│   ├── tv-backup-and-audit.ps1
│   ├── tv-debloat.ps1
│   └── verify-apk-compat.ps1
├── tests/
│   └── Run-ScriptTests.ps1    # 8 PowerShell unit tests covering denylist safety & rollback generation
├── docs/superpowers/          # Approved architecture spec, M1 implementation plan, live audit & bloat list
└── .github/workflows/ci.yml   # GitHub Actions CI for Gradle tests/build + PowerShell safety suite
```

---

## Build & Test

### Prerequisites
- **JDK 17** (Temurin / OpenJDK 17)
- **Android SDK** (`compileSdk 34`, `build-tools;34.0.0`, `platform-tools` / `adb`)
- **PowerShell 5.1+** (Windows) for ADB backup/debloat tooling

### 1. Run Tests & Build Debug APK
```powershell
cd launcher
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Run PowerShell safety & rollback tests from the repository root:
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests/Run-ScriptTests.ps1
```

### 2. Build Signed R8 Release APK (~1.15 MB Pure DEX)
Generate a local untracked signing keystore once under `launcher/keystore/` (gitignored):
```powershell
New-Item -ItemType Directory -Force launcher\keystore | Out-Null
keytool -genkeypair -v -keystore launcher\keystore\dandroid-release.jks -alias dandroid -keyalg RSA -keysize 2048 -validity 10000
```
Then build and verify 32-bit `armeabi-v7a` / pure-DEX compatibility (`< 5 MB`):
```powershell
cd launcher
.\gradlew.bat :app:assembleRelease
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ..\scripts\verify-apk-compat.ps1 -ApkPath app\build\outputs\apk\release\app-release.apk
```

---

## Safe TCL Android TV Deployment & Rollback

Always take a baseline snapshot (including your TiviMate `.tmb` backup) before changing TV state:
```powershell
# 1. Pre-change snapshot & read-only package/memory backup
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-backup-and-audit.ps1 -Serial <TV_IP>:5555

# 2. Install & test Dandroid TV alongside stock launcher first
adb -s <TV_IP>:5555 install -r launcher/app/build/outputs/apk/release/app-release.apk
adb -s <TV_IP>:5555 shell am start -n com.dandroid.tv/.ui.MainActivity

# 3. Preview reversible debloat (-DryRun), then apply
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-debloat.ps1 -Serial <TV_IP>:5555 -PackagesFile docs/superpowers/plans/bloat-candidates.txt -BackupDir backups\<timestamp> -DryRun
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/tv-debloat.ps1 -Serial <TV_IP>:5555 -PackagesFile docs/superpowers/plans/bloat-candidates.txt -BackupDir backups\<timestamp>
```

To **fully roll back** all disabled packages, animation scales, and the stock default `HOME` launcher:
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File backups\<timestamp>\restore.ps1 -Serial <TV_IP>:5555
```

---

## Roadmap

- **Milestone 1 (Active):** Native Pure Aerial Dock launcher, unified 6-column customizable Dock & sliding App Drawer with Live Move Mode, floating Apple tvOS Left Sidebar, on-demand QR photo uploader, expanded 2×2 hardware telemetry, safe reversible ADB debloat (`~123 MB` bloat daemons + `~100 MB` launcher PSS saved on TCL 55C645K), and per-app TiviMate split-tunnel VPN setup.
- **Milestone 2 (Planned):** Frosted Smart Home slide-over panel with local LAN **Tapo** RTSP camera tiles/device controls and **Tado** heating/hot-water controls (`homeChipSlot` reserved in `activity_main.xml`).

---

## License

Released under the [MIT License](LICENSE).
