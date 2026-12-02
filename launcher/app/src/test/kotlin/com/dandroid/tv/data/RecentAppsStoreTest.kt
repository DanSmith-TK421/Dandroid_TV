package com.dandroid.tv.data

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RecentAppsStoreTest {

    private lateinit var store: RecentAppsStore

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("dandroid_recent_apps_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = RecentAppsStore(context)
    }

    @Test
    fun recordLaunch_deduplicatesMovesToFrontAndCapsAtFive() {
        listOf("pkg.a", "pkg.b", "pkg.c", "pkg.d", "pkg.e", "pkg.f", "pkg.b").forEach {
            store.recordLaunch(it)
        }

        assertEquals(
            listOf("pkg.b", "pkg.f", "pkg.e", "pkg.d", "pkg.c"),
            store.getRecentPackages()
        )

        store.clear()
        assertEquals(emptyList<String>(), store.getRecentPackages())
    }
}