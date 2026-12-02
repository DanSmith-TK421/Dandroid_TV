package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TileLayoutStoreTest {

    private lateinit var store: TileLayoutStore

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("dandroid_tile_layout_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = TileLayoutStore(context)
    }

    @Test
    fun defaults_returnsSixDefaultCoreDockKeys() {
        val keys = store.getDockKeys()
        assertEquals(TileLayoutStore.DEFAULT_DOCK_KEYS, keys)
        assertEquals(TileLayoutStore.MAX_DOCK_SLOTS, keys.size)
    }

    @Test
    fun moveDockItem_reordersAndPersistsAcrossInstances() {
        val updated = store.moveDockItem(0, 2)
        assertEquals(
            listOf(
                "uk.co.freeview.bbc",
                "com.amazon.amazonvideo.livingroom",
                "ar.tvplayer.tv",
                "com.google.android.youtube.tv",
                "psplay.grill.com",
                "com.amazon.spiderpork"
            ),
            updated
        )
        assertEquals(updated, TileLayoutStore(RuntimeEnvironment.getApplication()).getDockKeys())
    }

    @Test
    fun pinToDock_replacesSlotAndMovesDisplacedAppToFrontOfDrawer() {
        val afterPin = store.pinToDock("com.netflix.ninja", replaceSlotIndex = 5)
        assertEquals("com.netflix.ninja", afterPin[5])
        assertEquals("com.amazon.spiderpork", store.getDrawerOrderKeys().first())

        // Removing down to 1 works, and trying to remove the final item leaves 1 item safely
        store.saveDockKeys(listOf("ar.tvplayer.tv", "com.netflix.ninja"))
        assertEquals(listOf("com.netflix.ninja"), store.removeFromDock("ar.tvplayer.tv"))
        assertEquals(listOf("com.netflix.ninja"), store.removeFromDock("com.netflix.ninja"))
    }

    @Test
    fun moveDrawerItemAndResetDefaults_workCleanly() {
        val apps = listOf(
            InstalledApp("Disney+", "com.disney.disneyplus"),
            InstalledApp("Netflix", "com.netflix.ninja"),
            InstalledApp("VLC", "org.videolan.vlc")
        )
        val reordered = store.moveDrawerItem(apps, fromIndex = 2, toIndex = 0)
        assertEquals(listOf("org.videolan.vlc", "com.disney.disneyplus", "com.netflix.ninja"), reordered)

        val toTop = store.moveDrawerItemToTop(
            listOf(
                InstalledApp("VLC", "org.videolan.vlc"),
                InstalledApp("Disney+", "com.disney.disneyplus"),
                InstalledApp("Netflix", "com.netflix.ninja")
            ),
            "com.netflix.ninja"
        )
        assertEquals(listOf("com.netflix.ninja", "org.videolan.vlc", "com.disney.disneyplus"), toTop)

        store.resetDefaults()
        assertEquals(TileLayoutStore.DEFAULT_DOCK_KEYS, store.getDockKeys())
        assertEquals(emptyList<String>(), store.getDrawerOrderKeys())
    }
}