package com.dandroid.tv.ui

import android.content.Context
import android.content.pm.PackageManager
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.RecentAppsStore
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.databinding.ItemSidebarRecentBinding
import com.dandroid.tv.databinding.OverlaySidebarBinding
import com.dandroid.tv.model.InstalledApp

/**
 * Apple tvOS-inspired translucent floating left sidebar providing Quick Controls (HDMI Inputs,
 * Wallpapers & QR, Surfshark VPN, Ambient Mode, Settings & Stats) and up to 5 Recent Apps.
 */
class QuickSidebarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(ThemeStore.ensureThemedContext(context), attrs) {

    private val binding = OverlaySidebarBinding.inflate(LayoutInflater.from(getContext()), this, true)
    private val slideInterpolator = DecelerateInterpolator()

    private var onInputsCallback: (() -> Unit)? = null
    private var onSmartDevicesCallback: (() -> Unit)? = null
    private var onHeatingCallback: (() -> Unit)? = null
    private var onCamerasCallback: (() -> Unit)? = null
    private var onWallpapersCallback: (() -> Unit)? = null
    private var onVpnCallback: (() -> Unit)? = null
    private var onAmbientCallback: (() -> Unit)? = null
    private var onSettingsCallback: (() -> Unit)? = null
    private var onLaunchRecentCallback: ((InstalledApp) -> Unit)? = null
    private var onCloseCallback: (() -> Unit)? = null

    init {
        binding.sidebarRoot.setOnClickListener { close() }
        binding.sidebarPanel.setOnClickListener { /* Consume backdrop taps inside floating panel */ }

        setupQuickRow(
            row = binding.sidebarItemInputs,
            icon = binding.sidebarIconInputs,
            label = binding.sidebarLabelInputs
        ) {
            val action = onInputsCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemSmartDevices,
            icon = binding.sidebarIconSmartDevices,
            label = binding.sidebarLabelSmartDevices
        ) {
            val action = onSmartDevicesCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemHeating,
            icon = binding.sidebarIconHeating,
            label = binding.sidebarLabelHeating
        ) {
            val action = onHeatingCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemCameras,
            icon = binding.sidebarIconCameras,
            label = binding.sidebarLabelCameras
        ) {
            val action = onCamerasCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemWallpapers,
            icon = binding.sidebarIconWallpapers,
            label = binding.sidebarLabelWallpapers
        ) {
            val action = onWallpapersCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemVpn,
            icon = binding.sidebarIconVpn,
            label = binding.sidebarLabelVpn,
            extraLabel = binding.sidebarVpnStatus
        ) {
            val action = onVpnCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemAmbient,
            icon = binding.sidebarIconAmbient,
            label = binding.sidebarLabelAmbient
        ) {
            val action = onAmbientCallback
            close()
            action?.invoke()
        }

        setupQuickRow(
            row = binding.sidebarItemSettings,
            icon = binding.sidebarIconSettings,
            label = binding.sidebarLabelSettings
        ) {
            val action = onSettingsCallback
            close()
            action?.invoke()
        }
    }

    fun open(
        catalog: AppCatalogRepository,
        recentAppsStore: RecentAppsStore,
        vpnActive: Boolean,
        onInputs: () -> Unit,
        onSmartDevices: () -> Unit = {},
        onHeating: () -> Unit = {},
        onCameras: () -> Unit = {},
        onWallpapers: () -> Unit,
        onVpn: () -> Unit,
        onAmbient: () -> Unit,
        onSettings: () -> Unit,
        onLaunchRecent: (InstalledApp) -> Unit,
        onClose: () -> Unit
    ) {
        this.onInputsCallback = onInputs
        this.onSmartDevicesCallback = onSmartDevices
        this.onHeatingCallback = onHeating
        this.onCamerasCallback = onCameras
        this.onWallpapersCallback = onWallpapers
        this.onVpnCallback = onVpn
        this.onAmbientCallback = onAmbient
        this.onSettingsCallback = onSettings
        this.onLaunchRecentCallback = onLaunchRecent
        this.onCloseCallback = onClose

        renderVpnStatus(vpnActive)
        renderRecentApps(catalog, recentAppsStore)

        val slideStartPx = -AppTileRenderer.dpToPx(context, SLIDE_OFFSET_DP)
        binding.sidebarPanel.animate().cancel()
        binding.sidebarPanel.translationX = slideStartPx
        binding.sidebarPanel.alpha = 0.4f
        binding.sidebarPanel.animate()
            .translationX(0f)
            .alpha(1.0f)
            .setDuration(SLIDE_DURATION_MS)
            .setInterpolator(slideInterpolator)
            .start()

        binding.sidebarItemInputs.requestFocus()
    }

