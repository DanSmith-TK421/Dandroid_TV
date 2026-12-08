package com.dandroid.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.LauncherStateBus
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.NetworkTransport
import com.dandroid.tv.data.SystemStatsProvider
import com.dandroid.tv.data.ThemeSelection
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.databinding.OverlaySettingsBinding
import com.dandroid.tv.model.WallpaperMode

/**
 * Full-screen frosted Settings & System Stats overlay housing Wallpapers & QR Upload,
 * quick Android TV controls, tile layout reset, and an expanded 2x2 telemetry dashboard.
 */
class SettingsOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(ThemeStore.ensureThemedContext(context), attrs) {

    private val binding = OverlaySettingsBinding.inflate(LayoutInflater.from(getContext()), this, true)

    private var catalog: AppCatalogRepository? = null
    private var networkMonitor: NetworkStatusMonitor? = null
    private var wallpaperStore: WallpaperStore? = null
    private var statsProvider: SystemStatsProvider? = null
    private var inputsComponent: String = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT
    private var onOpenWallpapersCallback: (() -> Unit)? = null
    private var onThemeChangedCallback: (() -> Unit)? = null
    private var onConfigureWeatherCallback: (() -> Unit)? = null
    private var onResetTileOrderCallback: (() -> Unit)? = null
    private var onCloseCallback: (() -> Unit)? = null

    init {
        binding.chipOpenWallpapers.setOnClickListener {
            onOpenWallpapersCallback?.invoke()
        }

        binding.chipThemePalette.setOnClickListener {
            showThemePickerDialog()
        }

        binding.chipWeatherLocation.setOnClickListener {
            onConfigureWeatherCallback?.invoke()
        }

        binding.chipAndroidSettings.setOnClickListener {
            startSystemIntent(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                context.getString(R.string.settings_android_settings)
            )
        }

        binding.chipTvInputs.setOnClickListener {
            val intent = catalog?.resolveTvInputsIntent(inputsComponent)
            if (intent != null) {
                startSystemIntent(intent, context.getString(R.string.settings_tv_inputs))
            } else {
                Toast.makeText(context, R.string.msg_inputs_unavailable, Toast.LENGTH_SHORT).show()
            }
        }

        binding.chipDefaultLauncher.setOnClickListener {
            startSystemIntent(
                Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                context.getString(R.string.settings_default_launcher)
            )
        }

        binding.chipRefreshStats.setOnClickListener {
            renderDashboard()
        }

        binding.chipResetTiles.setOnClickListener {
            onResetTileOrderCallback?.invoke()
            Toast.makeText(context, R.string.msg_tiles_reset, Toast.LENGTH_SHORT).show()
        }

        binding.chipCloseSettings.setOnClickListener { close() }
    }

    /** Populates the 2x2 hardware telemetry dashboard and focuses Wallpapers & QR Upload first. */
    fun open(
        catalog: AppCatalogRepository,
        networkMonitor: NetworkStatusMonitor,
        wallpaperStore: WallpaperStore,
        inputsComponent: String,
        onOpenWallpapers: () -> Unit,
        onThemeChanged: () -> Unit = {},
        onConfigureWeather: () -> Unit = {},
        onResetTileOrder: () -> Unit = {},
        onClose: () -> Unit,
        statsProvider: SystemStatsProvider = SystemStatsProvider(context)
    ) {
        this.catalog = catalog
        this.networkMonitor = networkMonitor
        this.wallpaperStore = wallpaperStore
        this.statsProvider = statsProvider
        this.inputsComponent = inputsComponent
        this.onOpenWallpapersCallback = onOpenWallpapers
        this.onThemeChangedCallback = onThemeChanged
        this.onConfigureWeatherCallback = onConfigureWeather
        this.onResetTileOrderCallback = onResetTileOrder
        this.onCloseCallback = onClose

        renderDashboard()
        binding.chipOpenWallpapers.requestFocus()
    }

    /** Clears references/callbacks cleanly and invokes [onClose]. */
    fun close() {
        val callback = onCloseCallback
        clearRefs()
        callback?.invoke()
    }

    override fun onDetachedFromWindow() {
        clearRefs()
        super.onDetachedFromWindow()
    }

    private fun clearRefs() {
        onCloseCallback = null
        onOpenWallpapersCallback = null
        onThemeChangedCallback = null
        onConfigureWeatherCallback = null
        onResetTileOrderCallback = null
        catalog = null
        networkMonitor = null
        wallpaperStore = null
        statsProvider = null
    }

