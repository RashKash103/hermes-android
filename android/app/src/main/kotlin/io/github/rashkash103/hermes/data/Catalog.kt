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
  /** Keys it reads from Hermes' environment, set on Hermes' side. */
  val requiresEnv: List<String>,
  val knownIssues: List<String>,
) {
  val displayName: String get() = title.ifBlank { name }
  val reviewed: Boolean get() = tier == "official" || tier == "verified"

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
        knownIssues = o.strings("known_issues"),
      )
    }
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
