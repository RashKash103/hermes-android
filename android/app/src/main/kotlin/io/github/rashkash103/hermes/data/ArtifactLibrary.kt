package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import java.time.Instant
import javax.inject.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
  /** Put away: listed only under Archived. */
  val archived: Boolean = false,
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

  /** Puts [id] away, or back. */
  suspend fun setArchived(id: String, archived: Boolean) = change(ARCHIVE, buildJsonObject {
    put("id", id)
    put("archived", archived)
  })

  /** Removes [id] from Hermes, for every phone. */
  suspend fun delete(id: String) = change(DELETE, buildJsonObject { put("id", id) })

  private suspend fun change(method: String, params: JsonObject) {
    val r = try {
      gateway.call(method, params) as? JsonObject
    } catch (e: RpcException) {
      if (e.code == METHOD_NOT_FOUND || e.reason == "unknown_method" || e.reason == "method_not_allowed") {
        throw ArtifactLibraryUnavailable(NEEDS_UPDATE)
      }
      throw e
    }
    r?.string("error")?.let { throw ArtifactLibraryUnavailable(it) }
  }

  companion object {
    const val METHOD = "plugin.hermes-android.artifacts"
    const val ARCHIVE = "plugin.hermes-android.archive_artifact"
    const val DELETE = "plugin.hermes-android.delete_artifact"
    const val NEEDS_UPDATE = "The bridge needs an update to archive or delete from the library."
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
        archived = o.bool("archived") == true,
      )
    }
  }
}

class ArtifactLibraryUnavailable(message: String) : Exception(message)
