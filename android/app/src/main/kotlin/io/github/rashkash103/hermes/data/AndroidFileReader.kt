package io.github.rashkash103.hermes.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads a picked or shared file. Photos are sent as JPEG at most [MAX_EDGE] px on the long side,
 * which is plenty for the model and spares mobile data; an animated GIF goes as it is.
 */
class AndroidFileReader(private val resolver: ContentResolver) : FileReader {
  override suspend fun read(uri: String): PickedFile = withContext(Dispatchers.IO) {
    val u = Uri.parse(uri)
    val name = displayName(u) ?: (u.lastPathSegment ?: "upload")
    // Some apps share with no type, or a vague one: go by the name's extension then.
    val mime = resolver.getType(u)?.takeUnless { it == "application/octet-stream" || it == "*/*" }
      ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
      ?: "application/octet-stream"
    if (mime.startsWith("image/") && mime != "image/gif") {
      val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, u)) { decoder, info, _ ->
        val edge = max(info.size.width, info.size.height)
        if (edge > MAX_EDGE) {
          val scale = MAX_EDGE.toFloat() / edge
          decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      }
      val out = ByteArrayOutputStream()
      bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
      bitmap.recycle()
      return@withContext PickedFile(name.substringBeforeLast('.') + ".jpg", "image/jpeg", out.toByteArray())
    }
    val bytes = resolver.openInputStream(u)?.use { input ->
      val buffer = ByteArrayOutputStream()
      val chunk = ByteArray(64 * 1024)
      while (true) {
        val n = input.read(chunk)
        if (n < 0) break
        buffer.write(chunk, 0, n)
        if (buffer.size() > Attachments.MAX_BYTES) throw FileTooLarge(Attachments.MAX_BYTES)
      }
      buffer.toByteArray()
    } ?: error("Couldn't open $name")
    PickedFile(name, mime, bytes)
  }

  private fun displayName(uri: Uri): String? =
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst()) c.getString(0) else null
    }

  private companion object {
    const val MAX_EDGE = 2048
    const val JPEG_QUALITY = 85
  }
}
