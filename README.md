# Dandroid TV

[![Android CI](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml/badge.svg)](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)
![Android TV](https://img.shields.io/badge/Android%20TV-API%2028--34-3DDC84?logo=android&logoColor=white)
![APK Size](https://img.shields.io/badge/R8%20APK-1.17%20MB-38BDF8)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

A fast, bloat-free, Apple tvOS–inspired native Android TV launcher and safe ADB debloat toolkit purpose-built for **TCL 55C645K / 75C645K** TVs (`V8-R51MT02`, Android TV 11 / 32-bit `armv7l` / 2 GB RAM) and compatible Android TV devices.

---

## Screenshots

| Home Screen · Weather · Prism Focus | Unified 6-Column App Drawer | Floating tvOS Left Sidebar |
| :---: | :---: | :---: |
| ![Dandroid TV Home](docs/screenshots/home.png) | ![Dandroid TV App Drawer](docs/screenshots/drawer.png) | ![Dandroid TV Quick Sidebar](docs/screenshots/sidebar.png) |

---

## Key Features

- **Pure Aerial Dock Layout & Live Weather:** Unobstructed full-bleed wallpaper canvas, centered ultra-light clock + date, frosted Open-Meteo weather pill (15-minute awake-only cache, configurable per-TV via **Settings → Weather Location**), top-left Prism Glass **DANDROID TV** lockup, and top-right live `VPN ON`/`VPN OFF`, `LAN`/`Wi-Fi`, native TCL **Inputs**, and **Settings** chips.
- **Luminous Prism Gradient Focus Outline:** Stateful custom `PrismFocusRingDrawable` renders a diagonal cyan-to-indigo gradient border paired with a dark inner contrast hairline (`1.09×` scale & lift), keeping focus unmistakable even on bright white banners like TiviMate, YouTube, Netflix, and Play Store.
- **Customizable 6-Tile Frosted Dock & Aligned App Drawer:** Dock and 6-column App Drawer share identical `16:9` `126dp × 72dp` landscape cards with `22dp` horizontal negative space and `14–16dp` vertical breathing room, Leanback banners preferred, automatic system-stub filtering, and Freeview ITVX / Channel 4 duplicate wrapper deduplication. Scrolled rows clip cleanly below the dock pill with subtle vertical edge fade, and **Live D-pad Move Mode** + long-press menus let you pin, swap, or reorder tiles anytime (**Settings → Reset Tile Order** restores defaults).
- **Apple tvOS–Style Floating Left Sidebar:** Frosted translucent slide-out sidebar (`QuickSidebarView`) triggered from **DANDROID TV** or **Left** on column 0, housing quick controls (**HDMI Inputs**, **Wallpapers & QR**, **Surfshark VPN**, **Ambient Mode**, **Settings & Stats**) alongside up to 5 persisted **Recent Apps**.
- **On-Demand Wi-Fi QR Phone Photo Uploader:** Embedded NanoHTTPD + ZXing server that runs **strictly while the QR modal is open**, secures uploads with an ephemeral per-session token, downsamples photos to `<= 1920x1080` max two active bitmaps, and works alongside 3 offline aerial presets (*Dark Aurora*, *Warm Sunset Aerial*, *Deep Horizon*) and timed rotation (`1m`–`30m`).
- **2×2 Live Hardware & Settings Dashboard:** Displays used/free/total RAM & `%` bar, Dandroid TV PSS/Private Dirty footprint, ZRAM swap, internal storage usage, active wallpaper disk stats, live LAN IPv4 / VPN tunnel status, CPU cores, uptime, installed app count, and direct shortcuts.
- **Safe Reversible Debloat & One-Command Rollback:** PowerShell ADB suite enforces a strict protected-package denylist (protecting GMS, Play Store, Widevine DRM, UK Freeview, Backdrop Ambient Mode, `com.tcl.tv`, IMEs, and core apps), uses strictly reversible `pm disable-user --user 0`, sets animation scales to `0.5`, and maintains an exact per-TV `restore.ps1` rollback script.

---

## Repository Structure

```text
├── launcher/                  # Native Kotlin / Android Views launcher APK (com.dandroid.tv)
│   ├── app/src/main/          # Activities, custom Prism/Weather UI, data stores, NanoHTTPD/ZXing upload, XML/vectors
│   └── app/src/test/          # 14 Robolectric/JUnit unit test suites (57 tests)
├── scripts/                   # PowerShell ADB backup, audit, denylist-guarded debloat, and APK compat checks
│   ├── tv-common.ps1
│   ├── tv-backup-and-audit.ps1
│   ├── tv-debloat.ps1
│   └── verify-apk-compat.ps1
├── tests/
│   └── Run-ScriptTests.ps1    # 8 PowerShell unit tests covering denylist safety & rollback generation
├── docs/
│   ├── screenshots/           # Clean Showcase captures (Home, App Drawer, Quick Sidebar)
│   └── superpowers/           # Architecture spec, M1 implementation plan, live audit & bloat list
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

### 2. Build Signed R8 Release APK (~1.17 MB Pure DEX)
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

- **Milestone 1 (Complete):** Native Pure Aerial Dock launcher, Open-Meteo weather widget, Prism gradient focus outline, unified 6-column customizable Dock & sliding App Drawer with Live Move Mode, floating Apple tvOS Left Sidebar, on-demand QR photo uploader, expanded 2×2 hardware telemetry, and safe reversible ADB debloat across TCL 55C645K & 75C645K.
- **Milestone 2 (Next):** Smart Home slide-over panel + Tapo D230 doorbell video ring notifications, Tapo C400 / C211 live camera / PiP streaming over local LAN, Tapo smart plugs/bulbs/switches control, and on-demand Tado heating/hot-water controls (`homeChipSlot` reserved in `activity_main.xml`).

---

## License

Released under the [MIT License](LICENSE).
