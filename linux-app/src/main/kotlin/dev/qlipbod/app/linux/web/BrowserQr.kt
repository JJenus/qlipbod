package dev.qlipbod.app.linux.web

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO

/** Generate invites locally: no third-party QR endpoint ever receives a pairing capability (§14). */
internal object BrowserQr {
    fun image(text: String): String {
        val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320)
        val image = BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            image.setRGB(x, y, if (matrix[x, y]) 0x172019 else 0xffffff)
        }
        val output = ByteArrayOutputStream()
        ImageIO.write(image, "png", output)
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(output.toByteArray())
    }
}
