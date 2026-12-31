package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * The newest version of a show_artifact artifact, from the hermes-android plugin's store
 * (plugin.hermes-android.artifact), whichever thread or scheduled job revised it last. No model
 * call: the plugin reads the file the tool wrote.
 */
class LiveArtifacts(private val gateway: Gateway) {
  /** The last few files read, so a reply scrolled back into view shows its preview while it's read again. */
  private val previews = object : LinkedHashMap<String, PreviewFile>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreviewFile>) = size > PREVIEWS_KEPT
  }

  fun peekPreview(path: String): PreviewFile? = synchronized(previews) { previews[path] }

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
      .also { if (it !is PreviewFile.Failed) synchronized(previews) { previews[path] = it } }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    PreviewFile.Failed(e.message ?: "Couldn't reach Hermes")
  }

  /**
   * Has the plugin run a live dashboard's own script on Hermes' side (no model turn), with
   * [inputs] for its filters or null for its defaults. A copy still fresh comes back as it is
   * unless [force]. The app names no script: only the plugin knows it.
   */
  suspend fun refresh(id: String, inputs: Map<String, String>? = null, force: Boolean = false): Refreshed = try {
    val r = gateway.call(
      REFRESH_METHOD,
      buildJsonObject {
        put("id", id)
        if (inputs != null) put("inputs", buildJsonObject { inputs.forEach { (k, v) -> put(k, v) } })
        if (force) put("force", true)
      },
    ) as? JsonObject
    Refreshed(
      artifact = (r?.get("artifact") as? JsonObject)?.let(::parse),
      problem = when (val e = r?.string("error")) {
        null -> r?.string("problem")
        "not_found" -> "Hermes no longer keeps this dashboard"
        "not_live" -> "This dashboard no longer has a script to refresh it"
        else -> e
      },
      refreshing = (r?.get("refreshing") as? JsonPrimitive)?.booleanOrNull == true,
    )
  } catch (_: TimeoutCancellationException) {
    Refreshed(null, "Hermes took too long")
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    Refreshed(null, "Couldn't reach Hermes")
  }

  private suspend fun read(params: JsonObject): Artifact? = try {
    (gateway.call(METHOD, params) as? JsonObject)?.let(::parse)
  } catch (_: TimeoutCancellationException) {
    null // Not this coroutine's own cancellation: whoever polls goes on.
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  companion object {
    const val METHOD = "plugin.hermes-android.artifact"
    const val REFRESH_METHOD = "plugin.hermes-android.refresh_artifact"
    const val PREVIEW_METHOD = "plugin.hermes-android.preview_file"
    private const val PREVIEWS_KEPT = 8

    internal fun parse(r: JsonObject): Artifact? {
      if (r.string("error") != null) return null
      val kind = ArtifactKind.ofTool(r.string("kind")) ?: return null
      val content = r.string("content")?.takeIf { it.isNotBlank() } ?: return null
      return Artifact(kind, content, r.string("title"), r.long("version")?.toInt() ?: 1, r.string("id"), LiveSpec.parse(r), r.string("thread"))
    }
  }
}

/** One filter of a live dashboard: an input like a form's, and the value it starts with. */
data class LiveFilter(val field: Dashboard.Field, val default: String)

/** A dashboard with a script of its own: how many seconds a copy stays fresh, its filters, and when it last ran. */
data class LiveSpec(val every: Long, val filters: List<LiveFilter>, val refreshedAt: Double?) {
  /** A value for every filter, [values] over the defaults; "" where there's none. */
  fun complete(values: Map<String, String>): Map<String, String> = filters.associate { it.field.key to (values[it.field.key] ?: it.default) }

  fun isDefault(values: Map<String, String>) = complete(values) == complete(emptyMap())

  companion object {
    private val types = setOf("text", "date", "number", "select")

    /** The `refresh` of a plugin's artifact; null when it has none. */
    fun parse(r: JsonObject): LiveSpec? {
      val o = r["refresh"] as? JsonObject ?: return null
      val filters = (o["inputs"] as? JsonArray).orEmpty().mapNotNull { i ->
        val f = i as? JsonObject ?: return@mapNotNull null
        val key = f.string("key") ?: return@mapNotNull null
        val type = f.string("type")?.takeIf { it in types } ?: return@mapNotNull null
        val options = (f["options"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        LiveFilter(Dashboard.Field(key, f.string("label") ?: key, type, options, required = false, placeholder = null), f.string("default").orEmpty())
      }
      return LiveSpec((o.long("every") ?: 300L).coerceAtLeast(30L), filters, (r["refreshed_at"] as? JsonPrimitive)?.doubleOrNull)
    }
  }
}

/** What a refresh gave: the dashboard, why it's not newer, or that another run is still under way. */
data class Refreshed(val artifact: Artifact?, val problem: String? = null, val refreshing: Boolean = false)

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
