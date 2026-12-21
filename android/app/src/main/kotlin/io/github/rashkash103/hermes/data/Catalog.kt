package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import kotlinx.serialization.json.JsonObject

/** One plugin in Hermes' curated catalog (plugin.hermes-android.catalog), pinned to a commit. */
data class CatalogPlugin(
  val name: String,
  val title: String,
  /** What Hermes installs: the repository, with "#folder" for a plugin in a folder of it. */
  val source: String,
  val sha: String,
  val description: String,
  val maintainer: String,
  /** official, verified or community. */
  val tier: String,
  val category: String,
  val version: String,
  val docsUrl: String,
  /** Keys it reads from Hermes' environment. */
  val requiresEnv: List<String>,
  val knownIssues: List<String>,
  /** Those of [requiresEnv] Hermes reads itself, which only Hermes' side can set. */
  val reservedEnv: List<String> = emptyList(),
  /** A 2:1 banner on a GitHub host, or "". */
  val image: String = "",
  /** Up to six pictures on GitHub hosts. */
  val screenshots: List<String> = emptyList(),
  /** Whether Hermes can fetch its README at the pinned commit (plugin.hermes-android.catalog_readme). */
  val readme: Boolean = false,
) {
  val displayName: String get() = title.ifBlank { name }
  val reviewed: Boolean get() = tier == "official" || tier == "verified"

  /** The keys the phone can set: those Hermes doesn't read itself. */
  val settableEnv: List<String> get() = requiresEnv - reservedEnv.toSet()

  /** Installing it, pinned to the catalog's commit; null when the entry can't be installed from here. */
  fun installRequest(): InstallRequest? = sha.takeIf { it.length == 40 }?.let { InstallRequest.addPlugin(source, it, name) }

  companion object {
    fun parse(o: JsonObject): CatalogPlugin? {
      val name = o.string("name")?.takeIf { it.isNotBlank() } ?: return null
      return CatalogPlugin(
        name = name,
        title = o.string("title").orEmpty(),
        source = o.string("source") ?: o.string("repo").orEmpty(),
        sha = o.string("sha").orEmpty(),
        description = o.string("description").orEmpty(),
        maintainer = o.string("maintainer").orEmpty(),
        tier = o.string("tier") ?: "community",
        category = o.string("category").orEmpty(),
        version = o.string("version").orEmpty(),
        docsUrl = o.string("docs_url").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
        requiresEnv = o.strings("requires_env"),
        reservedEnv = o.strings("reserved_env"),
        knownIssues = o.strings("known_issues"),
        image = o.string("image").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
        screenshots = o.strings("screenshots").filter { it.startsWith("https://") }.take(6),
        readme = (o["readme"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true",
      )
    }
  }
}

/** A catalog plugin's README at its pinned commit, cleaned by the plugin: [url] is its page. */
data class CatalogReadme(val markdown: String, val url: String, val truncated: Boolean) {
  companion object {
    fun parse(o: JsonObject) = CatalogReadme(
      markdown = o.string("markdown").orEmpty(),
      url = o.string("url").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
      truncated = (o["truncated"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true",
    )
  }
}

/** One page of a catalog search: its entries, how many matched, and matches per category. */
data class CatalogPage(val entries: List<CatalogPlugin>, val total: Int, val categories: Map<String, Int>) {
  companion object {
    fun parse(o: JsonObject) = CatalogPage(
      entries = o.objects("entries").mapNotNull(CatalogPlugin::parse),
      total = (o.long("total") ?: 0L).toInt(),
      categories = o.obj("categories")?.mapNotNull { (k, _) -> o.obj("categories")?.long(k)?.let { k to it.toInt() } }?.toMap().orEmpty(),
    )
  }
}

/** A key a plugin asks for (its manifest's requires_env or optional_env), as Hermes has it now. */
data class PluginKey(
  val name: String,
  val description: String,
  val url: String,
  val required: Boolean,
  val set: Boolean,
  /** Why the phone can't set it (Hermes reads it itself), or null. */
  val refused: String?,
) {
  companion object {
    fun parse(o: JsonObject): PluginKey? {
      val name = o.string("name")?.takeIf { it.isNotBlank() } ?: return null
      return PluginKey(
        name = name,
        description = o.string("description").orEmpty(),
        url = o.string("url").orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
        required = o["required"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" } ?: true,
        set = (o["set"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true",
        refused = o.string("refused"),
      )
    }
  }
}
