# Dandroid TV — Design Document

**Date:** 2026-11-22
**Target Device:** TCL 55C645K (`V8-R51MT02-LF1V903.021315`, Android TV 11, `armv7l` / 32-bit)
**Workspace:** `c:\Users\MediaBox\Documents\Smart TV` (non-git workspace)

---

## 1. Overview & Project Sizing

**Dandroid TV** is a two-part system transformation for a UK TCL `55C645K` smart TV:
1. Safely auditing, backing up, and reversibly debloating the TV over ADB to reclaim memory and responsiveness on its 2 GB RAM hardware.
2. Building and deploying a bespoke, lightweight, Apple TV–inspired Android TV launcher (**Dandroid TV**) tailored exclusively around the owner's streaming, gaming, VPN, photo-wallpaper, and smart-home workflows.

**Sizing:** **Full Project**, designed cohesively as **two milestones** so Milestone 2 slots cleanly into Milestone 1 without rework:

- **Milestone 1 (Ships First — Separate Implementation Plan):**
  - Full pre-change backup snapshot on the workstation + automated one-command rollback script (`restore.ps1`) + TiviMate `.tmb` backup pull.
  - REA-guided live ADB audit and strictly reversible `pm disable-user --user 0` debloating + animation scale tuning (`0.5x`).
  - Core 7-app deployment and verification (keeping TiviMate intact, sideloading verified 32-bit-compatible Amazon Luna APK, configuring Surfshark Bypasser in Route-via-VPN mode for TiviMate only).
  - Custom **Dandroid TV v1** launcher APK installed and set as default Home (hybrid Logo A+B identity, Layout C Pure Aerial Dock, live VPN & LAN badges, HDMI Inputs shortcut, Settings & All-Apps overlay, and Wallpaper Picker with Static/Rotation modes + Wi-Fi QR phone uploader).
- **Milestone 2 (Follow-On Milestone — Out of Scope for M1 Implementation, Designed Separately After M1):**
  - Frosted Apple TV–style **Smart Home Control Center** slide-over drawer inside Dandroid TV for live Tapo RTSP cameras, on-demand Tado OAuth2 heating & hot water boost controls, and local LAN Tapo KLAP smart-device toggles.

---

## 2. Intent & Why

The stock TCL `55C645K` runs Google/Android TV 11 on only **2 GB of RAM**. Background TCL telemetry, promotional carousels, and the heavy stock launcher saturate available memory, causing noticeable lag across navigation and app switching.

The user wants to **retire the Windows MediaBox laptop from TV duty** (moving to a **TV-only** setup) and replace the cluttered stock experience with an impressive, ultra-fast, ad-free, Apple TV–aesthetic operating experience called **Dandroid TV**—while keeping their existing **TiviMate** IPTV setup untouched and ensuring a reliable backup-and-restore path before any system modification.

---

## 3. Target Hardware, Network & Host Constraints

### Verified Target Hardware & OS (from TV Product Information Screen & Local Network)
- **Model:** TCL `55C645K` (Model code `55C645`, Project ID `38264`, Client type `TCL-EU-RTD51M-S1`, UK model)
- **Platform / SoC:** Realtek RTD2851M (`RT51M` / `R51MT02`)
- **Firmware:** `V8-R51MT02-LF1V903.021315`, TV+ OS `V5.2.0(V8-2403290-MF1V520)`
- **OS & Kernel:** Android TV 11 (`API 30`), Linux kernel `4.14.198+ #2 SMP PREEMPT Wed May 8 12:20:08 CST 2024`
- **CPU / ABI:** 32-bit **`armv7l`** userland (`armeabi-v7a`)
- **Memory & Storage:** 2 GB RAM, 16 GB eMMC (~10–11 GB user-accessible)
- **Network:** Wired Ethernet connected at **`192.168.86.41`** (Wire MAC `08:c3:b3:5c:a7:cb`; Wireless MAC `64:57:25:7b:74:3d`)
- **Accounts & Test Hardware Ready:** Google Play Store signed in, **TiviMate Premium** active, **PXPlay** owned, **Surfshark** account ready, and a **PS5** + **Bluetooth controller** available for end-to-end Milestone 1 verification.

