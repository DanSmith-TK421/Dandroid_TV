package com.dandroid.tv.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.model.InstalledApp

/**
 * Renders the 6-column Apple tvOS-style App Drawer below the floating dock, preferring
 * Android TV Leanback banners inside rounded 16:9 tiles with crisp focus scaling and
 * smooth D-pad transitions back to the dock.
 */
class AppDrawerController(
    private val scrollView: ScrollView,
    private val grid: GridLayout,
    private val pm: PackageManager,
    private val onAppClick: (InstalledApp) -> Unit,
    private val onAppLongPress: (InstalledApp) -> Unit,
    private val onCollapseToDock: () -> Unit,
    private val customBannerLookup: ((String) -> Drawable?)? = null
) {

    private val tileViews = mutableListOf<View>()
    private val focusInterpolator = DecelerateInterpolator()
    private var focusEnabled: Boolean = false

    fun bind(apps: List<InstalledApp>) {
        grid.removeAllViews()
        tileViews.clear()

        val context = grid.context
        val inflater = LayoutInflater.from(context)
        val bannerMap = resolveLeanbackBanners(apps)
        val cornerRadiusPx = dpToPx(context, CARD_CORNER_DP)
        val liftPx = -dpToPx(context, 4f)
        val focusedColor = ContextCompat.getColor(context, R.color.text_primary_light)

        for ((index, app) in apps.withIndex()) {
            val tile = inflater.inflate(R.layout.item_drawer_app, grid, false)
            val cardContainer = tile.findViewById<View>(R.id.drawerCardContainer)
            val bannerView = tile.findViewById<ImageView>(R.id.drawerBanner)
            val iconView = tile.findViewById<ImageView>(R.id.drawerIcon)
            val labelView = tile.findViewById<TextView>(R.id.drawerLabel)

            applyRoundedOutline(bannerView, cornerRadiusPx)

            val bannerDrawable = customBannerLookup?.invoke(app.packageName) ?: bannerMap[app.packageName]
            if (bannerDrawable != null) {
                bannerView.setImageDrawable(bannerDrawable)
                bannerView.visibility = View.VISIBLE
                iconView.visibility = View.GONE
            } else {
                val appIcon = try {
                    pm.getApplicationIcon(app.packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
                bannerView.visibility = View.GONE
                iconView.visibility = View.VISIBLE
                if (appIcon != null) {
                    iconView.setImageDrawable(appIcon)
                } else {
                    iconView.setImageResource(R.drawable.ic_dock_settings)
                }
            }

            labelView.text = app.label
            tile.tag = app.packageName
            tile.contentDescription = app.label
            tile.isFocusable = focusEnabled
            tile.isFocusableInTouchMode = focusEnabled

            tile.setOnFocusChangeListener { _, hasFocus ->
                cardContainer.animate().cancel()
                cardContainer.animate()
                    .scaleX(if (hasFocus) FOCUS_SCALE else 1.0f)
                    .scaleY(if (hasFocus) FOCUS_SCALE else 1.0f)
                    .translationY(if (hasFocus) liftPx else 0f)
                    .setDuration(FOCUS_ANIM_MS)
                    .setInterpolator(focusInterpolator)
                    .start()
                tile.translationZ = if (hasFocus) dpToPx(context, 10f) else 0f
                labelView.setTextColor(if (hasFocus) focusedColor else LABEL_UNFOCUSED_COLOR)
                labelView.setTypeface(null, if (hasFocus) Typeface.BOLD else Typeface.NORMAL)
            }

            tile.setOnClickListener {
                onAppClick(app)
            }

            tile.setOnLongClickListener {
                onAppLongPress(app)
                true
            }

            tile.setOnKeyListener { view, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    index < COLUMN_COUNT
                ) {
                    onCollapseToDock()
                    return@setOnKeyListener true
                }
                val isConfirmKey = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (isConfirmKey &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    event.isLongPress &&
                    event.repeatCount == 1
                ) {
                    view.performLongClick()
                } else {
                    false
                }
            }

            tileViews += tile
            grid.addView(tile)
        }
    }

    fun setDrawerFocusable(enabled: Boolean) {
        focusEnabled = enabled
        grid.descendantFocusability =
            if (enabled) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        for (tile in tileViews) {
            tile.isFocusable = enabled
            tile.isFocusableInTouchMode = enabled
        }
    }

    fun focusRowZeroColumn(columnIndex: Int = 0): Boolean {
        if (tileViews.isEmpty()) return false
        setDrawerFocusable(true)
        scrollView.scrollTo(0, 0)
        val maxRowZeroIndex = (tileViews.size - 1).coerceAtMost(COLUMN_COUNT - 1)
        val target = tileViews[columnIndex.coerceIn(0, maxRowZeroIndex)]
        return target.requestFocus() || target.requestFocusFromTouch()
    }

    fun tileCount(): Int = tileViews.size

    private fun resolveLeanbackBanners(apps: List<InstalledApp>): Map<String, Drawable> {
        val banners = HashMap<String, Drawable>(apps.size)
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolveInfos = try {
            pm.queryIntentActivities(query, 0)
        } catch (_: RuntimeException) {
            emptyList()
        }
        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (banners.containsKey(pkg)) continue
            val banner = try {
                info.activityInfo.loadBanner(pm) ?: info.activityInfo.applicationInfo?.loadBanner(pm)
            } catch (_: RuntimeException) {
                null
            }
            if (banner != null) {
                banners[pkg] = banner
            }
        }

        for (app in apps) {
            if (banners.containsKey(app.packageName)) continue
            val appBanner = try {
                pm.getApplicationBanner(app.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            if (appBanner != null) {
                banners[app.packageName] = appBanner
            }
        }
        return banners
    }

    private fun applyRoundedOutline(view: View, cornerRadiusPx: Float) {
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) {
                outline.setRoundRect(0, 0, target.width, target.height, cornerRadiusPx)
            }
        }
    }

    private fun dpToPx(context: Context, dp: Float): Float =
        dp * context.resources.displayMetrics.density

    companion object {
        const val COLUMN_COUNT = 6
        private const val FOCUS_SCALE = 1.10f
        private const val FOCUS_ANIM_MS = 150L
        private const val CARD_CORNER_DP = 14f
        private const val LABEL_UNFOCUSED_COLOR = 0xB8CBD5E1.toInt()
    }
}