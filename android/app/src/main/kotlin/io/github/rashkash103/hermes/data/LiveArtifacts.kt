package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The newest version of a show_artifact artifact, from the hermes-android plugin's store
 * (plugin.hermes-android.artifact), whichever thread or scheduled job revised it last. No model
 * call: the plugin reads the file the tool wrote.
 */
class LiveArtifacts(private val gateway: Gateway) {
  /** By the artifact's id; null when the plugin is missing, the artifact unknown, or offline. */
  suspend fun byId(id: String): Artifact? = read(buildJsonObject { put("id", id) })

  /** By the hash a pin keeps ([PinRepository.refOf] of "tool:<id>"). */
  suspend fun byRef(ref: String): Artifact? = read(buildJsonObject { put("ref", ref) })

  /**
   * The page or picture a reply's `::preview{file}` names (plugin.hermes-android.preview_file),
   * read from Hermes' working or scratch folder; the plugin refuses anything else.
   */
  suspend fun previewFile(path: String): PreviewFile = try {
    PreviewFile.parse(gateway.call(PREVIEW_METHOD, buildJsonObject { put("path", path) }) as? JsonObject)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    PreviewFile.Failed(e.message ?: "Couldn't reach Hermes")
  }

  private suspend fun read(params: JsonObject): Artifact? = try {
    (gateway.call(METHOD, params) as? JsonObject)?.let(::parse)
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  companion object {
    const val METHOD = "plugin.hermes-android.artifact"
    const val PREVIEW_METHOD = "plugin.hermes-android.preview_file"

    internal fun parse(r: JsonObject): Artifact? {
      if (r.string("error") != null) return null
      val kind = ArtifactKind.ofTool(r.string("kind")) ?: return null
      val content = r.string("content")?.takeIf { it.isNotBlank() } ?: return null
      return Artifact(kind, content, r.string("title"), r.long("version")?.toInt() ?: 1, r.string("id"))
    }
  }
}

/** What `preview_file` gave: an HTML page, a picture's bytes, or why not. */
sealed interface PreviewFile {
  data class Page(val name: String, val html: String) : PreviewFile
  data class Picture(val name: String, val bytes: ByteArray) : PreviewFile
  data class Failed(val message: String) : PreviewFile

  companion object {
    fun parse(r: JsonObject?): PreviewFile {
      r ?: return Failed("Hermes sent nothing")
      r.string("error")?.let { return Failed(it) }
      val name = r.string("name").orEmpty()
      return when (r.string("kind")) {
        "html" -> Page(name, r.string("text").orEmpty())
        "image" -> r.string("data_base64")
          ?.let { runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull() }
          ?.let { Picture(name, it) } ?: Failed("Hermes sent a picture the app couldn't read")
        else -> Failed("Hermes sent something the app doesn't show")
      }
    }
  }
}
