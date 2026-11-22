package com.dandroid.tv.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.LaunchTarget
import com.dandroid.tv.data.NetworkState
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.NetworkTransport
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.databinding.ActivityMainBinding
import com.dandroid.tv.model.DockAppSpec
import com.dandroid.tv.model.DockItemId
import com.dandroid.tv.model.InstalledApp
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dandroid TV home launcher implementing Layout C ("Pure Aerial Dock"):
 * full-bleed wallpaper canvas, hybrid branding + live VPN/network/Inputs bar, tvOS clock,
 * focused caption pill, floating frosted dock, and a reserved [R.id.overlayHost] for overlays.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var appCatalogRepository: AppCatalogRepository
    private lateinit var networkStatusMonitor: NetworkStatusMonitor
    private lateinit var wallpaperStore: WallpaperStore

    internal lateinit var wallpaperController: WallpaperController
        private set
    internal lateinit var dockController: DockController
        private set

    private var currentWallpaperConfig: WallpaperConfig = WallpaperConfig()
    private var activeAppDialog: AlertDialog? = null
    private var isClosingOverlays: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appCatalogRepository = AppCatalogRepository(
            pm = packageManager,
            lunaFallbackEnabled = isLunaFallbackEnabled(),
            selfPackageName = packageName
        )
        networkStatusMonitor = NetworkStatusMonitor(applicationContext)
        wallpaperStore = WallpaperStore(applicationContext)

        wallpaperController = WallpaperController(
            primaryView = binding.wallpaperPrimary,
            secondaryView = binding.wallpaperSecondary,
            wallpaperStore = wallpaperStore
        )

        dockController = DockController(
            container = binding.dockContainer,
            captionTitle = binding.captionTitle,
            captionSubtitle = binding.captionSubtitle,
            onItemClick = ::handleDockClick,
            onItemLongPress = ::showAppActionsDialog
        )

        val initialNetworkState = networkStatusMonitor.currentState()
        dockController.bind(appCatalogRepository.dockApps(), initialNetworkState.vpnActive)
        applyNetworkState(initialNetworkState)

        applyWallpaperConfig(wallpaperStore.getConfig())

        binding.vpnPill.setOnClickListener { handleDockClick(DockItemId.SURFSHARK) }
        binding.inputsChip.setOnClickListener { launchTvInputs() }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val wallpaperOverlay = (0 until binding.overlayHost.childCount)
                        .map { binding.overlayHost.getChildAt(it) }
                        .filterIsInstance<WallpaperOverlayView>()
                        .firstOrNull()
                    when {
                        wallpaperOverlay != null && wallpaperOverlay.isQrModalVisible() ->
                            wallpaperOverlay.closeQrModal()
                        binding.overlayHost.visibility == View.VISIBLE ->
                            closeActiveOverlays()
                        binding.vpnPill.isFocused || binding.inputsChip.isFocused ->
                            dockController.focusLastOrDefault()
                        // Home launcher ignores Back at the root dock level.
                    }
                }
            }
        )

        dockController.focusDefault()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            closeActiveOverlays()
            dockController.focusDefault()
        }
    }

    override fun onStart() {
        super.onStart()
        applyNetworkState(networkStatusMonitor.currentState())
        networkStatusMonitor.registerListener(::applyNetworkState)

        val latestConfig = wallpaperStore.getConfig()
        if (latestConfig != currentWallpaperConfig) {
            applyWallpaperConfig(latestConfig)
        } else {
            wallpaperController.startRotation()
            updateDateModeSubtitle(latestConfig)
        }
    }

    override fun onResume() {
        super.onResume()
        // Intentionally do NOT call dockController.focusDefault() here so Instant On standby wake
        // and returning from other views retain state rather than hijacking focus.
    }

    override fun onStop() {
        networkStatusMonitor.unregisterListener()
        wallpaperController.stopRotation()
        closeActiveOverlays()
        super.onStop()
    }

    override fun onDestroy() {
        isClosingOverlays = true
        try {
            closeMountedOverlayChildren()
        } finally {
            isClosingOverlays = false
        }
        wallpaperController.release()
        super.onDestroy()
    }

    internal fun applyWallpaperConfig(config: WallpaperConfig) {
        currentWallpaperConfig = config
        wallpaperController.applyConfig(config)
        updateDateModeSubtitle(config)
    }

    internal fun closeActiveOverlays() {
        if (isClosingOverlays) return
        isClosingOverlays = true
        try {
            activeAppDialog?.dismiss()
            activeAppDialog = null

            val focusWasInOverlay = binding.overlayHost.hasFocus()
            closeMountedOverlayChildren()
            binding.overlayHost.visibility = View.GONE
            binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS

            val focus = currentFocus
            if (focusWasInOverlay || focus == null || !focus.isShown) {
                dockController.focusLastOrDefault()
            }
        } finally {
            isClosingOverlays = false
        }
    }

    internal fun openWallpapersOverlay() {
        val overlay = WallpaperOverlayView(this)
        mountOverlay(overlay)
        overlay.open(
            store = wallpaperStore,
            networkMonitor = networkStatusMonitor,
            onConfigChanged = ::applyWallpaperConfig,
            onClose = ::closeActiveOverlays
        )
    }

    internal fun openSettingsOverlay() {
        val overlay = SettingsOverlayView(this)
        mountOverlay(overlay)
        overlay.open(
            catalog = appCatalogRepository,
            networkMonitor = networkStatusMonitor,
            inputsComponent = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT,
            onOpenWallpapers = ::openWallpapersOverlay,
            onLaunchApp = ::launchInstalledApp,
            onClose = ::closeActiveOverlays
        )
    }

    private fun closeMountedOverlayChildren() {
        for (i in 0 until binding.overlayHost.childCount) {
            when (val child = binding.overlayHost.getChildAt(i)) {
                is WallpaperOverlayView -> child.close()
                is SettingsOverlayView -> child.close()
            }
        }
        binding.overlayHost.removeAllViews()
    }

    private fun mountOverlay(overlayView: View) {
        activeAppDialog?.dismiss()
        activeAppDialog = null

        val wasClosing = isClosingOverlays
        isClosingOverlays = true
        try {
            closeMountedOverlayChildren()
        } finally {
            isClosingOverlays = wasClosing
        }

        binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        binding.overlayHost.addView(overlayView)
        binding.overlayHost.visibility = View.VISIBLE
    }

    private fun launchInstalledApp(app: InstalledApp) {
        val intent = (packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
            ?: packageManager.getLaunchIntentForPackage(app.packageName))
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (intent != null) {
            startActivitySafe(intent, app.label)
        } else {
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, app.label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun handleDockClick(id: DockItemId) {
        when (id) {
            DockItemId.WALLPAPERS -> openWallpapersOverlay()
            DockItemId.SETTINGS -> openSettingsOverlay()
            else -> {
                val spec = appCatalogRepository.dockApps().firstOrNull { it.id == id } ?: return
                launchAppSpec(spec)
            }
        }
    }

    private fun launchAppSpec(spec: DockAppSpec) {
        when (val target = appCatalogRepository.resolveLaunchTarget(spec)) {
            is LaunchTarget.PackageIntent -> startActivitySafe(target.intent, spec.title)
            is LaunchTarget.WebFallback -> {
                val fallbackIntent = Intent(this, LunaFallbackActivity::class.java)
                    .putExtra(LunaFallbackActivity.EXTRA_URL, target.url)
                startActivitySafe(fallbackIntent, spec.title)
            }
            is LaunchTarget.MissingApp -> {
                val msg = getString(R.string.msg_missing_app_fmt, spec.title, target.primaryPackageId)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchTvInputs() {
        val intent = appCatalogRepository.resolveTvInputsIntent()
        if (intent != null) {
            startActivitySafe(intent, getString(R.string.chip_inputs))
        } else {
            Toast.makeText(this, R.string.msg_inputs_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startActivitySafe(intent: Intent, label: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: SecurityException) {
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun showAppActionsDialog(id: DockItemId) {
        when (id) {
            DockItemId.WALLPAPERS -> {
                openWallpapersOverlay()
                return
            }
            DockItemId.SETTINGS -> {
                openSettingsOverlay()
                return
            }
            else -> Unit
        }

        val spec = appCatalogRepository.dockApps().firstOrNull { it.id == id } ?: return
        val installedInfo = findInstalledPackageInfo(spec.candidatePackages)

        val labels = mutableListOf(getString(R.string.action_launch))
        val actions = mutableListOf<() -> Unit>({ launchAppSpec(spec) })

        if (installedInfo != null) {
            val installedPkg = installedInfo.packageName
            labels += getString(R.string.action_app_info)
            actions += {
                val infoIntent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", installedPkg, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivitySafe(infoIntent, spec.title)
            }

            val isSystemApp = (installedInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!isSystemApp) {
                labels += getString(R.string.action_uninstall)
                actions += {
                    val uninstallIntent = Intent(
                        Intent.ACTION_DELETE,
                        Uri.fromParts("package", installedPkg, null)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivitySafe(uninstallIntent, spec.title)
                }
            }
        }

        activeAppDialog?.dismiss()
        activeAppDialog = AlertDialog.Builder(this, R.style.Theme_DandroidTv_Dialog)
            .setTitle(spec.title)
            .setItems(labels.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
            }
            .setOnDismissListener { activeAppDialog = null }
            .show()
    }

    @Suppress("DEPRECATION")
    private fun findInstalledPackageInfo(candidates: List<String>): ApplicationInfo? {
        for (pkg in candidates) {
            try {
                return packageManager.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                // Continue checking fallback package IDs.
            }
        }
        return null
    }

    private fun applyNetworkState(state: NetworkState) {
        dockController.updateVpnIndicator(state.vpnActive)

        if (state.vpnActive) {
            binding.vpnPill.setBackgroundResource(R.drawable.bg_vpn_pill_on)
            binding.vpnPillDot.setBackgroundResource(R.drawable.bg_vpn_dot)
            binding.vpnPillDot.alpha = 1.0f
            binding.vpnPillText.setText(R.string.vpn_on)
            binding.vpnPillText.setTextColor(ContextCompat.getColor(this, R.color.vpn_emerald_text))
        } else {
            binding.vpnPill.setBackgroundResource(R.drawable.bg_vpn_pill_off)
            binding.vpnPillDot.setBackgroundResource(R.drawable.bg_vpn_dot)
            binding.vpnPillDot.alpha = 0.35f
            binding.vpnPillText.setText(R.string.vpn_off)
            binding.vpnPillText.setTextColor(ContextCompat.getColor(this, R.color.text_primary_light))
        }

        binding.networkChip.setText(
            when (state.transport) {
                NetworkTransport.ETHERNET -> R.string.network_lan
                NetworkTransport.WIFI -> R.string.network_wifi
                NetworkTransport.NONE -> R.string.network_offline
            }
        )
    }

    private fun updateDateModeSubtitle(config: WallpaperConfig) {
        val dateText = SimpleDateFormat("EEEE d MMM", Locale.UK)
            .format(Date())
            .uppercase(Locale.UK)
        val modeText = when (config.mode) {
            WallpaperMode.STATIC -> getString(R.string.mode_static_wallpaper)
            WallpaperMode.ROTATION -> getString(R.string.mode_photo_rotation_fmt, config.interval.label)
        }
        binding.dateModeSubtitle.text = "$dateText · $modeText"
    }

    private fun isLunaFallbackEnabled(): Boolean =
        getSharedPreferences(PREFS_LAUNCHER, MODE_PRIVATE)
            .getBoolean(KEY_LUNA_FALLBACK_ENABLED, false)

    companion object {
        internal const val PREFS_LAUNCHER = "dandroid_launcher_prefs"
        internal const val KEY_LUNA_FALLBACK_ENABLED = "luna_fallback_enabled"
    }
}
