package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import java.time.Instant
import javax.inject.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/** One artifact the plugin keeps, without its content: what the Library lists. */
data class ArtifactSummary(
  val id: String,
  val ref: String,
  val title: String,
  val kind: ArtifactKind,
  val version: Int,
  val updatedAt: Instant?,
  /** The skill whose script keeps it up to date, if any. */
  val owner: String? = null,
)

/**
 * Every artifact Hermes has shown, newest first, from the hermes-android plugin's store
 * (plugin.hermes-android.artifacts). No model call: the plugin lists the files its tool wrote.
 */
class ArtifactLibrary @Inject constructor(private val gateway: Gateway) {
  suspend fun list(): List<ArtifactSummary> {
    val r = try {
      gateway.call(METHOD, buildJsonObject {}) as? JsonObject ?: JsonObject(emptyMap())
    } catch (e: RpcException) {
      when {
        e.code == METHOD_NOT_FOUND || e.reason == "unknown_method" -> throw ArtifactLibraryUnavailable(NEEDS_PLUGIN)
        e.reason == "method_not_allowed" -> throw ArtifactLibraryUnavailable(NEEDS_BRIDGE)
        else -> throw e
      }
    }
    r.string("error")?.let { throw ArtifactLibraryUnavailable(it) }
    return r.objects("artifacts").mapNotNull(::parse)
  }

  companion object {
    const val METHOD = "plugin.hermes-android.artifacts"
    private const val METHOD_NOT_FOUND = -32601
    const val NEEDS_PLUGIN = "Hermes needs the newer hermes-android plugin to list artifacts."
    const val NEEDS_BRIDGE = "The bridge needs an update to list artifacts."

    internal fun parse(o: JsonObject): ArtifactSummary? {
      val id = o.string("id")?.takeIf { it.isNotBlank() } ?: return null
      val kind = ArtifactKind.ofTool(o.string("kind")) ?: return null
      return ArtifactSummary(
        id = id,
        ref = o.string("ref") ?: PinRepository.refOf("tool:$id"),
        title = o.string("title")?.takeIf { it.isNotBlank() } ?: kind.label,
        kind = kind,
        version = o.long("version")?.toInt() ?: 1,
        updatedAt = o.double("updated_at")?.let { Instant.ofEpochMilli((it * 1000).toLong()) },
        owner = o.string("owner"),
      )
    }
  }
}

class ArtifactLibraryUnavailable(message: String) : Exception(message)
