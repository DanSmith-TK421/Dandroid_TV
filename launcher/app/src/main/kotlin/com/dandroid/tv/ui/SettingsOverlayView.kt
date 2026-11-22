package com.dandroid.tv.ui

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import com.dandroid.tv.BuildConfig
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.NetworkTransport
import com.dandroid.tv.databinding.ItemAllAppBinding
import com.dandroid.tv.databinding.OverlaySettingsBinding
import com.dandroid.tv.model.InstalledApp

/**
 * Full-screen frosted Settings & All Apps overlay offering TV quick shortcuts,
 * live memory/network/VPN/version diagnostics, and a D-pad navigable All Apps grid.
 */
class SettingsOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val binding = OverlaySettingsBinding.inflate(LayoutInflater.from(context), this, true)

    private var catalog: AppCatalogRepository? = null
    private var networkMonitor: NetworkStatusMonitor? = null
    private var inputsComponent: String = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT
    private var onOpenWallpapersCallback: (() -> Unit)? = null
    private var onLaunchAppCallback: ((InstalledApp) -> Unit)? = null
    private var onCloseCallback: (() -> Unit)? = null

    init {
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

        binding.chipOpenWallpapers.setOnClickListener {
            onOpenWallpapersCallback?.invoke()
        }

        binding.chipDefaultLauncher.setOnClickListener {
            startSystemIntent(
                Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                context.getString(R.string.settings_default_launcher)
            )
        }

        binding.chipCloseSettings.setOnClickListener { close() }
    }

    /** Populates live diagnostics and all launchable installed apps, then focuses the top shortcut row. */
    fun open(
        catalog: AppCatalogRepository,
        networkMonitor: NetworkStatusMonitor,
        inputsComponent: String,
        onOpenWallpapers: () -> Unit,
        onLaunchApp: (InstalledApp) -> Unit,
        onClose: () -> Unit
    ) {
        this.catalog = catalog
        this.networkMonitor = networkMonitor
        this.inputsComponent = inputsComponent
        this.onOpenWallpapersCallback = onOpenWallpapers
        this.onLaunchAppCallback = onLaunchApp
        this.onCloseCallback = onClose

        renderDiagnostics()
        renderAllAppsGrid()
        binding.chipAndroidSettings.requestFocus()
    }

    /** Clears mounted app views/callbacks cleanly and invokes [onClose]. */
    fun close() {
        binding.allAppsGrid.removeAllViews()
        val callback = onCloseCallback
        onCloseCallback = null
        onOpenWallpapersCallback = null
        onLaunchAppCallback = null
        catalog = null
        networkMonitor = null
        callback?.invoke()
    }

    private fun renderDiagnostics() {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val freeMb = memInfo.availMem / BYTES_PER_MIB
        val totalMb = memInfo.totalMem / BYTES_PER_MIB

        val netState = networkMonitor?.currentState()
        val transportLabel = when (netState?.transport) {
            NetworkTransport.ETHERNET -> context.getString(R.string.network_lan)
            NetworkTransport.WIFI -> context.getString(R.string.network_wifi)
            NetworkTransport.NONE, null -> context.getString(R.string.network_offline)
        }
        val ipText = netState?.lanIpv4 ?: context.getString(R.string.diag_no_ip)
        val vpnLabel = context.getString(if (netState?.vpnActive == true) R.string.vpn_on else R.string.vpn_off)

        binding.diagnosticsText.text = context.getString(
            R.string.diag_summary_fmt,
            freeMb,
            totalMb,
            transportLabel,
            ipText,
            vpnLabel,
            BuildConfig.VERSION_NAME
        )
    }

    private fun renderAllAppsGrid() {
        val grid = binding.allAppsGrid
        grid.removeAllViews()

        val apps = catalog?.listAllLaunchableApps().orEmpty()
        if (apps.isEmpty()) {
            binding.allAppsEmptyText.visibility = View.VISIBLE
            binding.allAppsScroll.visibility = View.GONE
            return
        }

        binding.allAppsEmptyText.visibility = View.GONE
        binding.allAppsScroll.visibility = View.VISIBLE

        val inflater = LayoutInflater.from(context)
        val pm = context.packageManager
        for (app in apps) {
            val cardBinding = ItemAllAppBinding.inflate(inflater, grid, false)
            val appIcon = try {
                pm.getApplicationIcon(app.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            if (appIcon != null) {
                cardBinding.appIcon.setImageDrawable(appIcon)
            } else {
                cardBinding.appIcon.setImageResource(R.drawable.ic_dock_settings)
            }
            cardBinding.appLabel.text = app.label
            cardBinding.root.tag = app.packageName
            cardBinding.root.contentDescription = app.label
            cardBinding.root.setOnClickListener {
                onLaunchAppCallback?.invoke(app)
            }
            grid.addView(cardBinding.root)
        }
    }

    private fun startSystemIntent(intent: Intent, label: String) {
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

    companion object {
        private const val BYTES_PER_MIB = 1024L * 1024L
    }
}
