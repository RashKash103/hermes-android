package io.github.rashkash103.hermes.ui.library

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import io.github.rashkash103.hermes.data.Picture
import java.io.File

/** Where a picture goes when it leaves the Library: Photos, or another app through a share. */
internal object PictureFiles {
  private fun extension(data: ByteArray): Pair<String, String> = when {
    data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() -> "jpg" to "image/jpeg"
    data.size > 12 && String(data, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp" to "image/webp"
    data.size > 3 && String(data, 0, 3, Charsets.US_ASCII) == "GIF" -> "gif" to "image/gif"
    else -> "png" to "image/png"
  }

  /** Into the phone's Photos, under Pictures/Hermes; no permission needed for the app's own. */
  fun saveToPhotos(context: Context, picture: Picture, data: ByteArray) {
    val (ext, mime) = extension(data)
    val values = ContentValues().apply {
      put(MediaStore.Images.Media.DISPLAY_NAME, "hermes-${picture.id}.$ext")
      put(MediaStore.Images.Media.MIME_TYPE, mime)
      put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Hermes")
      put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Photos refused it")
    try {
      resolver.openOutputStream(uri)?.use { it.write(data) } ?: error("Photos refused it")
      resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
      resolver.delete(uri, null, null)
      throw e
    }
  }

  /** A copy in the cache another app may read, for a share; older copies go. */
  fun shareable(context: Context, picture: Picture, data: ByteArray): Uri {
    val dir = File(context.cacheDir, "shared-pictures").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, "hermes-${picture.id}.${extension(data).first}")
    file.writeBytes(data)
    return FileProvider.getUriForFile(context, context.packageName + ".files", file)
  }
}
