package lantern.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Looks for a QR code in a greyscale picture: one byte a pixel, rows
 * [rowStride] bytes apart, as a camera hands them over.
 */
fun readQr(grey: ByteArray, rowStride: Int, width: Int, height: Int): String? {
    val picture = PlanarYUVLuminanceSource(grey, rowStride, height, 0, 0, width, height, false)
    val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        // terminals differ in which colour they draw the squares
        DecodeHintType.ALSO_INVERTED to true,
    )
    return try {
        MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(picture)), hints).text
    } catch (_: NotFoundException) {
        null
    }
}
