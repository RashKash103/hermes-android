package io.github.rashkash103.hermes.ui.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
  /** Renders [text] as a QR code into an 8-bit luminance plane, as the camera would deliver it. */
  private fun luminance(text: String, size: Int, rowStride: Int = size): ByteArray {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val bytes = ByteArray(rowStride * size) { 0x7F }
    for (y in 0 until size) for (x in 0 until size) {
      bytes[y * rowStride + x] = if (matrix[x, y]) 0 else 0xFF.toByte()
    }
    return bytes
  }

  private val link = "hermesbridge://pair?v=1&url=https%3A%2F%2Fhermes.example&code=ABCDE-FGHIJ"

  @Test
  fun decodesQrCode() {
    assertEquals(link, QrDecoder.decode(luminance(link, 400), 400, 400))
  }

  @Test
  fun honoursRowStride() {
    // Camera planes are often padded past the image width.
    assertEquals(link, QrDecoder.decode(luminance(link, 320, rowStride = 384), 320, 320, rowStride = 384))
  }

  @Test
  fun blankFrameHasNoCode() {
    assertNull(QrDecoder.decode(ByteArray(200 * 200) { 0x40 }, 200, 200))
  }
}
