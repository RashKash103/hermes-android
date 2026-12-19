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

  private suspend fun read(params: JsonObject): Artifact? = try {
    (gateway.call(METHOD, params) as? JsonObject)?.let(::parse)
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  companion object {
    const val METHOD = "plugin.hermes-android.artifact"

    internal fun parse(r: JsonObject): Artifact? {
      if (r.string("error") != null) return null
      val kind = ArtifactKind.ofTool(r.string("kind")) ?: return null
      val content = r.string("content")?.takeIf { it.isNotBlank() } ?: return null
      return Artifact(kind, content, r.string("title"), r.long("version")?.toInt() ?: 1, r.string("id"))
    }
  }
}
