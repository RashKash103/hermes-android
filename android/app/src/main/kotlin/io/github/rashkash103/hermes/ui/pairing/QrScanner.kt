package io.github.rashkash103.hermes.ui.pairing

import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.awaitCancellation

/** Decodes a QR code from an 8-bit luminance plane. Returns null if none is found. */
object QrDecoder {
  private val hints = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true,
  )

  fun decode(luminance: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
    val source = PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false)
    val reader = MultiFormatReader().apply { setHints(hints) }
    return try {
      reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: NotFoundException) {
      null
    } catch (_: Exception) {
      null
    } finally {
      reader.reset()
    }
  }

  fun decode(image: ImageProxy): String? {
    val plane = image.planes[0]
    val buffer = plane.buffer
    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
    return decode(bytes, image.width, image.height, plane.rowStride)
  }
}

/** A camera viewfinder that reports each decoded QR code to [onCode]. Needs the CAMERA permission. */
@Composable
fun QrScanner(onCode: (String) -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val currentOnCode by rememberUpdatedState(onCode)
  var surfaceRequest by remember { mutableStateOf<SurfaceRequest?>(null) }

  LaunchedEffect(lifecycleOwner) {
    val executor = Executors.newSingleThreadExecutor()
    val preview = Preview.Builder().build().apply { setSurfaceProvider { surfaceRequest = it } }
    val analysis = ImageAnalysis.Builder()
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .build()
    analysis.setAnalyzer(executor) { image ->
      image.use { QrDecoder.decode(it) }?.let { text -> currentOnCode(text) }
    }
    val provider = ProcessCameraProvider.awaitInstance(context)
    try {
      provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
      awaitCancellation()
    } finally {
      provider.unbind(preview, analysis)
      executor.shutdown()
    }
  }

  Box(modifier) {
    surfaceRequest?.let { CameraXViewfinder(surfaceRequest = it) }
  }
}
