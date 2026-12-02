package com.dandroid.tv.data

import android.content.Context

/** Stores up to [MAX_RECENTS] most recently launched app package names, newest first. */
class RecentAppsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun recordLaunch(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val current = getRecentPackages().toMutableList()
        current.remove(pkg)
        current.add(0, pkg)
        val trimmed = current.take(MAX_RECENTS)
        prefs.edit().putString(KEY_RECENTS, trimmed.joinToString(DELIMITER)).apply()
    }

    fun getRecentPackages(): List<String> {
        val raw = prefs.getString(KEY_RECENTS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(DELIMITER)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_RECENTS)
    }

    fun clear() {
        prefs.edit().remove(KEY_RECENTS).apply()
    }

    companion object {
        const val MAX_RECENTS = 5
        private const val PREFS_NAME = "dandroid_recent_apps_prefs"
        private const val KEY_RECENTS = "recent_packages"
        private const val DELIMITER = "\u001F"
    }
}