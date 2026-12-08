package com.dandroid.tv.data

import android.content.Context
import android.view.ContextThemeWrapper
import com.dandroid.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ThemeStoreTest {

    private lateinit var context: Context
    private lateinit var store: ThemeStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(ThemeStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = ThemeStore(context)
    }

    @Test
    fun defaultSelectionIsAuto_andTransitionsDayNightByHourOfDay() {
        assertEquals(ThemeSelection.AUTO, store.getSelection())

        for (hour in 0..23) {
            val resolved = ThemeStore.resolvePalette(ThemeSelection.AUTO, hourOfDay = hour)
            val expected = if (hour in 7..18) ResolvedPalette.APOLLO else ResolvedPalette.SONATA
            assertEquals("Hour $hour mismatch", expected, resolved)
        }

        assertEquals("Auto (Apollo)", store.formatCurrentLabel(hourOfDay = 12))
        assertEquals("Auto (Sonata)", store.formatCurrentLabel(hourOfDay = 21))
    }

    @Test
    fun explicitSelectionsPersist_andOverrideTimeOfDay() {
        store.setSelection(ThemeSelection.SUNBANK)
        assertEquals(ThemeSelection.SUNBANK, store.getSelection())
        assertEquals("Sunbank", store.formatCurrentLabel(hourOfDay = 12))
        assertEquals(ResolvedPalette.SUNBANK, store.resolveActivePalette(hourOfDay = 12))
        assertEquals(ResolvedPalette.SUNBANK, store.resolveActivePalette(hourOfDay = 23))

        store.setSelection(ThemeSelection.APOLLO)
        assertEquals(ThemeSelection.APOLLO, store.getSelection())
        assertEquals("Apollo Light", store.formatCurrentLabel(hourOfDay = 22))
        assertEquals(ResolvedPalette.APOLLO, store.resolveActivePalette(hourOfDay = 22))

        store.setSelection(ThemeSelection.SONATA)
        assertEquals(ThemeSelection.SONATA, store.getSelection())
        assertEquals("Sonata Dark", store.formatCurrentLabel(hourOfDay = 10))
        assertEquals(ResolvedPalette.SONATA, store.resolveActivePalette(hourOfDay = 10))
    }

    @Test
    fun allThreeThemesResolveDistinctSemanticColorsAndBrandMarks() {
        val sunbankCtx = ContextThemeWrapper(context, ResolvedPalette.SUNBANK.themeResId)
        val apolloCtx = ContextThemeWrapper(context, ResolvedPalette.APOLLO.themeResId)
        val sonataCtx = ContextThemeWrapper(context, ResolvedPalette.SONATA.themeResId)

        val sunbankBg = ThemeStore.resolveAttrColor(sunbankCtx, R.attr.dandroidBgBase, R.color.bg_obsidian_deep)
        val apolloBg = ThemeStore.resolveAttrColor(apolloCtx, R.attr.dandroidBgBase, R.color.bg_obsidian_deep)
        val sonataBg = ThemeStore.resolveAttrColor(sonataCtx, R.attr.dandroidBgBase, R.color.bg_obsidian_deep)

        assertEquals(0xFF072C50.toInt(), sunbankBg)
        assertEquals(0xFFF4EFEA.toInt(), apolloBg)
        assertEquals(0xFF1D1B1B.toInt(), sonataBg)

        val apolloText = ThemeStore.resolveAttrColor(apolloCtx, R.attr.dandroidTextPrimary, R.color.text_primary_light)
        val sonataText = ThemeStore.resolveAttrColor(sonataCtx, R.attr.dandroidTextPrimary, R.color.text_primary_light)
        assertEquals(0xFF1D1B1B.toInt(), apolloText)
        assertEquals(0xFFFFFFFF.toInt(), sonataText)
        assertNotEquals(apolloText, sunbankBg)

        for (palette in ResolvedPalette.entries) {
            assertTrue(palette.brandMarkResId != 0)
            assertTrue(palette.dialogThemeResId != 0)
        }
    }
}
