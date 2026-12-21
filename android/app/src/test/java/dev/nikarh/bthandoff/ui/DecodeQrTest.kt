package dev.nikarh.bthandoff.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test

class DecodeQrTest {
    private val text = "bthandoff:join:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

    /** The code as a camera would see it: dark modules on light, or the other way round. */
    private fun image(inverted: Boolean): RGBLuminanceSource {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 300, 300)
        val pixels =
            IntArray(matrix.width * matrix.height) { i ->
                val dark = matrix.get(i % matrix.width, i / matrix.width) != inverted
                if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        return RGBLuminanceSource(matrix.width, matrix.height, pixels)
    }

    @Test
    fun readsADarkCodeOnLight() = assertEquals(text, decodeQr(QRCodeReader(), image(inverted = false)))

    @Test
    fun readsALightCodeOnDark() = assertEquals(text, decodeQr(QRCodeReader(), image(inverted = true)))
}
