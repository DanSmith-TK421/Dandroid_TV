package com.dandroid.tv.upload

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Renders offline QR code bitmaps for the on-demand LAN photo upload URL. */
object QrCodeRenderer {

    /**
     * Encodes [content] into a square black-on-white QR [Bitmap] of dimensions [sizePx] x [sizePx].
     */
    fun render(content: String, sizePx: Int = 512): Bitmap {
        require(sizePx > 0) { "QR sizePx must be > 0 (was $sizePx)" }
        require(content.isNotBlank()) { "QR content must not be blank" }

        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }

        return Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }
}
