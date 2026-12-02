package com.dandroid.tv.ui

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ScrollView
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.model.InstalledApp

/**
 * Renders the 6-column Apple tvOS-style App Drawer below the Dock using identical unified cards
 * with generous negative space, Leanback banners, O(1) live D-pad rearrangement, and left Sidebar hook.
 */
class AppDrawerController(
    private val scrollView: ScrollView,
    private val grid: GridLayout,
    private val pm: PackageManager,
    private val catalog: AppCatalogRepository,
    private val onAppClick: (InstalledApp) -> Unit,
    private val onAppLongPress: (Int, InstalledApp) -> Unit,
    private val onCollapseToDock: () -> Unit,
    private val onOpenSidebar: () -> Unit = {},
    private val onMoveReorder: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    private val onMoveModeChanged: (Boolean) -> Unit = {},
    private val customBannerLookup: ((String) -> Drawable?)? = null
) {

    private val tileViews = mutableListOf<View>()
    private val boundApps = mutableListOf<InstalledApp>()
    private var focusEnabled: Boolean = false
    private var vpnActive: Boolean = false

    internal var isMoveMode: Boolean = false
        private set
    private var movingIndex: Int = -1

    fun bind(apps: List<InstalledApp>, isVpnActive: Boolean = vpnActive) {
        vpnActive = isVpnActive
        boundApps.clear()
        boundApps.addAll(apps)
        renderTiles()
    }

    fun updateVpnIndicator(isVpnActive: Boolean) {
        vpnActive = isVpnActive
        if (tileViews.isEmpty()) return
        for ((index, tile) in tileViews.withIndex()) {
            val app = boundApps.getOrNull(index) ?: continue
            val spec = catalog.findSpecForPackage(app.packageName)
            tile.findViewById<View>(R.id.vpnDot)?.visibility =
                if (spec?.showVpnDot == true && vpnActive) View.VISIBLE else View.GONE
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

    fun focusIndex(index: Int): Boolean {
        if (tileViews.isEmpty()) return false
        setDrawerFocusable(true)
        val target = tileViews[index.coerceIn(0, tileViews.lastIndex)]
        return target.requestFocus() || target.requestFocusFromTouch()
    }

    fun startMoveMode(index: Int) {
        if (index !in boundApps.indices) return
        if (movingIndex in tileViews.indices) {
            tileViews[movingIndex].findViewById<View>(R.id.tileMoveRing)?.visibility = View.GONE
        }
        isMoveMode = true
        movingIndex = index
        tileViews[index].findViewById<View>(R.id.tileMoveRing)?.visibility = View.VISIBLE
        onMoveModeChanged(true)
        focusIndex(movingIndex)
    }

    fun exitMoveMode() {
        if (!isMoveMode) return
        val restoredIndex = movingIndex.coerceIn(0, (boundApps.size - 1).coerceAtLeast(0))
        if (movingIndex in tileViews.indices) {
            tileViews[movingIndex].findViewById<View>(R.id.tileMoveRing)?.visibility = View.GONE
        }
        isMoveMode = false
        movingIndex = -1
        onMoveModeChanged(false)
        if (boundApps.isNotEmpty() && focusEnabled) {
            focusIndex(restoredIndex)
        }
    }

    fun tileCount(): Int = tileViews.size

    fun currentApps(): List<InstalledApp> = boundApps.toList()

    private fun renderTiles() {
        grid.removeAllViews()
        tileViews.clear()
        if (boundApps.isEmpty()) return

        val inflater = LayoutInflater.from(grid.context)
        val bannerMap = AppTileRenderer.resolveLeanbackBanners(pm, boundApps.map { it.packageName })
        val horizontalMarginPx = AppTileRenderer.dpToPx(grid.context, TILE_HORIZONTAL_MARGIN_DP).toInt()
        val bottomMarginPx = AppTileRenderer.dpToPx(grid.context, TILE_BOTTOM_MARGIN_DP).toInt()

        for ((index, app) in boundApps.withIndex()) {
            val spec = catalog.findSpecForPackage(app.packageName)
            val banner = customBannerLookup?.invoke(app.packageName) ?: bannerMap[app.packageName]
            val tile = AppTileRenderer.inflateUnifiedTile(
                inflater = inflater,
                parent = grid,
                title = app.label,
                packageName = app.packageName,
                spec = spec,
                bannerDrawable = banner,
                pm = pm,
                showVpnDot = spec?.showVpnDot == true && vpnActive,
                isMovingTile = isMoveMode && index == movingIndex
            )
            // GridLayout.LayoutParams ignores layout_marginHorizontal in XML on API 30; enforce explicitly.
            val gridLp = (tile.layoutParams as? GridLayout.LayoutParams) ?: GridLayout.LayoutParams(
                tile.layoutParams ?: ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            gridLp.leftMargin = horizontalMarginPx
            gridLp.rightMargin = horizontalMarginPx
            gridLp.bottomMargin = bottomMarginPx
            tile.layoutParams = gridLp
            tile.tag = app.packageName
            tile.isFocusable = focusEnabled
            tile.isFocusableInTouchMode = focusEnabled

            tile.setOnClickListener {
                if (isMoveMode) {
                    exitMoveMode()
                } else {
                    val idx = tileViews.indexOf(tile)
                    boundApps.getOrNull(idx)?.let(onAppClick)
                }
            }

            tile.setOnLongClickListener {
                if (!isMoveMode) {
                    val idx = tileViews.indexOf(tile)
                    val currentApp = boundApps.getOrNull(idx)
                    if (currentApp != null) {
                        onAppLongPress(idx, currentApp)
                    }
                }
                true
            }

            tile.setOnKeyListener { view, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val idx = tileViews.indexOf(view)
                if (idx < 0) return@setOnKeyListener false

                if (isMoveMode) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            swapMovingTile(movingIndex - 1)
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            swapMovingTile(movingIndex + 1)
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            swapMovingTile(movingIndex - COLUMN_COUNT)
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            swapMovingTile(movingIndex + COLUMN_COUNT)
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER,
                        KeyEvent.KEYCODE_BACK -> {
                            exitMoveMode()
                            return@setOnKeyListener true
                        }
                    }
                }

                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (idx < COLUMN_COUNT) {
                            onCollapseToDock()
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (idx % COLUMN_COUNT == 0) {
                            onOpenSidebar()
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.isLongPress && event.repeatCount == 1) {
                            view.performLongClick()
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }

            tileViews += tile
            grid.addView(tile)
        }
    }

    private fun swapMovingTile(targetIndex: Int) {
        if (targetIndex !in boundApps.indices || targetIndex == movingIndex) return
        val fromIndex = movingIndex
        val movedApp = boundApps.removeAt(fromIndex)
        boundApps.add(targetIndex, movedApp)

        val movingView = tileViews.removeAt(fromIndex)
        tileViews.add(targetIndex, movingView)

        // Reset GridLayout auto-assignment specs before re-inserting so rows/cols recompute cleanly
        val oldParams = movingView.layoutParams as? ViewGroup.MarginLayoutParams
        val freshParams = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED)
        ).apply {
            if (oldParams != null) {
                width = oldParams.width
                height = oldParams.height
                leftMargin = oldParams.leftMargin
                rightMargin = oldParams.rightMargin
                topMargin = oldParams.topMargin
                bottomMargin = oldParams.bottomMargin
            }
        }
        grid.removeViewAt(fromIndex)
        grid.addView(movingView, targetIndex, freshParams)

        movingIndex = targetIndex
        movingView.requestFocus()
        onMoveReorder(fromIndex, targetIndex)
    }

    companion object {
        const val COLUMN_COUNT = 6
        private const val TILE_HORIZONTAL_MARGIN_DP = 11f
        private const val TILE_BOTTOM_MARGIN_DP = 16f
    }
}