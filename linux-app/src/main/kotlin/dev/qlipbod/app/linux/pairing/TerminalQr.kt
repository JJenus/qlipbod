package dev.qlipbod.app.linux.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Renders a QR code for a terminal. Two QR rows share one character cell (upper half block, foreground =
 * top module, background = bottom module) so modules stay square. Colors are explicit black/white, never
 * the terminal theme, because a scanner needs dark modules on a light quiet zone. The code is generated
 * locally: no third-party endpoint ever receives a pairing capability (§14).
 */
internal object TerminalQr {
    private const val RESET = "\u001b[0m"
    private const val UPPER_HALF = '\u2580'

    fun render(text: String): String {
        val hints: Map<EncodeHintType, Any> = mapOf(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val lines = ArrayList<String>()
        var y = 0
        while (y < matrix.height) {
            val line = StringBuilder()
            for (x in 0 until matrix.width) {
                val top = matrix[x, y]
                val bottom = y + 1 < matrix.height && matrix[x, y + 1]
                line.append("\u001b[").append(if (top) 30 else 97).append(';').append(if (bottom) 40 else 107).append('m')
                line.append(UPPER_HALF)
            }
            line.append(RESET)
            lines.add(line.toString())
            y += 2
        }
        return lines.joinToString("\n")
    }
}
