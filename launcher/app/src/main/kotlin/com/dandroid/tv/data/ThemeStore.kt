package com.dandroid.tv.data

import android.content.Context
import android.content.SharedPreferences
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import java.util.Calendar

enum class ThemeSelection(val key: String, val shortLabel: String) {
    AUTO("auto", "Auto"),
    SUNBANK("sunbank", "Sunbank"),
    APOLLO("apollo", "Apollo Light"),
    SONATA("sonata", "Sonata Dark");

    companion object {
        fun fromKey(raw: String?): ThemeSelection =
            entries.firstOrNull { it.key == raw } ?: AUTO
    }
}

enum class ResolvedPalette(
    val key: String,
    val displayName: String,
    val isLight: Boolean,
    @StyleRes val themeResId: Int,
    @StyleRes val dialogThemeResId: Int,
    @DrawableRes val brandMarkResId: Int
) {
    SUNBANK(
        key = "sunbank",
        displayName = "Sunbank Navy & Gold",
        isLight = false,
        themeResId = R.style.Theme_DandroidTv_Sunbank,
        dialogThemeResId = R.style.Theme_DandroidTv_Dialog_Sunbank,
        brandMarkResId = R.drawable.ic_dandroid_mark_sunbank
    ),
    APOLLO(
        key = "apollo",
        displayName = "Apollo Crimson & Cream",
        isLight = true,
        themeResId = R.style.Theme_DandroidTv_Apollo,
        dialogThemeResId = R.style.Theme_DandroidTv_Dialog_Apollo,
        brandMarkResId = R.drawable.ic_dandroid_mark_apollo
    ),
    SONATA(
        key = "sonata",
        displayName = "Sonata Coral & Charcoal",
        isLight = false,
        themeResId = R.style.Theme_DandroidTv_Sonata,
        dialogThemeResId = R.style.Theme_DandroidTv_Dialog_Sonata,
        brandMarkResId = R.drawable.ic_dandroid_mark_sonata
    )
}

/**
 * Persists user palette selection (`AUTO`, `SUNBANK`, `APOLLO`, `SONATA`) and resolves the active
 * launcher palette, transitioning `AUTO` between Apollo Light (07:00–18:59) and Sonata Dark (19:00–06:59).
 */
class ThemeStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSelection(): ThemeSelection =
        ThemeSelection.fromKey(prefs.getString(KEY_THEME_SELECTION, ThemeSelection.AUTO.key))

    fun setSelection(selection: ThemeSelection) {
        prefs.edit().putString(KEY_THEME_SELECTION, selection.key).apply()
    }

    fun resolveActivePalette(hourOfDay: Int = currentHourOfDay()): ResolvedPalette =
        resolvePalette(getSelection(), hourOfDay)

    fun formatCurrentLabel(hourOfDay: Int = currentHourOfDay()): String {
        val selection = getSelection()
        return if (selection == ThemeSelection.AUTO) {
            val activeName = if (resolvePalette(ThemeSelection.AUTO, hourOfDay) == ResolvedPalette.APOLLO) {
                "Apollo"
            } else {
                "Sonata"
            }
            "Auto ($activeName)"
        } else {
            selection.shortLabel
        }
    }

    companion object {
        const val PREFS_NAME = "dandroid_theme_prefs"
        private const val KEY_THEME_SELECTION = "theme_selection"
        const val DAY_START_HOUR = 7
        const val NIGHT_START_HOUR = 19

        fun currentHourOfDay(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

        fun resolvePalette(
            selection: ThemeSelection,
            hourOfDay: Int = currentHourOfDay()
        ): ResolvedPalette = when (selection) {
            ThemeSelection.SUNBANK -> ResolvedPalette.SUNBANK
            ThemeSelection.APOLLO -> ResolvedPalette.APOLLO
            ThemeSelection.SONATA -> ResolvedPalette.SONATA
            ThemeSelection.AUTO -> {
                if (hourOfDay in DAY_START_HOUR until NIGHT_START_HOUR) {
                    ResolvedPalette.APOLLO
                } else {
                    ResolvedPalette.SONATA
                }
            }
        }

        @ColorInt
        fun resolveAttrColor(
            context: Context,
            @AttrRes attrRes: Int,
            @ColorRes fallbackColorRes: Int
        ): Int {
            val tv = TypedValue()
            if (context.theme.resolveAttribute(attrRes, tv, true)) {
                if (tv.resourceId != 0) {
                    return ContextCompat.getColor(context, tv.resourceId)
                }
                if (tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
                    return tv.data
                }
            }
            return ContextCompat.getColor(context, fallbackColorRes)
        }

        @StyleRes
        fun resolveDialogTheme(context: Context): Int =
            ThemeStore(context.applicationContext).resolveActivePalette().dialogThemeResId

        fun ensureThemedContext(context: Context): Context {
            val tv = TypedValue()
            return if (context.theme.resolveAttribute(R.attr.dandroidBgBase, tv, true)) {
                context
            } else {
                ContextThemeWrapper(context, ThemeStore(context.applicationContext).resolveActivePalette().themeResId)
            }
        }
    }
}