### Host Workstation Capabilities
- **OS & Directory:** Windows host at `c:\Users\MediaBox\Documents\Smart TV`
- **Installed Tools:** Node.js `v26.13.1`, `winget`, and **REA MCP server** (`rea-agents@6.10.1`) providing ADB and APK inspection tools (`inspect_adb_client`, `list_adb_devices`, `inspect_adb_device`, `list_adb_packages`, `list_adb_processes`, `list_adb_services`, `read_adb_setting`, `pull_adb_file`, `install_adb_package`, `capture_adb_screen`, `inspect_apk_signature`, `inspect_android_package`, `inspect_artifact`).
- **Build & Bridge Prerequisites (Installed During M1 Setup):** `adb` (Android Platform Tools), OpenJDK 17+, and Android SDK command-line tools / build tools are not yet installed on this Windows host and must be provisioned before building/deploying.

### Hard Platform Constraints
1. **Unrooted Android 11:** ADB cannot access private `/data/data/` app directories (e.g., TiviMate's internal SQLite/shared prefs). TiviMate state is preserved strictly by **never wiping, resetting, or uninstalling TiviMate**, supplemented by pulling a user-triggered `.tmb` backup file via ADB (**TiviMate Premium is confirmed active**, unlocking `Settings > General > Backup data` as a verified pre-debloat gate).
2. **No Firmware Cross-Flashing:** Must remain on the UK `V8-R51MT02` branch; flashing EU `R51MT05` firmware risks breaking UK Freeview / BBC iPlayer integration and wipes user data.
3. **DRM, UK TV & Ambient Screensaver Preservation:** Never disable Google Play Services (`com.google.android.gms`), Widevine L1 DRM components, UK broadcast/Freeview dependencies, or Google's built-in **Ambient Mode** (`Backdrop`) screensaver.
4. **32-bit `armeabi-v7a` Binary Compatibility:** Both Dandroid TV and any sideloaded APKs (specifically Amazon Luna) must run on 32-bit `armeabi-v7a` Android 11.
5. **Google Photos API Shutdown (March 31, 2025):** Google deprecated and removed `photoslibrary.readonly` and `photoslibrary.sharing`. Third-party launchers can no longer passively auto-sync Google Photos albums in the background. Addressed by keeping Google Ambient Mode for idle Google Photos slideshows AND building a local Wallpaper Picker + Wi-Fi QR phone uploader directly into Dandroid TV.
6. **TiviMate API Boundary:** TiviMate does not integrate with Android TV's Watch Next / Play Next or Home Screen Channels APIs. Therefore the home screen is intentionally an uncluttered app dock rather than content-recommendation rows.
7. **Amazon Luna Distribution:** Amazon Luna is not published on the Google TV Play Store. Source the latest official multi-architecture (`arm64-v8a + armeabi-v7a`) Fire TV / Android TV APK (`com.amazon.spiderpork`) from APKMirror and verify signature/ABI/manifest via REA (`inspect_apk_signature`, `inspect_android_package`) before installation; if Amazon's Fire TV build fails on unrooted 32-bit Android TV 11, fall back to a full-screen TV browser / WebView wrapper launching `luna.amazon.co.uk`.
8. **Tado API Rate Limit (Milestone 2 Design Constraint):** Unsubscribed Tado accounts are capped at 100 REST API calls/day (20,000/day with Auto-Assist). Milestone 2 must fetch Tado state strictly on-demand when the Smart Home drawer opens—never via background polling.

---

## 4. Goals, Non-Goals & Anti-Goals

### Milestone 1 Goals
1. **Verified Backup & One-Command Rollback:** Capture a complete pre-change snapshot on this workstation (all package states, system/secure/global settings, baseline memory usage, before-screenshots, and a user-exported TiviMate `.tmb` backup verified with SHA-256) plus an auto-generated PowerShell rollback script (`restore.ps1`).
2. **REA-Guided Audit & Reversible Debloat:** Connect to `192.168.86.41` over ADB, inspect live running processes/services/packages using REA, disable only safe TCL telemetry/promo bloat and (after Dandroid TV is verified) the stock launcher using strictly reversible `pm disable-user --user 0` (never `pm uninstall`), tune window/transition/animator scales to `0.5`, and verify measurable RAM savings.
3. **Dandroid TV v1 Launcher Live as Default Home:** Build, verify, and install a custom native Android TV launcher APK booting directly to **Dandroid TV**, featuring the approved hybrid logo, Layout C Pure Aerial Dock, live VPN & LAN status badges, HDMI Inputs shortcut, Settings & All-Apps overlay, and Wallpaper Picker (static + rotating + QR Wi-Fi phone upload).
4. **Verified 7-App & Surfshark Split-Tunnel Setup:** Ensure TiviMate (untouched), BBC iPlayer, Amazon Prime Video, YouTube *(user-swappable to SmartTube)*, PXPlay, Amazon Luna (sideloaded 32-bit-compatible APK), and Surfshark VPN are installed and accessible, with Surfshark **Bypasser** in **Route via VPN (whitelist)** mode routing **only TiviMate** through the UK VPN (everything else — BBC iPlayer, Prime Video, YouTube, PXPlay, Amazon Luna, Dandroid TV, Google Play Store, and Ambient Mode — connects direct) and **Allow LAN access** enabled.

### Milestone 2 Goals (Deferred Follow-On)
- Add the top-right `Home` chip and right-side frosted **Smart Home Control Center** slide-over drawer inside Dandroid TV: live Tapo local LAN RTSP camera previews + fullscreen view, on-demand Tado OAuth2 heating & hot water boost controls, and local LAN Tapo KLAP device toggles.

### Non-Goals
- **No PC / MediaBox HDMI Workflows:** Playnite, Steam Big Picture, and switching to the Windows laptop are excluded (TV-only setup).
- **No Kodi / Elementum Torrent Streaming on TV:** Excluded to protect 2 GB RAM stability and prevent OOM stalls.
- **No Home Assistant Server Setup:** Smart home integration (M2) talks directly to Tapo and Tado devices without requiring a separate hub.
- **No Play Next / Recommendation Poster Rows:** Intentionally omitted for maximum speed and visual calm.
- **No Rooting or Custom ROM Flashing:** Strictly unrooted ADB + APK deployment on stock UK firmware.

### Anti-Goals (Failure Conditions)
- Losing or corrupting TiviMate playlists, EPG, favourites, or login credentials.
- Breaking BBC iPlayer, Prime Video 4K HDR / Widevine L1 DRM, or TCL native HDMI/picture menus.
- Leaving the TV without a working default Home screen or without an automated one-command rollback path.
- Heavy UI animations, continuous background polling, or high-RAM bitmaps causing lag or OOM kills on 2 GB RAM.
- Any launcher interaction that requires a mouse or touch input instead of 100% crisp TV remote D-pad navigation.

---

## 5. Approaches Considered

| Approach | Summary | Trade-offs | Decision |
|---|---|---|---|
| **A: Projectivy Launcher + ADB Debloat** | Popular third-party launcher configured cleanly with translucent rows. | Very fast to set up and battle-tested, but limited branding/layout fidelity (exact tvOS Pure Aerial Dock), paywalled local wallpapers/icons, and cannot host a live VPN status pill, Wi-Fi QR phone photo uploader, or future embedded Smart Home drawer. | Not selected |
| **B: FLauncher + ADB Debloat** | Open-source ultra-minimalist Flutter grid launcher. | Tiny RAM footprint and free, but plainer card aesthetic lacking Apple TV polish, dynamic wallpaper rotation/QR upload, live VPN status, or custom smart-home integration. | Not selected |
| **C: Custom "Dandroid TV" Launcher APK + ADB Debloat** | Purpose-built native Kotlin Android TV launcher tailored around the user's 7 apps, branding, wallpapers, and future M2 Smart Home drawer. | Takes longer to build and maintain over ADB than off-the-shelf launchers, but delivers exact Apple TV Layout C polish, custom hybrid **DANDROID TV** identity, live VPN pill, Wi-Fi QR photo uploader, zero ads/paywalls, minimal tailored memory footprint, and seamless M2 extensibility. | **Selected by user** |
| **Dropped Weak Options** | Cross-flashing EU `R51MT05` firmware; Dispatch Launcher; Stock "Apps-Only" mode. | EU cross-flashing breaks UK Freeview/iPlayer and wipes data; Dispatch is subscription-gated, Plex-centric, and heavier on 2 GB RAM; Stock Apps-Only mode still carries Google bloat and cannot remove TCL telemetry or run custom features. | Rejected |

---

## 6. Decided Design Details (Milestone 1)

### 6.1 Branding & Visual Identity
- **App / OS Name:** **Dandroid TV**
- **Hybrid Logo Lockup (Logo A Mark & Palette + Logo B Typography):**
  - **Icon Mark (from Logo A):** Frosted obsidian squircle badge (`#0f172a`–`#1e293b`) with subtle specular rim, containing a geometric rounded **`D`** and inner luminous play-facet cut in electric cyan-to-indigo gradient (`#67e8f9` → `#38bdf8` → `#6366f1`).
  - **Wordmark (from Logo B):** Bold geometric uppercase **`DANDROID`** (`#f8fafc`) paired with ultra-thin **`TV`** (`#7dd3fc`) and a subtle cyan-indigo hairline accent beneath.
  - **Usage:** Launcher corner brand mark, Android TV adaptive/banner icon, and internal settings/uploader headers.

### 6.2 Home Screen Layout — Layout C ("Pure Aerial Dock")
- **Canvas:** ~80% unobstructed full-bleed wallpaper canvas (`1920×1080` max decode budget) overlaid with subtle top and bottom vertical gradient scrims so white typography and frosted pills remain readable even over bright family photos.
- **Top Bar:**
  - **Top-left:** Compact hybrid **DANDROID TV** logo lockup.
  - **Top-right:**
    - Live **VPN Status Pill** (`VPN ON` green frosted shield pill / `VPN OFF` subtle neutral pill) — clicking opens Surfshark.
    - **Network Badge** (`LAN` when Ethernet is active, `Wi-Fi` otherwise).
    - **Inputs Chip** — launches TCL's native TV Input selector (exact package/Intent resolved during the live REA/ADB audit).
    - *(Slot immediately beside `Inputs` is architecturally reserved for Milestone 2's `Home` Smart Home drawer trigger—hidden in M1 so there are zero dead buttons.)*
- **Centerpiece:** Ultra-light tvOS-style live clock (`HH:mm`), subtle uppercase date + active wallpaper mode subtitle (e.g., `SUNDAY 22 NOV · PHOTO ROTATION · 5M` or `STATIC WALLPAPER`).
- **Focused Caption Pill:** Centered subtle frosted pill immediately above the dock displaying the currently focused item's title and concise 1-line subtitle (e.g., `TiviMate · Live TV & VOD · VPN Protected`).
- **Bottom Floating Frosted Pill Dock:**
  - Translucent dark-glass capsule containing 7 rounded squircle app tiles in exact order:
    1. **TiviMate** *(with subtle emerald VPN-protected micro-dot; focused by default on launch/boot)*
    2. **BBC iPlayer**
    3. **Amazon Prime Video**
    4. **YouTube**
    5. **PXPlay**
    6. **Amazon Luna**
    7. **Surfshark** *(with subtle emerald status micro-dot when VPN is active)*
  - Subtle vertical divider
  - 2 utility squircles:
    8. **Wallpapers**
    9. **Settings**
- **Boot, Wake & Remote Navigation Behaviour:**
  - **Cold boot & Home button:** TV boots directly into **Dandroid TV** (default `HOME` activity) and pressing `Home` returns to Dandroid TV with **TiviMate** pre-focused so pressing `OK` jumps straight into Live TV.
  - **Standby wake:** Keep TCL's fast **Instant On** standby enabled so waking from sleep resumes whichever app or HDMI input was last open.
  - **100% D-pad navigable:** `Left`/`Right` traverses the dock with smooth focus lift, scale (`~1.12x`), and crisp specular white border; `Up` moves focus cleanly to the top-bar chips (`VPN`, `Inputs`); `Down`/`Back` returns focus to the dock; **Long-press `OK`** on any app icon opens a quick action dialog (**Launch** / **Android App Info** / **Uninstall** for user apps).

### 6.3 Wallpaper Picker & Wi-Fi QR Phone Uploader
Accessible from the `Wallpapers` squircle on the dock:
- **Mode Selection:** Toggle between **Static Wallpaper** and **Photo Rotation** (with selectable interval: `1m`, `5m`, `15m`, `30m`).
- **Built-In Presets:** 3 bundled lightweight dark-cinematic presets (*Dark Aurora*, *Warm Sunset Aerial*, *Deep Horizon*) usable offline immediately.
- **Custom Photo Folder & Memory Guard:** Uploaded photos are stored inside Dandroid TV's app-managed storage, automatically downsampled/decoded at `≤ 1920×1080` RGB_565/ARGB_8888 (capped to at most 2 active bitmaps during crossfade) so memory usage stays negligible on 2 GB RAM.
- **On-Demand Wi-Fi QR Phone Uploader:**
  - Selecting **Add Photos from Phone** opens an on-screen modal displaying a QR code and local URL (`http://<TV_LAN_IP>:<port>/?token=<random_token>`).
  - The embedded lightweight HTTP server **starts only while this modal is open** and shuts down immediately upon closing, binding solely to the local network interface with a random per-session token.
  - Opening the QR link on a phone serves a clean mobile-friendly page allowing multi-image uploads directly from Google Photos / phone gallery. Uploaded images appear immediately in the TV's Wallpaper Picker list, where individual photos can also be deleted via D-pad.
- **Idle Screensaver Integration:** Google's built-in **Ambient Mode** (`Backdrop`) remains enabled during debloat so the user can point the TV's idle screensaver at their Google Photos albums natively.

### 6.4 Settings & All-Apps Overlay
Accessible from the `Settings` squircle on the dock:
- **All Apps Grid:** Clean scrollable D-pad grid listing every launchable Android TV / sideloaded app installed on the device (e.g., Google Play Store, Downloader, File Manager, TCL utilities) so nothing is hidden or unreachable even with a strict 7-app home dock.
- **Quick Shortcuts:** Direct buttons for **Android System Settings**, **TV HDMI Inputs**, **Wallpaper & QR Upload**, and **Manage Default Launcher**.
- **System Diagnostics Tile:** Read-only snapshot showing free/total RAM, wired/wireless IP, active VPN status, and Dandroid TV build version.

### 6.5 Live Audit, Backup/Rollback & Debloat Procedure
1. **ADB Connection & REA Audit:**
   - Enable Developer Options & Network/USB Debugging on the TV, connect from the workstation via `adb connect 192.168.86.41:5555`, and verify device identity via REA `inspect_adb_device`.
   - Use REA (`list_adb_packages`, `list_adb_processes`, `list_adb_services`, `read_adb_setting`) to build an exact inventory of installed packages, active RAM consumers, animation scales, and the exact TCL HDMI Input activity/package on `V8-R51MT02`.
2. **Pre-Change Snapshot & Rollback Script:**
   - Save complete baseline outputs under `c:\Users\MediaBox\Documents\Smart TV\backups\<timestamp>\`:
     - Enabled/disabled package lists, full settings dump (`system`, `secure`, `global`), baseline `dumpsys meminfo`, and before-screenshots (`capture_adb_screen`).
     - **TiviMate Premium** is active, so `Settings > General > Backup data` (`.tmb` export) is confirmed available; user triggers export inside TiviMate, workstation pulls the `.tmb` file via ADB (`pull_adb_file`) and records its SHA-256 hash.
   - Generate `restore.ps1` in the backup folder to re-enable every disabled package, reset animation scales, and restore default launcher state in one command.
3. **Safe Sequencing (Zero Brick / Zero Unusable-TV Risk):**
   - Step A: Install and launch **Dandroid TV v1** while the stock launcher is still active; verify dock launches, D-pad navigation, Settings/All-Apps, and `Inputs`.
   - Step B: Set **Dandroid TV** as the default `HOME` launcher and verify `Home` button behaviour.
   - Step C: Only after confirming Dandroid TV handles `Home` reliably, run strictly reversible `pm disable-user --user 0 <pkg>` against vetted TCL bloat/telemetry and the stock launcher (explicitly excluding GMS, Widevine DRM, Freeview/UK TV services, Ambient Mode, and all user-desired apps), and set `window_animation_scale`, `transition_animation_scale`, and `animator_duration_scale` to `0.5`.
4. **Core Apps & Surfshark Split-Tunnel Verification:**
   - Install any missing Play Store apps (`PXPlay`, `Surfshark`, `BBC iPlayer`, `Prime Video`, `YouTube`) via the signed-in Google Play Store.
   - Source the latest official multi-arch (`arm64-v8a + armeabi-v7a`) Amazon Luna APK (`com.amazon.spiderpork`) from APKMirror, verify signature & ABI with REA (`inspect_apk_signature`, `inspect_android_package`) before sideloading via `install_adb_package` (falling back to a full-screen `luna.amazon.co.uk` WebView/browser launch if the Fire TV APK fails on 32-bit Android TV 11).
   - Configure Surfshark Bypasser in **Route via VPN** mode for **TiviMate only** + enable **Allow LAN access**, and verify the Wi-Fi QR photo uploader remains reachable from a phone while Surfshark is connected.
   - Run end-to-end verification across all 7 apps (including TiviMate playback over VPN, BBC iPlayer/Prime/YouTube direct, PXPlay streaming from the LAN PS5 with Bluetooth controller, and Amazon Luna with Bluetooth controller), plus after-screenshots and post-debloat `dumpsys meminfo` comparison.

---

## 7. Milestone 2 Interface Reservation (Summary Only)

Milestone 2 will receive its own dedicated design pass and implementation plan after Milestone 1 is running on the TV. Milestone 1 reserves:
- A clean top-right chip slot adjacent to `Inputs` for the **Home** trigger button (kept hidden in M1).
- Modular overlay container architecture in the launcher's main Activity so the **Smart Home Control Center** right-hand frosted drawer (`~38%` screen width) can slide over the blurred home canvas without blocking dock state.
- Planned M2 capabilities: local LAN Tapo camera RTSP streaming (Media3/ExoPlayer), on-demand Tado OAuth2 heating & hot water boost (no background polling), and local LAN Tapo KLAP device toggles.

---

## 8. Calls Made by the Agent (For Your Review)

These architectural and UX calls were made within your stated preferences and should be checked when reviewing this document:

1. **Native Kotlin + Android Views/XML (No Compose):** Chosen over Jetpack Compose or cross-platform frameworks to keep APK size tiny (<5 MB), avoid extra runtime/recomposition overhead, and maintain ~<25 MB RSS on 2 GB RAM (`minSdk = 28`, `targetSdk = 34`, pure DEX running natively on 32-bit `armeabi-v7a`).
2. **Standard YouTube on the Dock:** Selected the existing **YouTube** app as the default tile on the dock rather than sideloading SmartTube (trivially swappable later if you prefer ad-free SmartTube).
3. **VPN Badge Shows `VPN ON` / `VPN OFF` Locally:** Reads Android's `ConnectivityManager` (`NetworkCapabilities.TRANSPORT_VPN`) directly with zero external network calls, rather than pinging external GeoIP services to display an exit country code.
4. **Hide `Home` Smart-Home Chip in Milestone 1:** Kept out of the M1 top bar so there is no non-functional button on screen until Milestone 2 lands.
5. **Custom Vector Icons for the 7 Dock Apps:** The 7 curated dock squircles use crisp bundled vector icons matching the approved mockup; all other apps in the **Settings → All Apps** overlay render their standard Android launcher icons.
6. **Spec Path:** Saved at `c:\Users\MediaBox\Documents\Smart TV\docs\superpowers\specs\2026-11-22-dandroid-tv-design.md` (not git-committed yet because the workspace is not a git repository).
7. **Surfshark Allow LAN Access:** Keep Surfshark's LAN-access toggle enabled alongside Route-via-VPN mode so local phone-to-TV uploads (M1 QR uploader) and local Tapo LAN control (M2) are never blocked while VPN is connected.
8. **Amazon Luna APK Sourcing & Web Fallback:** Source the latest official multi-arch (`armeabi-v7a`) Fire TV APK (`com.amazon.spiderpork`) from APKMirror and verify its signature/ABI with REA before sideloading; if the Fire TV build fails on unrooted 32-bit Android TV 11, fall back to a full-screen TV browser/WebView launch of `luna.amazon.co.uk` rather than dropping the dock tile.

---

## 9. Left to the Builder

When planning and implementing Milestone 1, the builder settles:
- Exact Gradle project layout, package name (e.g., `com.dandroid.tv`), and Android Studio / SDK CLI build scripts on Windows (including installing OpenJDK 17, Android SDK CLI tools, and ADB).
- Choice of minimal embedded HTTP server + QR bitmap generator libraries (or pure Kotlin lightweight implementations) for the on-demand photo uploader.
- Exact image downsampling, LRU/double-buffer crossfade mechanics, and SharedPreferences/JSON persistence schema for wallpaper settings.
- Exact TCL `V8-R51MT02` bloat package disable list and exact TCL HDMI Input `Intent`/component name, determined only from the live REA/ADB inspection of `192.168.86.41` and reviewed against the safety preservation rules in Section 3.
