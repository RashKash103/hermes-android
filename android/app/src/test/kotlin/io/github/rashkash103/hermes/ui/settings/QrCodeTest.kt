package io.github.rashkash103.hermes.ui.settings

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test

class QrCodeTest {
  @Test
  fun theInviteQrReadsBackAsTheLink() {
    val link = "hermesbridge://pair?v=1&url=https%3A%2F%2Fhermes-bridge.example.com&code=K7PQR-M4XTZ&auth=oidc" +
      "&issuer=https%3A%2F%2Fauth.example.com%2Fapplication%2Fo%2Fhermes%2F&client_id=hermes-android&scopes=openid+profile&bearer=id_token"
    val m = qrMatrix(link)
    // Draw it as the screen does: 4 pixels a module, with a white quiet zone.
    val scale = 4
    val quiet = 4 * scale
    val size = m.width * scale + 2 * quiet
    val pixels = IntArray(size * size) { 0xFFFFFF }
    for (y in 0 until m.height) for (x in 0 until m.width) {
      if (m[x, y]) for (dy in 0 until scale) for (dx in 0 until scale) pixels[(quiet + y * scale + dy) * size + quiet + x * scale + dx] = 0
    }
    val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels))))
    assertEquals(link, read.text)
  }
}