    private fun renderDashboard() {
        val activeCatalog = catalog ?: return
        val activeStore = wallpaperStore ?: return
        val provider = statsProvider ?: return

        val stats = provider.collect(activeCatalog, activeStore)
        val wpConfig = activeStore.getConfig()
        val netState = networkMonitor?.currentState()
        val themeStore = ThemeStore(context.applicationContext)
        binding.chipThemePalette.text = context.getString(
            R.string.settings_theme_fmt,
            themeStore.formatCurrentLabel()
        )

        binding.statMemoryPrimary.text = context.getString(
            R.string.stat_memory_primary_fmt,
            stats.usedRamMb,
            stats.totalRamMb,
            stats.ramUsedPercent
        )
        binding.statMemoryBar.progress = stats.ramUsedPercent
        binding.statMemoryDetails.text = context.getString(
            R.string.stat_memory_details_fmt,
            stats.freeRamMb,
            if (stats.lowMemory) "LOW" else "Normal",
            stats.launcherPssMb,
            stats.launcherPrivateDirtyMb,
            stats.swapUsedMb,
            stats.swapTotalMb
        )

        val wpModeLabel = if (wpConfig.mode == WallpaperMode.ROTATION) "Photo Rotation" else "Static"
        val wpDetailLabel = if (wpConfig.mode == WallpaperMode.ROTATION) {
            wpConfig.interval.label
        } else {
            wpConfig.selectedPhotoId?.let { "Uploaded Photo" }
                ?: (wpConfig.selectedPreset?.title ?: "Dark Aurora")
        }
        binding.statStoragePrimary.text = context.getString(
            R.string.stat_storage_primary_fmt,
            stats.usedStorageGb,
            stats.totalStorageGb,
            stats.storageUsedPercent
        )
        binding.statStorageBar.progress = stats.storageUsedPercent
        binding.statStorageDetails.text = context.getString(
            R.string.stat_storage_details_fmt,
            stats.freeStorageGb,
            wpModeLabel,
            wpDetailLabel,
            stats.uploadedPhotoCount,
            stats.uploadedPhotoSizeKb
        )

        val transportLabel = when (netState?.transport) {
            NetworkTransport.ETHERNET -> context.getString(R.string.network_lan)
            NetworkTransport.WIFI -> context.getString(R.string.network_wifi)
            NetworkTransport.NONE, null -> context.getString(R.string.network_offline)
        }
        val vpnLabel = context.getString(if (netState?.vpnActive == true) R.string.vpn_on else R.string.vpn_off)
        val ipText = netState?.lanIpv4 ?: context.getString(R.string.diag_no_ip)
        binding.statNetworkPrimary.text = context.getString(
            R.string.stat_network_primary_fmt,
            transportLabel,
            vpnLabel
        )
        binding.statNetworkDetails.text = context.getString(R.string.stat_network_details_fmt, ipText)

        binding.statSystemPrimary.text = context.getString(
            R.string.stat_system_primary_fmt,
            stats.deviceModel,
            stats.androidVersion,
            stats.apiLevel
        )
        binding.statSystemDetails.text = context.getString(
            R.string.stat_system_details_fmt,
            stats.cpuCores,
            stats.primaryAbi,
            stats.loadAverage,
            stats.uptimeFormatted,
            stats.installedAppsCount,
            stats.appVersion
        )
    }

    private fun showThemePickerDialog() {
        val store = ThemeStore(context.applicationContext)
        val current = store.getSelection()
        val options = listOf(
            ThemeSelection.AUTO to context.getString(R.string.theme_option_auto),
            ThemeSelection.SUNBANK to context.getString(R.string.theme_option_sunbank),
            ThemeSelection.APOLLO to context.getString(R.string.theme_option_apollo),
            ThemeSelection.SONATA to context.getString(R.string.theme_option_sonata)
        )
        val labels = options.map { (sel, text) ->
            if (sel == current) "✓ $text" else text
        }.toTypedArray()

        val dialog = AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
            .setTitle(R.string.theme_dialog_title)
            .setItems(labels) { _, which ->
                val chosen = options.getOrNull(which)?.first ?: return@setItems
                store.setSelection(chosen)
                renderDashboard()
                Toast.makeText(
                    context,
                    context.getString(R.string.theme_updated_fmt, store.formatCurrentLabel()),
                    Toast.LENGTH_SHORT
                ).show()
                LauncherStateBus.notifyThemeChanged()
                onThemeChangedCallback?.invoke()
            }
            .create()
        if (context !is Activity) {
            @Suppress("DEPRECATION")
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        dialog.show()
    }

    private fun startSystemIntent(intent: Intent, label: String) {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                context,
                context.getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: SecurityException) {
            Toast.makeText(
                context,
                context.getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}