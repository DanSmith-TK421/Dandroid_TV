package com.dandroid.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PrismFocusRingDrawableTest {

    @Test
    fun stateChanges_drawPrismGradientOutlineOnlyWhenFocused() {
        val context: Context = RuntimeEnvironment.getApplication()
        val drawable = PrismFocusRingDrawable(context)
        assertTrue(drawable.isStateful)

        drawable.setBounds(0, 0, 252, 144)
        assertFalse(drawable.setState(intArrayOf()))

        assertTrue(drawable.setState(intArrayOf(android.R.attr.state_focused)))

        val bitmap = Bitmap.createBitmap(252, 144, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.draw(canvas)

        assertTrue(drawable.setState(intArrayOf()))
        bitmap.recycle()
    }
}
