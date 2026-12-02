package com.dandroid.tv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.model.DockAppSpec
import com.dandroid.tv.model.DockItemId
import kotlin.math.roundToInt

/**
 * Populates the floating Layout C dock (7 core apps, non-focusable vertical divider before
 * [DockItemId.SETTINGS], and Settings utility), manages D-pad focus animations, delegates
 * D-pad Down into the Apple tvOS App Drawer, and toggles VPN emerald micro-dots.
 */
class DockController(
    private val container: LinearLayout,
    private val onItemClick: (DockItemId) -> Unit,
    private val onItemLongPress: (DockItemId) -> Unit,
    private val onMoveDown: (columnIndex: Int) -> Unit = {}
) {

    private val tilesById = LinkedHashMap<DockItemId, View>()
    private val specsById = LinkedHashMap<DockItemId, DockAppSpec>()
    private var lastFocusedId: DockItemId = DockItemId.TIVIMATE
    private val focusInterpolator = DecelerateInterpolator()

    /** Renders [apps] into [container], inserting a non-focusable divider before [DockItemId.SETTINGS]. */
    fun bind(apps: List<DockAppSpec>, vpnActive: Boolean) {
        container.removeAllViews()
        tilesById.clear()
        specsById.clear()

        val inflater = LayoutInflater.from(container.context)
        for ((index, spec) in apps.withIndex()) {
            if (spec.id == DockItemId.SETTINGS) {
                container.addView(createDividerView(container.context))
            }
            val tile = createTileView(inflater, spec, index)
            tilesById[spec.id] = tile
            specsById[spec.id] = spec
            container.addView(tile)
        }

        updateVpnIndicator(vpnActive)
    }

    /** Requests focus on the default TiviMate tile. */
    fun focusDefault(): Boolean = focusItem(DockItemId.TIVIMATE)

    /** Requests focus on the tile matching [id] (falling back to the first focusable tile). */
    fun focusItem(id: DockItemId): Boolean {
        val spec = specsById[id] ?: specsById.values.firstOrNull() ?: return false
        val tile = tilesById[spec.id] ?: return false
        lastFocusedId = spec.id
        return tile.requestFocus() || tile.requestFocusFromTouch()
    }

    /** Restores focus to the last focused dock item, or defaults to TiviMate. */
    fun focusLastOrDefault(): Boolean = focusItem(lastFocusedId)

    /** Toggles emerald VPN micro-dot visibility on VPN-aware tiles (`TIVIMATE` & `SURFSHARK`). */
    fun updateVpnIndicator(vpnActive: Boolean) {
        for ((id, tile) in tilesById) {
            val spec = specsById[id] ?: continue
            val vpnDot = tile.findViewById<View>(R.id.vpnDot) ?: continue
            vpnDot.visibility = if (spec.showVpnDot && vpnActive) View.VISIBLE else View.GONE
        }
    }

    private fun createTileView(inflater: LayoutInflater, spec: DockAppSpec, logicalIndex: Int): View {
        val tile = inflater.inflate(R.layout.item_dock_app, container, false)
        val squircleContainer = tile.findViewById<View>(R.id.tileSquircleContainer)
        val squircleBg = tile.findViewById<View>(R.id.tileSquircleBg)
        val iconView = tile.findViewById<ImageView>(R.id.tileIcon)
        val labelView = tile.findViewById<TextView>(R.id.tileLabel)

        tile.tag = spec.id
        tile.contentDescription = "${spec.title}. ${spec.subtitle}"
        squircleBg.setBackgroundResource(tileBackgroundRes(spec.id))
        iconView.setImageResource(tileIconRes(spec.iconResName))
        labelView.text = spec.title

        val liftPx = -dpToPx(container.context, 4f)
        val focusedTextColor = ContextCompat.getColor(container.context, R.color.text_primary_light)
        val defaultTextColor = ContextCompat.getColor(container.context, R.color.text_secondary_light)

        tile.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                lastFocusedId = spec.id
            }
            squircleContainer.animate().cancel()
            squircleContainer.animate()
                .scaleX(if (hasFocus) FOCUS_SCALE else 1.0f)
                .scaleY(if (hasFocus) FOCUS_SCALE else 1.0f)
                .translationY(if (hasFocus) liftPx else 0f)
                .setDuration(FOCUS_ANIM_MS)
                .setInterpolator(focusInterpolator)
                .start()
            tile.translationZ = if (hasFocus) dpToPx(container.context, 6f) else 0f
            labelView.setTextColor(if (hasFocus) focusedTextColor else defaultTextColor)
        }

        tile.setOnClickListener {
            onItemClick(spec.id)
        }

        tile.setOnLongClickListener {
            onItemLongPress(spec.id)
            true
        }

        tile.setOnKeyListener { view, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                onMoveDown(logicalIndex.coerceAtMost(MAX_DRAWER_COLUMN))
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

        return tile
    }

    private fun createDividerView(context: Context): View {
        val widthPx = dpToPx(context, 1f).roundToInt().coerceAtLeast(1)
        val heightPx = dpToPx(context, 36f).roundToInt()
        val marginPx = dpToPx(context, 6f).roundToInt()
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx).apply {
                marginStart = marginPx
                marginEnd = marginPx
            }
            setBackgroundColor(DIVIDER_COLOR)
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            isLongClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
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

    private fun dpToPx(context: Context, dp: Float): Float =
        dp * context.resources.displayMetrics.density

    companion object {
        private const val FOCUS_SCALE = 1.12f
        private const val FOCUS_ANIM_MS = 140L
        private const val DIVIDER_COLOR = 0x33FFFFFF
        private const val MAX_DRAWER_COLUMN = 5
    }
}