package com.dandroid.tv.ui

import android.content.pm.PackageManager
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import com.dandroid.tv.R
import com.dandroid.tv.model.DockTileItem

/**
 * Populates the customizable 6-slot floating Dock using unified Apple tvOS-style cards matching
 * the App Drawer proportions, supporting live O(1) D-pad tile reordering, left-edge Sidebar open,
 * and down-arrow Drawer expansion.
 */
class DockController(
    private val container: LinearLayout,
    private val pm: PackageManager,
    private val onItemClick: (DockTileItem) -> Unit,
    private val onItemLongPress: (Int, DockTileItem) -> Unit,
    private val onMoveDown: (columnIndex: Int) -> Unit = {},
    private val onOpenSidebar: () -> Unit = {},
    private val onMoveReorder: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    private val onMoveModeChanged: (Boolean) -> Unit = {}
) {

    private val tiles = mutableListOf<View>()
    private val boundItems = mutableListOf<DockTileItem>()
    private var currentVpnActive: Boolean = false
    private var lastFocusedPackage: String? = null

    internal var isMoveMode: Boolean = false
        private set
    private var movingIndex: Int = -1

    fun bind(items: List<DockTileItem>, vpnActive: Boolean) {
        currentVpnActive = vpnActive
        boundItems.clear()
        boundItems.addAll(items)
        renderTiles()
    }

    fun focusDefault(): Boolean = focusIndex(0)

    fun focusItemByPackage(packageName: String): Boolean {
        val idx = boundItems.indexOfFirst { it.packageName == packageName }
        return if (idx >= 0) focusIndex(idx) else focusDefault()
    }

    fun focusIndex(index: Int): Boolean {
        if (tiles.isEmpty()) return false
        val safeIdx = index.coerceIn(0, tiles.lastIndex)
        lastFocusedPackage = boundItems[safeIdx].packageName
        val tile = tiles[safeIdx]
        return tile.requestFocus() || tile.requestFocusFromTouch()
    }

    fun focusLastOrDefault(): Boolean {
        val pkg = lastFocusedPackage
        return if (pkg != null) focusItemByPackage(pkg) else focusDefault()
    }

    fun updateVpnIndicator(vpnActive: Boolean) {
        currentVpnActive = vpnActive
        for ((index, tile) in tiles.withIndex()) {
            val item = boundItems.getOrNull(index) ?: continue
            val vpnDot = tile.findViewById<View>(R.id.vpnDot) ?: continue
            vpnDot.visibility = if (item.spec?.showVpnDot == true && vpnActive) View.VISIBLE else View.GONE
        }
    }

    fun startMoveMode(index: Int) {
        if (index !in boundItems.indices) return
        if (movingIndex in tiles.indices) {
            tiles[movingIndex].findViewById<View>(R.id.tileMoveRing)?.visibility = View.GONE
        }
        isMoveMode = true
        movingIndex = index
        tiles[index].findViewById<View>(R.id.tileMoveRing)?.visibility = View.VISIBLE
        onMoveModeChanged(true)
        focusIndex(movingIndex)
    }

    fun exitMoveMode() {
        if (!isMoveMode) return
        val restoredIndex = movingIndex.coerceIn(0, (boundItems.size - 1).coerceAtLeast(0))
        if (movingIndex in tiles.indices) {
            tiles[movingIndex].findViewById<View>(R.id.tileMoveRing)?.visibility = View.GONE
        }
        isMoveMode = false
        movingIndex = -1
        onMoveModeChanged(false)
        if (boundItems.isNotEmpty()) {
            focusIndex(restoredIndex)
        }
    }

    private fun renderTiles() {
        container.removeAllViews()
        tiles.clear()
        if (boundItems.isEmpty()) return

        val inflater = LayoutInflater.from(container.context)
        val bannerMap = AppTileRenderer.resolveLeanbackBanners(pm, boundItems.map { it.packageName })

        for ((index, item) in boundItems.withIndex()) {
            val tile = AppTileRenderer.inflateUnifiedTile(
                inflater = inflater,
                parent = container,
                title = item.title,
                packageName = item.packageName,
                spec = item.spec,
                bannerDrawable = bannerMap[item.packageName],
                pm = pm,
                showVpnDot = item.spec?.showVpnDot == true && currentVpnActive,
                isMovingTile = isMoveMode && index == movingIndex,
                onFocusChanged = { hasFocus ->
                    if (hasFocus) {
                        lastFocusedPackage = item.packageName
                    }
                }
            )
            // Apple tvOS dock tiles omit text labels and sit centered inside the frosted glass pill
            tile.findViewById<View>(R.id.tileLabel)?.visibility = View.GONE
            (tile.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = 0
            tile.tag = item.packageName

            tile.setOnClickListener {
                if (isMoveMode) {
                    exitMoveMode()
                } else {
                    val idx = tiles.indexOf(tile)
                    boundItems.getOrNull(idx)?.let(onItemClick)
                }
            }

            tile.setOnLongClickListener {
                if (!isMoveMode) {
                    val idx = tiles.indexOf(tile)
                    val currentItem = boundItems.getOrNull(idx)
                    if (currentItem != null) {
                        onItemLongPress(idx, currentItem)
                    }
                }
                true
            }

            tile.setOnKeyListener { view, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val idx = tiles.indexOf(view)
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
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN -> return@setOnKeyListener true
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
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        onMoveDown(idx)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (idx == 0) {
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

            tiles += tile
            container.addView(tile)
        }
    }

    private fun swapMovingTile(targetIndex: Int) {
        if (targetIndex !in boundItems.indices || targetIndex == movingIndex) return
        val fromIndex = movingIndex
        val movedItem = boundItems.removeAt(fromIndex)
        boundItems.add(targetIndex, movedItem)

        val movingView = tiles.removeAt(fromIndex)
        tiles.add(targetIndex, movingView)
        container.removeViewAt(fromIndex)
        container.addView(movingView, targetIndex)

        movingIndex = targetIndex
        movingView.requestFocus()
        onMoveReorder(fromIndex, targetIndex)
    }
}