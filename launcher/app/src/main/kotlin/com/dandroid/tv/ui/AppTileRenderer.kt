package com.dandroid.tv.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.model.DockAppSpec
import com.dandroid.tv.model.DockItemId

/**
 * Shared renderer for the unified Apple tvOS-style 16:9 landscape cards used across both the
 * floating Dock and the sliding 6-column App Drawer.
 */
internal object AppTileRenderer {

    private const val FOCUS_SCALE = 1.09f
    private const val FOCUS_ANIM_MS = 140L
    private const val CARD_CORNER_DP = 14f
    private val focusInterpolator = DecelerateInterpolator()

    fun resolveLeanbackBanners(
        pm: PackageManager,
        packageNames: Collection<String>
    ): Map<String, Drawable> {
        val wanted = packageNames.toSet()
        val banners = HashMap<String, Drawable>(wanted.size)
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolveInfos = try {
            pm.queryIntentActivities(query, 0)
        } catch (_: RuntimeException) {
            emptyList()
        }

        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg !in wanted || banners.containsKey(pkg)) continue
            val banner = try {
                info.activityInfo.loadBanner(pm) ?: info.activityInfo.applicationInfo?.loadBanner(pm)
            } catch (_: RuntimeException) {
                null
            }
            if (banner != null) {
                banners[pkg] = banner
            }
        }

        for (pkg in wanted) {
            if (banners.containsKey(pkg)) continue
            val appBanner = try {
                pm.getApplicationBanner(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            if (appBanner != null) {
                banners[pkg] = appBanner
            }
        }
        return banners
    }

    fun inflateUnifiedTile(
        inflater: LayoutInflater,
        parent: ViewGroup,
        title: String,
        packageName: String,
        spec: DockAppSpec?,
        bannerDrawable: Drawable?,
        pm: PackageManager,
        showVpnDot: Boolean,
        isMovingTile: Boolean,
        onFocusChanged: (Boolean) -> Unit = {}
    ): View {
        val themedContext = ThemeStore.ensureThemedContext(parent.context)
        val themedInflater = if (inflater.context === themedContext) inflater else inflater.cloneInContext(themedContext)
        val tile = themedInflater.inflate(R.layout.item_tv_app_tile, parent, false)
        val context = themedContext
        val cardContainer = tile.findViewById<View>(R.id.tileCardContainer)
        val bannerView = tile.findViewById<ImageView>(R.id.tileBanner)
        val iconView = tile.findViewById<ImageView>(R.id.tileIcon)
        val moveRing = tile.findViewById<View>(R.id.tileMoveRing)
        val focusRing = tile.findViewById<View>(R.id.tileFocusRing)
        focusRing.background = PrismFocusRingDrawable(context)
        val vpnDot = tile.findViewById<View>(R.id.vpnDot)
        val labelView = tile.findViewById<TextView>(R.id.tileLabel)

        val cornerRadiusPx = dpToPx(context, CARD_CORNER_DP)
        applyRoundedOutline(bannerView, cornerRadiusPx)

        val bannerRes = customBannerResForPackage(packageName) ?: when (spec?.id) {
            DockItemId.PXPLAY -> R.drawable.banner_pxplay
            DockItemId.LUNA -> R.drawable.banner_luna
            else -> null
        }
        val resolvedBanner = bannerRes?.let {
            ContextCompat.getDrawable(context, it)
        } ?: bannerDrawable

        if (resolvedBanner != null) {
            cardContainer.setBackgroundResource(R.drawable.bg_drawer_tile)
            bannerView.setImageDrawable(resolvedBanner)
            bannerView.visibility = View.VISIBLE
            iconView.visibility = View.GONE
        } else if (spec != null) {
            cardContainer.setBackgroundResource(tileBackgroundRes(spec.id))
            bannerView.visibility = View.GONE
            iconView.visibility = View.VISIBLE
            iconView.setImageResource(tileIconRes(spec.iconResName))
        } else {
            cardContainer.setBackgroundResource(R.drawable.bg_drawer_tile)
            bannerView.visibility = View.GONE
            iconView.visibility = View.VISIBLE
            val appIcon = try {
                pm.getApplicationIcon(packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            if (appIcon != null) {
                iconView.setImageDrawable(appIcon)
            } else {
                iconView.setImageResource(R.drawable.ic_dock_settings)
            }
        }

        moveRing.visibility = if (isMovingTile) View.VISIBLE else View.GONE
        vpnDot.visibility = if (showVpnDot) View.VISIBLE else View.GONE
        labelView.text = title
        tile.contentDescription = if (spec != null) "$title. ${spec.subtitle}" else title

        val liftPx = -dpToPx(context, 4f)
        val focusedColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidTextPrimary, R.color.text_primary_light)
        val unfocusedColor = ThemeStore.resolveAttrColor(context, R.attr.dandroidTextSecondary, R.color.text_secondary_light)
        val isLight = ThemeStore(context.applicationContext).resolveActivePalette().isLight
        labelView.setTextColor(unfocusedColor)
        if (isLight) {
            labelView.setShadowLayer(0f, 0f, 0f, 0)
        } else {
            labelView.setShadowLayer(4f, 0f, 1f, 0x99000000.toInt())
        }

        tile.setOnFocusChangeListener { _, hasFocus ->
            onFocusChanged(hasFocus)
            cardContainer.animate().cancel()
            cardContainer.animate()
                .scaleX(if (hasFocus) FOCUS_SCALE else 1.0f)
                .scaleY(if (hasFocus) FOCUS_SCALE else 1.0f)
                .translationY(if (hasFocus) liftPx else 0f)
                .setDuration(FOCUS_ANIM_MS)
                .setInterpolator(focusInterpolator)
                .start()
            tile.translationZ = if (hasFocus) dpToPx(context, 10f) else 0f
            labelView.setTextColor(if (hasFocus) focusedColor else unfocusedColor)
            labelView.setTypeface(null, if (hasFocus) Typeface.BOLD else Typeface.NORMAL)
        }

        return tile
    }

    fun applyRoundedOutline(view: View, cornerRadiusPx: Float) {
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) {
                outline.setRoundRect(0, 0, target.width, target.height, cornerRadiusPx)
            }
        }
    }

    fun dpToPx(context: Context, dp: Float): Float =
        dp * context.resources.displayMetrics.density

    internal fun customBannerResForPackage(packageName: String): Int? = when (packageName) {
        "psplay.grill.com", "psplay.grill.com.free", "com.grill.psplay" -> R.drawable.banner_pxplay
        "com.amazon.spiderpork", "com.amazon.luna" -> R.drawable.banner_luna
        else -> null
    }

    private fun tileBackgroundRes(id: DockItemId): Int = when (id) {
        DockItemId.TIVIMATE -> R.drawable.bg_tile_tivimate
        DockItemId.IPLAYER -> R.drawable.bg_tile_iplayer
        DockItemId.PRIME -> R.drawable.bg_tile_prime
        DockItemId.YOUTUBE -> R.drawable.bg_tile_youtube
        DockItemId.PXPLAY -> R.drawable.bg_tile_pxplay
        DockItemId.LUNA -> R.drawable.bg_tile_luna
        DockItemId.SURFSHARK -> R.drawable.bg_tile_surfshark
        DockItemId.SETTINGS -> R.drawable.bg_tile_utility
    }

    private fun tileIconRes(iconResName: String): Int = when (iconResName) {
        "ic_dock_tivimate" -> R.drawable.ic_dock_tivimate
        "ic_dock_iplayer" -> R.drawable.ic_dock_iplayer
        "ic_dock_prime" -> R.drawable.ic_dock_prime
        "ic_dock_youtube" -> R.drawable.ic_dock_youtube
        "ic_dock_pxplay" -> R.drawable.ic_dock_pxplay
        "ic_dock_luna" -> R.drawable.ic_dock_luna
        "ic_dock_surfshark" -> R.drawable.ic_dock_surfshark
        "ic_dock_settings" -> R.drawable.ic_dock_settings
        else -> R.drawable.ic_dock_settings
    }
}