    fun close() {
        val callback = onCloseCallback
        clearRefs()
        binding.sidebarRecentsContainer.removeAllViews()
        callback?.invoke()
    }

    override fun onDetachedFromWindow() {
        clearRefs()
        binding.sidebarRecentsContainer.removeAllViews()
        super.onDetachedFromWindow()
    }

    private fun clearRefs() {
        onInputsCallback = null
        onSmartDevicesCallback = null
        onHeatingCallback = null
        onCamerasCallback = null
        onWallpapersCallback = null
        onVpnCallback = null
        onAmbientCallback = null
        onSettingsCallback = null
        onLaunchRecentCallback = null
        onCloseCallback = null
    }

    private fun renderVpnStatus(vpnActive: Boolean) {
        binding.sidebarVpnStatus.setText(if (vpnActive) R.string.vpn_on else R.string.vpn_off)
        binding.sidebarVpnStatus.tag = vpnActive
        applyVpnStatusTint(hasFocus = binding.sidebarItemVpn.hasFocus(), vpnActive = vpnActive)
    }

    private fun renderRecentApps(catalog: AppCatalogRepository, recentAppsStore: RecentAppsStore) {
        val container = binding.sidebarRecentsContainer
        container.removeAllViews()

        val allAppsByPkg = catalog.listAllLaunchableApps(includeDockHelpers = true).associateBy { it.packageName }
        val recentPkgs = recentAppsStore.getRecentPackages()
        val recentApps = recentPkgs.mapNotNull { allAppsByPkg[it] }

        if (recentApps.isEmpty()) {
            binding.sidebarRecentsEmpty.visibility = View.VISIBLE
            return
        }
        binding.sidebarRecentsEmpty.visibility = View.GONE

        val inflater = LayoutInflater.from(context)
        val pm = context.packageManager
        val focusedColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidSidebarFocusText, R.color.bg_obsidian_card)
        val normalColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidTextSecondary, R.color.text_secondary_light)

        for (app in recentApps) {
            val rowBinding = ItemSidebarRecentBinding.inflate(inflater, container, false)
            val appIcon = try {
                pm.getApplicationIcon(app.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            if (appIcon != null) {
                rowBinding.sidebarAppIcon.setImageDrawable(appIcon)
            } else {
                rowBinding.sidebarAppIcon.setImageResource(R.drawable.ic_dock_settings)
            }
            rowBinding.sidebarAppLabel.text = app.label
            rowBinding.root.tag = app.packageName
            rowBinding.root.setOnFocusChangeListener { _, hasFocus ->
                rowBinding.sidebarAppLabel.setTextColor(if (hasFocus) focusedColor else normalColor)
            }
            rowBinding.root.setOnClickListener {
                val launchCb = onLaunchRecentCallback
                close()
                launchCb?.invoke(app)
            }
            attachCloseOnRightKey(rowBinding.root)
            container.addView(rowBinding.root)
        }
    }

    private fun setupQuickRow(
        row: View,
        icon: ImageView,
        label: TextView,
        extraLabel: TextView? = null,
        onClick: () -> Unit
    ) {
        val focusedColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidSidebarFocusText, R.color.bg_obsidian_card)
        val normalTextColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidTextSecondary, R.color.text_secondary_light)
        icon.setColorFilter(normalTextColor)

        row.setOnFocusChangeListener { _, hasFocus ->
            icon.setColorFilter(if (hasFocus) focusedColor else normalTextColor)
            label.setTextColor(if (hasFocus) focusedColor else normalTextColor)
            if (extraLabel != null) {
                val vpnOn = (extraLabel.tag as? Boolean) == true
                applyVpnStatusTint(hasFocus, vpnOn)
            }
        }
        row.setOnClickListener { onClick() }
        attachCloseOnRightKey(row)
    }

    private fun applyVpnStatusTint(hasFocus: Boolean, vpnActive: Boolean) {
        val color = when {
            hasFocus -> ThemeStore.resolveAttrColor(context, R.attr.dandroidSidebarFocusText, R.color.bg_obsidian_card)
            vpnActive -> ThemeStore.resolveAttrColor(context, R.attr.dandroidStatusPositive, R.color.vpn_emerald_text)
            else -> ThemeStore.resolveAttrColor(context, R.attr.dandroidTextMuted, R.color.text_muted_light)
        }
        binding.sidebarVpnStatus.setTextColor(color)
    }

    private fun attachCloseOnRightKey(view: View) {
        view.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
                close()
                true
            } else {
                false
            }
        }
    }

    companion object {
        private const val SLIDE_OFFSET_DP = 280f
        private const val SLIDE_DURATION_MS = 200L
    }
}