# TCL 55C645K Live ADB & REA Audit Findings (Read-Only Baseline)

**Audit Date:** 2026-11-22  
**Target Serial:** `192.168.86.41:5555` (wired Ethernet; Wire MAC `08:c3:b3:5c:a7:cb`)  
**TV Operation Mode:** Strictly read-only (`pm`, `settings`, `dumpsys`, `cmd package`, `pull`, `exec-out screencap`). Zero state mutations performed.  
**REA MCP Note:** `rea` MCP `inspect_adb_device` returned `capability_unavailable` (`adb` not on MCP server's pre-install `PATH`); all audit facts below were captured directly via `C:\android-sdk\platform-tools\adb.exe` without editing `mcp_config.json`.

---

## 1. Device Hardware, OS & Baseline Backup Verification

| Property | Observed Value |
|---|---|
| Model (`ro.product.model`) | `Smart TV Pro` (retail `TCL 55C645K`) |
| Device / Product | `BeyondTV4` / `BeyondTV6` |
| Firmware | `V8-R51MT02-LF1V903.021315` (`RP1A.200622.001 release-keys`) |
| Android Version / API | Android TV `11` (`SDK 30`) |
| CPU ABI List | `armeabi-v7a,armeabi` (32-bit `armv7l`) |
| Total RAM | `2,097,152 KB` (2 GB) + `1,048,572 KB` ZRAM swap |
| Internal Storage (`/data/user/0`) | `10G` total, `8.9G` used, `1.0G` avail (`90%`) |
| Already-Disabled Packages | `au.com.stan.and` (1 package in `packages-disabled.txt`) |
| Enabled Packages Count | `156` (`packages-enabled.txt`) |
| Animation Scales (Baseline) | `window_animation_scale=1.0`, `transition_animation_scale=1.0` (`animator_duration_scale` unset/default `1.0`) |

### Local Untracked Backup Snapshot (`backups\20261122-212806`)

All baseline files were captured into `backups\20261122-212806\` (ignored by `.gitignore`):

| Artifact | Size (bytes) | Verification Notes |
|---|---|---|
| `packages-enabled.txt` | `5,576` | 156 enabled packages via `pm list packages -e` |
| `packages-disabled.txt` | `28` | `package:au.com.stan.and` via `pm list packages -d` |
| `settings-system.txt` | `840` | Full `settings list system` snapshot |
| `settings-secure.txt` | `7,050` | Full `settings list secure` snapshot |
| `settings-global.txt` | `8,238` | Full `settings list global` snapshot |
| `default-home.txt` | `271` | `com.google.android.tvlauncher/.MainActivity` |
| `restore.ps1` | `869` | Generated rollback script restoring scales + `com.google.android.tvlauncher/.MainActivity` |
| `meminfo.txt` | `127` | Default 10s `dumpsys meminfo` timed out (`10000ms EXPIRED`) |
| `meminfo-baseline.txt` | `33,556` | Complete `/proc/meminfo` + `ps -A` + `dumpsys -t 30 meminfo` capture |
| `TiviMate_backup_20261122_212512_v5321.tmb` | `27,359,732` | Exact byte match to `/sdcard/Download/TiviMate_backup_20261122_212512_v5321.tmb` |
| `tivimate-backup.sha256` | `112` | SHA-256: `0420A41C72D8C6FA42BE8E749F8F365CBBBD6D37A54166557244A396631BB664` |
| `before-home.png` | `1,537,659` | Binary PNG verified via `cmd /c`; magic header `89-50-4E-47-0D-0A-1A-0A` |

---

## 2. Core Dock Apps & Installed 3rd-Party Packages

### 7 Core Dock Apps

| App | Status | Exact Package ID | Leanback Launch Activity |
|---|---|---|---|
| **TiviMate** | Installed | `ar.tvplayer.tv` | `ar.tvplayer.tv/.ui.MainActivity` |
| **BBC iPlayer** | Installed | `uk.co.freeview.bbc` | `uk.co.freeview.bbc/uk.co.freeview.templatewrapper.MainActivity` |
| **Prime Video** | Installed | `com.amazon.amazonvideo.livingroom` | `com.amazon.amazonvideo.livingroom/com.amazon.ignition.IgnitionActivity` |
| **YouTube** | Installed | `com.google.android.youtube.tv` | `com.google.android.youtube.tv/com.google.android.apps.youtube.tv.activity.ShellActivity` |
| **PXPlay** | Installed | `psplay.grill.com` | `psplay.grill.com/com.grill.psplay.TvMainActivity` |
| **Amazon Luna** | `[not-installed]` | `[not-installed]` | `[not-installed]` (protected pattern `spiderpork` in `tv-common.ps1`) |
| **Surfshark** | `[not-installed]` | `[not-installed]` | `[not-installed]` (protected pattern `surfshark` in `tv-common.ps1`) |

### Notable Additional Installed Apps (for Launcher Grid / Dock Awareness)

- **Streaming & Media:** `com.netflix.ninja/.MainActivity` (Netflix), `com.disney.disneyplus/com.bamtechmedia.dominguez.main.MainActivity` (Disney+), `air.ITVMobilePlayer/com.itv.tenft.itvhub.ItvActivity` (ITVX), `tv.twitch.android.app/tv.twitch.starshot64.app.StarshotActivity` (Twitch), `org.videolan.vlc/.StartActivity` (VLC), `com.google.android.youtube.tvkids` (YouTube Kids), `com.google.android.youtube.tvmusic` (YouTube Music).
- **UK Freeview Wrappers (Protected):** `uk.co.freeview.bbc_sounds`, `uk.co.freeview.itv`, `uk.co.freeview.ch4_vod`, `uk.co.freeview.ch5`, `uk.co.freeview.stv`, `uk.co.freeview.uktv`, `uk.co.freeview.explore`, `uk.co.freeview.onnow`, `uk.co.freeview.amc_catchup`, `uk.co.freeview.amc_horror`, `uk.co.freeview.mdsclient`, `uk.co.freeview.fvpconfigauth`, `uk.co.freeview.systemdistributor`, `uk.co.freeview.tifbridge`.
- **Gaming & Utilities:** `com.nvidia.geforcenow/.LaunchActivity` (GeForce NOW), `com.valvesoftware.steamlink/.SteamShellActivity` (Steam Link), `com.aspyr.swkotor` (KOTOR), `pl.idreams.skyforcehdtv` (Sky Force), `flar2.homebutton/a.a` (Button Mapper).

---

## 3. Launcher, Ambient Mode & HDMI Input Discovery

### Stock `HOME` Launcher

- **Active Default Home:** `com.google.android.tvlauncher/.MainActivity` (`priority=2`, `isDefault=true`, `versionName=7.8.9-1024466822-f`)
- **Fallback Home:** `com.android.tv.settings/.system.FallbackHome` (`priority=-1000`, `isDefault=true`)
- **Important Note:** This firmware runs `com.google.android.tvlauncher` (Android TV Home), **not** `com.google.android.apps.tv.launcherx` (Google TV). `com.google.android.tvlauncher` is intentionally kept **out** of `bloat-candidates.txt` and should only be considered for disabling in Task 8 *after* `com.dandroid.tv` is verified as the active `HOME` activity.

### Ambient Mode / Screensaver

- `screensaver_components`: `com.google.android.backdrop/com.google.android.backdrop.Backdrop`
- `screensaver_default_component`: `com.google.android.backdrop/.Backdrop`
- `screensaver_enabled`: `1`, `screensaver_activate_on_sleep`: `1`, `screensaver_activate_on_dock`: `1`
- Installed dream/backdrop packages: `com.google.android.backdrop` (protected), `com.android.dreams.basic`

### TCL HDMI Input / TV Source Chooser Intent & Component

Queried via `cmd package query-activities -a com.android.tv.action.VIEW_INPUTS` and `dumpsys package com.tcl.tv` / `com.tcl.settings`:

1. **Primary Exported Activity (Independent of Stock Google Launcher):**
   - **Package:** `com.tcl.tv` (`/product/app/TIF_LiveTV/TIF_LiveTV.apk`)
   - **ComponentName:** `com.tcl.tv/com.tcl.sourcemenu.sourcemanager.EnableViewInputLauncher` (`enabled=true`, `exported=true`, `targetActivity=com.tcl.sourcemenu.sourcemanager.MainActivity`)
   - **Intent Action:** `com.android.tv.action.VIEW_INPUTS` (`Category: android.intent.category.DEFAULT`)
   - *(Note: `com.tcl.sourcemenu.sourcemanager.DisableViewInputLauncher` is marked `disabledComponents` on this TV.)*
2. **Secondary Handler (Stock Launcher Only — Do Not Rely On):**
   - `com.google.android.tvlauncher/.inputs.InputsPanelActivity` also matches `com.android.tv.action.VIEW_INPUTS`, which would stop resolving if `com.google.android.tvlauncher` is disabled later. Launching `ComponentName("com.tcl.tv", "com.tcl.sourcemenu.sourcemanager.EnableViewInputLauncher")` directly (with fallback to `Intent("com.android.tv.action.VIEW_INPUTS")`) ensures the HDMI Input tile works regardless of whether `com.google.android.tvlauncher` is enabled.
3. **Related TCL Source / Live TV Intents (FYI):**
   - Broadcast receiver: `com.tcl.settings/.receiver.ShortCutMenuReceiver` handles `com.tcl.showsource`
   - Service: `com.tcl.tv/com.tcl.sourcemenu.insrc.ShowWindowService` handles `com.tcl.insrc.SHOW_WINDOW`
   - Live TV main activity: `com.tcl.tv/.TVActivity` (`tcl.sys.intent.action.TV`, `android.media.tv.action.SETUP_INPUTS`)
   - Hardware TIF service: `com.tcl.tvinput/.passthroughinput.TvPassThroughService` (HDMI hardware passthrough inputs `HW1413743104`, `HW1413744128`, `HW1413744384`, `HW1413744640`) and `com.tcl.tvinput/.TDTVInputService` (DTV tuner) — **both must remain protected**.

---

## 4. Baseline RAM (`dumpsys -t 30 meminfo` & `/proc/meminfo`)

### Memory Totals

| Metric | Observed Baseline |
|---|---|
| `Total RAM` | `2,097,152 KB` (~2,048 MB) |
| `Used RAM` | `1,325,197 KB` (`1,115,305 KB` used PSS + `209,892 KB` kernel) |
| `Free RAM` | `442,795 KB` (`99,775 KB` cached PSS + `234,336 KB` cached kernel + `108,684 KB` free) |
| `MemAvailable` (`/proc/meminfo`) | `461,728 KB` (~451 MB) |
| `ZRAM` | `95,396 KB` physical used for `486,720 KB` in swap (`1,048,572 KB` total swap) |
| `ION` | `63,720 KB` |
| `Lost RAM` | `665,892 KB` |

### Top Memory-Hogging Background / System Packages (PSS & RSS)

| Process | OOM Bucket | PSS (KB) | RSS (KB) | Action Plan |
|---|---|---|---|---|
| `com.google.android.tvlauncher` | Foreground | `129,372` | `178,304` | Replace as Home in Task 7; optionally disable in Task 8 |
| `system` (`system_server`) | System | `121,977` | `182,244` | Core Android OS |
| `ar.tvplayer.tv` (TiviMate) | Previous | `75,403` | `163,636` | Protected core app |
| `com.google.android.gms` | Visible | `55,075` | `97,312` | Protected GMS |
| `com.android.vending` | Previous | `54,864` | `130,408` | Protected Play Store |
| `com.google.android.katniss:interactor` | Visible | `41,290` | `59,676` | Google Assistant voice interactor (keep) |
| `com.tcl.tv` | Persistent | `39,449` | `48,456` | Protected TV/Tuner/HDMI Source |
| `com.google.android.backdrop` | Cached | `34,877` | `74,048` | Protected Ambient Mode |
| `com.google.android.tvrecommendations` | Foreground | `31,044` | `60,144` | In `bloat-candidates.txt` |
| `com.tcl.partnercustomizer` | Foreground | `28,390` | `45,316` | In `bloat-candidates.txt` |
| `com.google.android.apps.mediashell` | Visible | `26,098` | `51,656` | Chromecast built-in (keep) |
| `com.tcl.assistant` | Cached | `25,936` | `92,472` | Handles remote voice button (`longpress.voice`); keep |
| `com.tcl.bi` (`:service` + `.persistent`) | Foreground + Perceptible | `25,412` | `97,152` | In `bloat-candidates.txt` (2 processes) |
| `com.tcl.MultiScreenInteraction_TV:Private` | Perceptible | `21,842` | `46,168` | TCL nScreen casting (keep for now; optional) |
| `com.android.systemui` | Persistent | `21,721` | `68,384` | Core Android SystemUI |
| `com.tcl.guard` | Persistent | `19,283` | `59,816` | `PERSISTENT` system UID app; keep |
| `com.tcl.overseasappshow` | Perceptible | `11,182` | `44,500` | In `bloat-candidates.txt` |
| `com.tcl.usercenter` | Perceptible | `10,362` | `45,532` | In `bloat-candidates.txt` |
| `com.tcl.messagebox` | Perceptible | `10,007` | `45,988` | In `bloat-candidates.txt` |
| `com.tcl.smartalexa` | Perceptible | `8,755` | `39,048` | Left out of bloat list (voice/Alexa caution) |
| `com.tcl.tv.tclhome_passive` | Perceptible | `6,917` | `39,316` | In `bloat-candidates.txt` |

Disabling the running bloat daemons alone (`tvrecommendations`, `partnercustomizer`, `bi`, `overseasappshow`, `usercenter`, `messagebox`, `tclhome_passive`) reclaims **~123 MB PSS** of always-resident Foreground/Perceptible RAM before even counting `tvlauncher` (~129 MB PSS).

---

## 5. Curated `bloat-candidates.txt` (19 Packages)

Validated with `Assert-SafeToDisable` and `scripts/tv-debloat.ps1 -DryRun` (exit code `0`, 0 protected violations):

| Package | Version / Path | Rationale (Safe to Disable) |
|---|---|---|
| `com.tcl.bi` | `2.08.00` (`/product/app/TCL_ALL_BI`) | TCL Business Intelligence analytics/telemetry; runs 2 persistent/foreground daemons (`~25.4 MB PSS`). |
| `com.tcl.usercenter` | `4.0.2.1.250325` (`/system/app/UserCenter_OverSeas`) | TCL Account / User Center cloud sign-in and event sync (`~10.4 MB PSS` perceptible). |
| `com.tcl.esticker` | `8.3.22` (`/product/app/Esticker`) | Retail store demo electronic sticker overlay (`StickerService`). |
| `com.tcl.waterfall.overseas` | `7.5.1.11.11210` (`/system/app/TCL_ALL_CyberUI`) | TCL CyberUI promotional waterfall launcher feed. |
| `com.tcl.channelplus` | `1.10.07` (`/product/app/TCL_Live`) | TCL Channel+ FAST streaming IPTV aggregator (independent of UK Freeview/DVB `com.tcl.tv`). |
| `com.tcl.tv.tclhome_passive` | `1.2.3.5` (`/product/app/TCLHome_passive`) | TCL Home passive background daemon (`~6.9 MB PSS` perceptible). |
| `com.tcl.dashboard` | `1.682` (`/system/app/TCL_Dashboard_OverSeas`) | TCL Home / GiftBox promotional dashboard (`GiftMainActivity`). |
| `com.tcl.overseasappshow` | `1.03.0000` (`/product/app/OverSeasAppShow`) | TCL overseas promotional app showcase daemon (`~11.2 MB PSS` perceptible). |
| `com.tcl.partnercustomizer` | `9.28.gl.77ba8b1` (`/product/app/CustomizeGoogleLauncher`) | TCL partner customizer & sponsored `TKey` shortcuts for Google TV launcher (`~28.4 MB PSS` foreground). |
| `com.tcl.messagebox` | `4.11.01` (`/product/app/Messagebox`) | TCL promotional push notification / message box daemon (`~10.0 MB PSS` perceptible). |
| `com.tcl.notereminder` | `1.05.0002` (`/product/app/Reminder`) | Preinstalled TCL Note/Reminder utility app. |
| `com.tcl.browser` | `8.25.020` (`/product/app/TCL_ALL_Browser`) | Preinstalled TCL BrowseHere web browser. |
| `com.tcl.gallery` | `1.4.4` (`/product/app/Gallery_Abroad`) | Preinstalled TCL Gallery app. |
| `tv.wuaki.apptv` | `4.14.6` (`/product/app/Wuaki`) | Preinstalled Rakuten TV commercial promo app. |
| `com.google.android.videos` | `4.40.15.23-tv` (`/system/app/VideosPano`) | Google TV / Play Movies storefront (also registers 2 unused `TvInputService` instances). |
| `com.google.android.play.games` | `2026.11.71427` (`/system/app/PlayGamesPano`) | Preinstalled Google Play Games TV wrapper. |
| `com.google.android.apps.tachyon` | `280.0.697572660` (data app) | Preinstalled Google Meet / Duo app unused on TV. |
| `com.google.android.feedback` | `11-6626444` (`/system/system_ext/priv-app/GoogleFeedback`) | Google Feedback telemetry reporting UI. |
| `com.google.android.tvrecommendations` | `7.4.0-848496343-f` (`/system/priv-app/TVRecommendations`) | Stock launcher Home Channels / recommendations service (`~31.0 MB PSS` foreground). |

### Intentionally Kept / Excluded from `bloat-candidates.txt`

- `com.google.android.tvlauncher`: Active `HOME` launcher — keep until Task 8 after `com.dandroid.tv` is installed and verified as active `HOME`.
- `com.tcl.tv`, `com.tcl.tvinput`, `com.tcl.settings`, `com.tcl.common.shortcutmenu`, `com.tcl.keyhelp`, `com.tcl.factory.view`: Core TV tuner, HDMI source picker, picture/display settings, and shortcut menus.
- `com.tcl.assistant`, `com.tcl.smartalexa`, `com.tcl.micmanager`, `com.google.android.katniss`: Remote mic / voice assistant stack.
- `com.tcl.guard`, `com.tcl.system.server`, `com.tcl.xian.StartandroidService`: Persistent / device authentication system services.
- `com.tcl.MultiScreenInteraction_TV`, `com.tcl.miracast`, `com.tcl.t_solo`, `com.tcl.ui_mediaCenter`, `com.tcl.autopair`, `com.tcl.tcl_bt_rcu_service`: Hardware casting, Bluetooth Listen Alone, RCU pairing, and USB media center.
- All `uk.co.freeview.*`, `com.google.android.backdrop`, `com.google.android.gms`, `com.google.android.gsf`, `com.android.vending`, `com.google.android.inputmethod.latin`, `com.tcl.inputmethod.international`, and all core dock apps.

---

## 6. Task 8 Live Deployment, Default Home Switch & Post-Debloat Results

**Deployed On:** `192.168.86.41:5555` (`TCL 55C645K` / `BeyondTV6`, `V8-R51MT02-LF1V903.021315`, Android TV 11 API 30)  
**Deployed APK:** `launcher/app/build/outputs/apk/release/app-release.apk` (`com.dandroid.tv` `v1.0.0`, `1,147,748` bytes, pure DEX, v1/v2/v3 signed)

### Default `HOME` Activity Switch
- Staged install (`adb install -r`) succeeded and launched `com.dandroid.tv/.ui.MainActivity` cleanly (`TotalTime: 1464 ms`, `0` `AndroidRuntime:E` crashes; captured [dandroid-staged-home.png](../../backups/20261122-212806/dandroid-staged-home.png)).
- Executed `adb shell cmd package set-home-activity com.dandroid.tv/.ui.MainActivity` (`android.app.role.HOME` holder updated to `com.dandroid.tv`). Because Android TV 11 (`android.software.leanback_only`) still resolves `com.google.android.tvlauncher` first via manifest `mPriority=2` vs user launcher `priority=0`, disabled `com.google.android.tvlauncher` (`pm disable-user --user 0`) with explicit user approval.
- Verified `cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN` resolves directly to `com.dandroid.tv/.ui.MainActivity` (`priority=0, isDefault=true`) and `KEYCODE_HOME` resumes `com.dandroid.tv/.ui.MainActivity`.

### Reversible Debloat & Animation Scales
- Executed `scripts/tv-debloat.ps1 -Serial 192.168.86.41:5555 -PackagesFile docs/superpowers/plans/bloat-candidates.txt -BackupDir backups\20261122-212806` (exit `0`).
- **20 packages disabled by Task 8** (`pm disable-user --user 0`, 21 total in `pm list packages -d` including pre-existing `au.com.stan.and`):
  - **Stock Launcher (1):** `com.google.android.tvlauncher`
  - **TCL Telemetry & Sync (2):** `com.tcl.bi`, `com.tcl.usercenter`
  - **TCL Promo/Demo/Background Daemons (11):** `com.tcl.esticker`, `com.tcl.waterfall.overseas`, `com.tcl.channelplus`, `com.tcl.tv.tclhome_passive`, `com.tcl.dashboard`, `com.tcl.overseasappshow`, `com.tcl.partnercustomizer`, `com.tcl.messagebox`, `com.tcl.notereminder`, `com.tcl.browser`, `com.tcl.gallery`
  - **Preinstalled 3rd-Party & Google TV Extras (6):** `tv.wuaki.apptv`, `com.google.android.videos`, `com.google.android.play.games`, `com.google.android.apps.tachyon`, `com.google.android.feedback`, `com.google.android.tvrecommendations`
- **Animation scales updated:** `window_animation_scale=0.5`, `transition_animation_scale=0.5`, `animator_duration_scale=0.5`.
- **Protected packages & intents verified active (`enabled=True`):** `ar.tvplayer.tv`, `uk.co.freeview.bbc`, `com.amazon.amazonvideo.livingroom`, `com.google.android.youtube.tv`, `psplay.grill.com`, `com.google.android.backdrop`, `com.google.android.gms`, `com.android.vending`, `com.tcl.tv`, `com.dandroid.tv`; `cmd package resolve-activity --brief -a com.android.tv.action.VIEW_INPUTS` still resolves directly to `com.tcl.tv/com.tcl.sourcemenu.sourcemanager.EnableViewInputLauncher`.
- **Rollback verified (`backups\20261122-212806\restore.ps1`):** Restores animation scales (`1.0`), re-enables all 20 packages (including `com.google.android.tvlauncher`) **before** calling `cmd package set-home-activity com.google.android.tvlauncher/.MainActivity`.

### Cold Boot & Before/After Memory Comparison
- Executed `adb reboot`; TV booted cleanly (`sys.boot_completed=1`) with zero `AndroidRuntime:E` crashes and `ActivityTaskManager` launching `com.dandroid.tv/.ui.MainActivity` as root `type=home` task (`Task #12331`). *(Note: `ar.tvplayer.tv` / TiviMate took foreground shortly after boot, likely via TiviMate's Auto-start on boot setting or remote input; pressing `Home` immediately returned to `com.dandroid.tv/.ui.MainActivity`.)*
- Captured post-debloat snapshot (`backups\20261122-212806\meminfo-post-debloat.txt`, `29,431` bytes) and compared against Section 4 baseline (`meminfo-baseline.txt`):

| Metric / Process | Baseline (`meminfo-baseline.txt`) | Post-Debloat (`meminfo-post-debloat.txt`) | Delta / Notes |
|---|---|---|---|
| `Home` Launcher PSS (`tvlauncher` vs `dandroid`) | `129,372 KB` (`178,304 KB` RSS) | **`26,392 KB` (`79,676 KB` RSS; `18,544 KB` Private Dirty)** | **-102,980 KB (~100.6 MB) PSS** saved on Home |
| Bloat Daemons PSS (`tvrecommendations`, `partnercustomizer`, `bi`, `overseasappshow`, `usercenter`, `messagebox`, `tclhome_passive`) | `~123,314 KB` PSS resident | **`0 KB` (not running)** | **~123 MB PSS** eliminated permanently |
| `MemAvailable` (`/proc/meminfo`) | `461,728 KB` (~451 MB) | **`470,784 KB` (~460 MB)** | **+9,056 KB** even with Prime Video (`92.2 MB`), TiviMate (`106.4 MB`), and YouTube (`71.2 MB`) open |
| `Used RAM` (`dumpsys meminfo`) | `1,325,197 KB` | **`1,305,338 KB`** | **-19,859 KB** under heavier active app load |
| `ZRAM` physical / swap | `95,396 KB` / `486,720 KB` | **`72,488 KB` / `408,064 KB`** | **-22,908 KB** physical ZRAM pressure |

*(Note: After the subsequent server restart and 10-day clock jump `2026-11-22 -> 2026-12-02`, wireless ADB hit Android 11's 7-day RSA authorization timeout (`device unauthorized`), so final post-debloat Home screenshots will be captured cleanly alongside Task 9 verification once the user re-accepts the TV ADB prompt.)*
