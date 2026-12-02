package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.model.InstalledApp

/**
 * Persists user-customized ordering for the 6-slot floating Dock and the App Drawer grid.
 * Encodes ordered package lists cleanly in SharedPreferences without JSON reflection.
 */
class TileLayoutStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDockKeys(): List<String> {
        val raw = prefs.getString(KEY_DOCK_ORDER, null)
        if (raw.isNullOrBlank()) return DEFAULT_DOCK_KEYS
        val parsed = decodeKeys(raw).take(MAX_DOCK_SLOTS)
        return if (parsed.isEmpty()) DEFAULT_DOCK_KEYS else parsed
    }

    fun saveDockKeys(keys: List<String>) {
        val sanitized = keys.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_DOCK_SLOTS)
        if (sanitized.isEmpty()) return
        prefs.edit().putString(KEY_DOCK_ORDER, encodeKeys(sanitized)).apply()
    }

    fun getDrawerOrderKeys(): List<String> {
        val raw = prefs.getString(KEY_DRAWER_ORDER, null)
        return if (raw.isNullOrBlank()) emptyList() else decodeKeys(raw)
    }

    fun saveDrawerOrderKeys(keys: List<String>) {
        val sanitized = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit().putString(KEY_DRAWER_ORDER, encodeKeys(sanitized)).apply()
    }

    fun moveDockItem(fromIndex: Int, toIndex: Int): List<String> {
        val current = getDockKeys().toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) {
            return current
        }
        val moved = current.removeAt(fromIndex)
        current.add(toIndex, moved)
        saveDockKeys(current)
        return current
    }

    /**
     * Pins [packageName] to the dock. If the dock already has [MAX_DOCK_SLOTS] items, replaces
     * [replaceSlotIndex] (defaulting to the last slot) and moves the displaced package to the
     * front of the drawer order.
     */
    fun pinToDock(packageName: String, replaceSlotIndex: Int? = null): List<String> {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return getDockKeys()

        val current = getDockKeys().toMutableList()
        if (pkg in current) return current

        var displacedPkg: String? = null
        if (current.size < MAX_DOCK_SLOTS) {
            val insertIdx = replaceSlotIndex?.coerceIn(0, current.size) ?: current.size
            current.add(insertIdx, pkg)
        } else {
            val slot = (replaceSlotIndex ?: (current.size - 1)).coerceIn(0, current.lastIndex)
            displacedPkg = current[slot]
            current[slot] = pkg
        }
        saveDockKeys(current)

        val drawerKeys = getDrawerOrderKeys().toMutableList()
        drawerKeys.remove(pkg)
        if (displacedPkg != null && displacedPkg !in drawerKeys) {
            drawerKeys.add(0, displacedPkg)
        }
        saveDrawerOrderKeys(drawerKeys)
        return current
    }

    fun removeFromDock(packageName: String): List<String> {
        val current = getDockKeys().toMutableList()
        if (current.size <= 1 || !current.remove(packageName)) {
            return current
        }
        saveDockKeys(current)

        val drawerKeys = getDrawerOrderKeys().toMutableList()
        if (packageName !in drawerKeys) {
            drawerKeys.add(0, packageName)
            saveDrawerOrderKeys(drawerKeys)
        }
        return current
    }

    fun moveDrawerItem(orderedApps: List<InstalledApp>, fromIndex: Int, toIndex: Int): List<String> {
        val keys = orderedApps.map { it.packageName }.toMutableList()
        if (fromIndex !in keys.indices || toIndex !in keys.indices || fromIndex == toIndex) {
            return keys
        }
        val moved = keys.removeAt(fromIndex)
        keys.add(toIndex, moved)
        saveDrawerOrderKeys(keys)
        return keys
    }

    fun moveDrawerItemToTop(orderedApps: List<InstalledApp>, packageName: String): List<String> {
        val index = orderedApps.indexOfFirst { it.packageName == packageName }
        return if (index > 0) moveDrawerItem(orderedApps, index, 0) else orderedApps.map { it.packageName }
    }

    fun resetDefaults() {
        prefs.edit()
            .remove(KEY_DOCK_ORDER)
            .remove(KEY_DRAWER_ORDER)
            .apply()
    }

    private fun encodeKeys(keys: List<String>): String = keys.joinToString(DELIMITER)

    private fun decodeKeys(raw: String): List<String> =
        raw.split(DELIMITER).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    companion object {
        const val MAX_DOCK_SLOTS = 6
        private const val PREFS_NAME = "dandroid_tile_layout_prefs"
        private const val KEY_DOCK_ORDER = "dock_order"
        private const val KEY_DRAWER_ORDER = "drawer_order"
        private const val DELIMITER = "\u001F"

        val DEFAULT_DOCK_KEYS = listOf(
            "ar.tvplayer.tv",
            "uk.co.freeview.bbc",
            "com.amazon.amazonvideo.livingroom",
            "com.google.android.youtube.tv",
            "psplay.grill.com",
            "com.amazon.spiderpork"
        )
    }
}