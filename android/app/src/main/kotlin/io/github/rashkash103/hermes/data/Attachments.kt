package io.github.rashkash103.hermes.data

/** A file on its way into the next message. */
data class Attachment(
  /** Local id, for the chip. */
  val id: String,
  val name: String,
  val image: Boolean,
  val state: State = State.Uploading,
  /** Where Hermes queued an image or clip, to take it back out (image.detach). */
  val path: String? = null,
  /** For other files: the `@file:` reference the message carries. */
  val ref: String? = null,
  /** Hermes' own line for it, e.g. "[User attached image: x.jpg]": the text when nothing is typed. */
  val note: String? = null,
  val error: String? = null,
  /** A picture's name on this phone ([ChatImages.keep]), for the message to show it. */
  val local: String? = null,
) {
  enum class State { Uploading, Ready, Failed }
}

/** A file read from the phone, ready to send. */
class PickedFile(val name: String, val mime: String, val bytes: ByteArray)

/** Reads what the person picked or shared (a content:// URI). */
fun interface FileReader {
  suspend fun read(uri: String): PickedFile
}

class FileTooLarge(val limit: Int) : Exception("Files can be at most ${limit / (1024 * 1024)} MB")

object Attachments {
  /** Base64 makes it a third larger, and the bridge passes frames up to 32 MiB. */
  const val MAX_BYTES = 20 * 1024 * 1024

  /** The gateway method a file goes by: images and clips are queued, other files staged. */
  fun methodFor(mime: String): String = when {
    mime.startsWith("image/") -> "image.attach_bytes"
    mime.startsWith("audio/") || mime.startsWith("video/") -> "media.attach_bytes"
    else -> "file.attach"
  }

  /** The message to send: what was typed, then file references; Hermes' notes when nothing was typed. */
  fun message(text: String, attachments: List<Attachment>): String {
    val ready = attachments.filter { it.state == Attachment.State.Ready }
    val refs = ready.mapNotNull { it.ref }
    val typed = text.trim()
    val lead = typed.ifEmpty { ready.filter { it.ref == null }.mapNotNull { it.note }.joinToString("\n") }
    return (listOf(lead).filter { it.isNotEmpty() } + refs).joinToString("\n\n")
  }
}
