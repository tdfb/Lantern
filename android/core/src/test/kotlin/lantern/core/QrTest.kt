package lantern.core

import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reads codes drawn by qrencode, which is what the gateway draws them with. */
class QrTest {
    private val pairing = """{"fingerprint":"${"ab".repeat(32)}","hosts":["192.168.18.16"],"port":8443,"token":"SxkQmvLhJHVl8K6phcBVKSF6UUICk4Hu8hZ0jQAYyHI","v":1}"""

    private fun draw(text: String, inverted: Boolean): Triple<ByteArray, Int, Int> {
        val png = Files.createTempFile("qr", ".png").toFile()
        try {
            val drawn = ProcessBuilder("qrencode", "-s", "4", "-m", "4", "-o", png.path, text).start().waitFor()
            check(drawn == 0)
            val image = ImageIO.read(png)
            // rows padded, as a camera's often are
            val stride = image.width + 16
            val grey = ByteArray(stride * image.height)
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val dark = image.getRGB(x, y) and 0xff < 128
                    grey[y * stride + x] = if (dark != inverted) 20 else 235.toByte()
                }
            }
            return Triple(grey, image.width, image.height)
        } finally {
            png.delete()
        }
    }

    private fun read(text: String, inverted: Boolean): String? {
        val (grey, width, height) = draw(text, inverted)
        return readQr(grey, width + 16, width, height)
    }

    @Test
    fun readsAPairingCode() {
        assertEquals(pairing, read(pairing, inverted = false))
    }

    @Test
    fun readsItLightOnDark() {
        assertEquals(pairing, read(pairing, inverted = true))
    }

    @Test
    fun findsNothingInABlankPicture() {
        assertNull(readQr(ByteArray(320 * 240) { 120 }, 320, 320, 240))
    }
}
