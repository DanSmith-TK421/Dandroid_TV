# Dandroid TV

[![Android CI](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml/badge.svg)](https://github.com/DanSmith-TK421/Dandroid_TV/actions/workflows/ci.yml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)
![Android TV](https://img.shields.io/badge/Android%20TV-API%2028--34-3DDC84?logo=android&logoColor=white)
![APK Size](https://img.shields.io/badge/R8%20APK-3.00%20MB-38BDF8)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

A fast, bloat-free, Apple tvOS–inspired native Android TV launcher, smart-home control center, and safe ADB debloat toolkit purpose-built for **TCL 55C645K / 75C645K** TVs (`V8-R51MT02`, Android TV 11 / 32-bit `armv7l` / 2 GB RAM) and compatible Android TV devices.

---

## Screenshots

| Home Screen · Weather · Prism Focus | Unified 6-Column App Drawer | Floating tvOS Left Sidebar |
| :---: | :---: | :---: |
| ![Dandroid TV Home](docs/screenshots/home.png) | ![Dandroid TV App Drawer](docs/screenshots/drawer.png) | ![Dandroid TV Quick Sidebar](docs/screenshots/sidebar.png) |

*Note: Screenshots above show the Milestone 1 dark baseline UI prior to the multi-palette themes, compact indoor/outdoor weather pill, custom Amazon Luna / PXPlay dock artwork, and Smart Home / Heating / Cameras overlays.*

---

## Key Features

- **Pure Aerial Dock, Compact Weather/Indoor Pill & Adaptive Themes:** Unobstructed full-bleed wallpaper canvas, centered ultra-light clock + date, compact frosted weather pill combining **outdoor** Open-Meteo icon, temperature, and hourly **rain chance %** alongside optional **indoor room temperature** from Tado (15-minute awake-only weather cache, configurable via **Settings → Weather Location**); minimalist frosted platinum **DANDROID TV** lockup; top-right live `HEATING ON` / `HOT WATER ON` / `HEATING OFF` pill (when Tado is linked), `VPN ON` / `VPN OFF` pill, **Smart Home**, native TCL **Inputs**, and **Settings** chips; plus three built-in palettes (**Sunbank Navy & Gold**, **Apollo Crimson & Cream Light**, **Sonata Coral & Charcoal Dark**) with **Auto** day/night switching (`07:00–18:59` Apollo Light, `19:00–06:59` Sonata Dark).
- **Luminous Prism Focus Outline & Unified 6-Column Dock / App Drawer:** Stateful `PrismFocusRingDrawable` (`1.09×` scale & lift) across identical `16:9` `126dp × 72dp` landscape cards in both the 6-tile frosted Dock and 6-column sliding App Drawer, with Leanback banners preferred, custom artwork for **Amazon Luna** and **PXPlay**, system-stub filtering, ITVX / Channel 4 wrapper deduplication, clean vertical edge clipping below the dock pill, **Live D-pad Move Mode**, and long-press pin/swap/reorder menus (**Settings → Reset Tile Order**).
- **Global Floating Quick Sidebar & TCL Remote Shortcuts:** Translucent Apple tvOS–style left sidebar (`QuickSidebarView`) with **HDMI Inputs**, **Smart Devices**, **Heating**, **Cameras**, **Wallpapers**, **Surfshark VPN**, **Ambient Mode**, **Settings & Stats**, and up to 5 persisted **Recent Apps**. Powered by `RemoteShortcutAccessibilityService` + `GlobalSidebarOverlayController`, the Quick Sidebar and every secondary overlay (Smart Devices, Heating, Cameras, Wallpapers, Settings) can float directly over any active foreground TV app via `TYPE_ACCESSIBILITY_OVERLAY`, mapped to spare TCL RC833 buttons (`4020` → TiviMate, `4137` → floating Quick Sidebar) while automatically suspending key filtering inside Android TV Settings, Bluetooth pairing dialogs, permission installers, and Amazon Luna.
- **Local Tapo Cameras, H200 Hub Streaming, Baby Watch & Doorbell Auto-PiP:** Adaptive Cameras overlay supporting local LAN RTSP cameras (e.g., Tapo C211), Tapo H200 Hub port 8800 AES-128-CBC MPEG-TS streams (e.g., Tapo C400 & D230 doorbell) via custom Media3 `TapoStreamDataSource` with H.264 AUD detection, read-only LAN discovery (`TapoLanScanner`: RTSP 554, H200 443/8800, UDP 20002), Phone QR setup (`CameraSetupServer`), fullscreen live viewer (`CameraViewerActivity`), and non-focusable **resizable Floating Picture-in-Picture** (`CameraPipService`) over active TV apps with live **G.711 audio** (`RtspG711AudioEngine`). Includes side-by-side **Baby Watch** (ONVIF motion port 2020 + G.711 cry/sound auto-PiP with link diagnostics) and **Doorbell Ring Auto-PiP** (UDP 20005 listener for D230/H200).
- **Direct Local Tapo Smart Plugs & Lights (TPAP SPAKE2+):** Adaptive 2/3-column Smart Devices overlay with live ON summary highlights, instant power toggle, and `-20%` / `+20%` bulb dimming over local LAN HTTP using a pure-Kotlin TPAP (`SPAKE2+` / `AES-128-CCM`) client (`TapoTpapClient` + `TpapCrypto`) — no cloud dependency or Home Assistant required.
- **Tado Heating & Hot Water Control:** Pure-Kotlin Tado V3/V3+ REST API client (`TadoClient`) using phone QR **OAuth2 Device Code Grant** (no TV password typing) and quota-conscious single-call zone polling with rate-limit cooldown handling. Features a responsive non-scrolling multi-zone room temperature grid (`-0.5°` / `+0.5°`, Off, Resume Schedule), domestic **Hot Water** 30-minute boost/off control, per-TV room selection for the Home indoor temperature readout, and accurate boiler state logic (`HEATING ON` requires hot water + active zone heat demand).
- **TV-Tuned Amazon Luna WebView Runner:** Hardware-accelerated `LunaFallbackActivity` + `LunaWebConfig` built on `androidx.webkit` supporting **Smart TV 10-ft UI** (LG webOS metadata + `localStorage` sync, default), **Desktop Chrome**, **Samsung Smart TV (Tizen)**, and **Desktop Linux Chrome** display modes. Includes clean non-`wv` User-Agent & UA Client Hints, trusted-origin Widevine DRM (`RESOURCE_PROTECTED_MEDIA_ID`) permission handling, HTML5 Fullscreen custom-view support, TV remote D-pad/Enter/Back-to-Escape DOM key bridging, `navigator.getGamepads()` normalization for 4-axis+ Android Bluetooth controllers, and `MENU` / long-press `Back` options + error recovery overlay.
- **On-Demand Wi-Fi QR Phone Photo Uploader & Wallpapers:** Embedded NanoHTTPD + ZXing server (`PhotoUploadServer`) running strictly while the QR modal is open with an ephemeral per-session token, downsampling uploads to `<= 1920×1080` alongside 3 offline aerial presets (*Dark Aurora*, *Warm Sunset Aerial*, *Deep Horizon*) and timed rotation (`1m`–`30m`).
- **2×2 Live Hardware & Settings Dashboard:** Displays RAM & `%` bar, launcher PSS/Private Dirty footprint, ZRAM swap, internal storage & wallpaper disk usage, LAN IPv4 / VPN status, CPU cores/load, uptime, installed app count, and quick actions (Wallpapers, Theme Palette, Weather Location, Android Settings, TV Inputs, Default Launcher, Refresh Stats, Reset Tile Order).
- **Safe Reversible Debloat & One-Command Rollback:** PowerShell ADB suite enforcing a protected-package denylist (`Assert-SafeToDisable`), reversible `pm disable-user --user 0`, `0.5×` animation scale tuning, and exact per-TV `restore.ps1` rollback generation.

---

## Repository Structure

```text
├── launcher/                  # Native Kotlin / Android Views launcher APK (com.dandroid.tv)
│   ├── app/src/main/          # 56 Kotlin files (ui/, camera/, smarthome/, tado/, remote/, data/, model/, upload/) + XML/res
│   └── app/src/test/          # 23 Robolectric/JUnit unit test suites (116 tests)
├── scripts/                   # PowerShell ADB backup, audit, denylist-guarded debloat, and APK compat checks
│   ├── tv-common.ps1
│   ├── tv-backup-and-audit.ps1
│   ├── tv-debloat.ps1
│   └── verify-apk-compat.ps1
├── tests/
│   └── Run-ScriptTests.ps1    # 8 PowerShell unit tests covering denylist safety & rollback generation
├── docs/
│   ├── screenshots/           # Baseline Showcase captures (Home, App Drawer, Quick Sidebar)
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

### 2. Build Signed R8 Release APK (~3.00 MB Pure DEX)
Generate a local untracked signing keystore once under `launcher/keystore/` (gitignored):
```powershell
New-Item -ItemType Directory -Force launcher\keystore | Out-Null
keytool -genkeypair -v -keystore launcher\keystore\dandroid-release.jks -alias dandroid -keyalg RSA -keysize 2048 -validity 10000
```
Then build and verify 32-bit `armeabi-v7a` / pure-DEX compatibility (`< 5 MB`, now bundling Media3 ExoPlayer + RTSP and AndroidX WebKit with zero native `.so` libraries):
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

### Optional TV Permissions (Floating PiP & Global Remote Shortcuts)
- **Floating Camera PiP / Baby Watch / Doorbell Auto-PiP** (`SYSTEM_ALERT_WINDOW`):
  ```powershell
  adb -s <TV_IP>:5555 shell appops set com.dandroid.tv SYSTEM_ALERT_WINDOW allow
  ```
- **Global Floating Quick Sidebar & TCL RC833 Remote Shortcuts:** Enable **Dandroid TV Remote Shortcuts** under Android TV `Settings → Device Preferences → Accessibility`.

To **fully roll back** all disabled packages, animation scales, and the stock default `HOME` launcher:
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File backups\<timestamp>\restore.ps1 -Serial <TV_IP>:5555
```

---

## Roadmap

- **Milestone 1 (Complete):** Pure Aerial Dock launcher, Open-Meteo weather widget, Prism focus outline, unified 6-column Dock & sliding App Drawer with Live Move Mode, floating Quick Sidebar, QR photo uploader, 2×2 hardware telemetry, and safe reversible ADB debloat across TCL 55C645K & 75C645K.
- **Milestone 2 (Complete):** Smart Home Control Center (Cameras, Smart Devices, and Heating overlays), local Tapo RTSP & H200 Hub MPEG-TS camera streaming, resizable Floating PiP with G.711 audio, Baby Watch & D230 Doorbell Ring auto-PiP, direct Tapo TPAP (SPAKE2+) plug/bulb control, Tado V3/V3+ OAuth2 Device Code heating & hot-water integration, global floating overlays over active apps with TCL RC833 remote shortcuts, Sunbank/Apollo/Sonata Auto day/night themes, compact indoor/outdoor weather pill, and upgraded Amazon Luna WebView runner.

---

## License

Released under the [MIT License](LICENSE).
