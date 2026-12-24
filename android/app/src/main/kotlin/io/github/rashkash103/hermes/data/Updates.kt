package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull

/** A release version, x.y.z; a build that isn't a release ("main-…", "0.1.0-dev") has none. */
data class Release(val major: Int, val minor: Int, val patch: Int) : Comparable<Release> {
  override fun compareTo(other: Release): Int = compareValuesBy(this, other, Release::major, Release::minor, Release::patch)

  override fun toString() = "$major.$minor.$patch"

  companion object {
    private val PLAIN = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$")

    fun of(version: String?): Release? =
      version?.trim()?.let(PLAIN::matchEntire)?.destructured?.let { (a, b, c) -> Release(a.toInt(), b.toInt(), c.toInt()) }
  }
}

/** The bridge is older than this app: [missing] are what this app has that wait on it. */
data class BridgeBehind(val bridge: Release, val app: Release, val missing: List<String>)

/** What each release added that needs its bridge too, so the app can say what waits on an update. */
object BridgeFeatures {
  /** Oldest first. A release missing here added nothing that needs the bridge. */
  val ADDED: List<Pair<Release, List<String>>> = listOf(
    Release(0, 1, 18) to listOf("Calls with Hermes", "Hermes' API keys from the phone", "Renaming, pinning and unread threads"),
    Release(0, 1, 19) to listOf(
      "Voice settings", "Search in messages", "Usage insights", "Hermes' board", "Pictures in the Library",
      "Hermes' desktop", "Signing Hermes in to MCP servers", "Hermes on this phone",
    ),
    Release(0, 1, 20) to listOf("Location, alarms, calendar and photos for Hermes", "Routines that reach the phone"),
    Release(0, 1, 21) to listOf("Tasker"),
    Release(0, 1, 22) to listOf("Temporary threads", "Voice keys saved with voice settings", "\"Hermes is restarting\" notices"),
    Release(0, 1, 23) to listOf("Hearing a voice before saving it"),
    Release(0, 1, 24) to listOf("Pull request cards"),
  )

  /** Null unless both are releases and the bridge is behind; then what this app has that it lacks. */
  fun behind(bridge: String?, app: String?): BridgeBehind? {
    val b = Release.of(bridge) ?: return null
    val a = Release.of(app) ?: return null
    if (b >= a) return null
    return BridgeBehind(b, a, ADDED.filter { (r, _) -> r > b && r <= a }.flatMap { it.second })
  }
}

/** A newer app on GitHub: its APK for this build, and where its checksum is. */
data class AppRelease(val version: Release, val page: String, val notes: String, val apk: Asset, val sums: Asset) {
  data class Asset(val name: String, val url: String, val size: Long)

  companion object {
    /** The repository the app's releases come from. */
    const val LATEST = "https://api.github.com/repos/RashKash103/hermes-android/releases/latest"

    /** Only downloads from GitHub's own hosts, whatever the answer says. */
    private val ALLOWED = Regex("^https://(github\\.com|objects\\.githubusercontent\\.com|release-assets\\.githubusercontent\\.com)/")

    /**
     * The release in GitHub's answer, if it's newer than [current] and has an APK for [flavor] and
     * its SHA256SUMS. Null for anything else, a draft or a pre-release included.
     */
    fun parse(json: String, current: String, flavor: String): AppRelease? {
      val o = runCatching { GatewayJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
      fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
      fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull == "true"
      if (o.b("draft") || o.b("prerelease")) return null
      val version = Release.of(o.s("tag_name")) ?: return null
      val now = Release.of(current) ?: return null
      if (version <= now) return null
      val assets = runCatching { o["assets"]!!.jsonArray }.getOrNull().orEmpty().mapNotNull { a ->
        val ao = a as? JsonObject ?: return@mapNotNull null
        val url = ao.s("browser_download_url")?.takeIf(ALLOWED::containsMatchIn) ?: return@mapNotNull null
        Asset(ao.s("name") ?: return@mapNotNull null, url, (ao["size"] as? JsonPrimitive)?.longOrNull ?: 0)
      }
      val apk = assets.firstOrNull { it.name == "hermes-$version-$flavor.apk" } ?: return null
      val sums = assets.firstOrNull { it.name == "SHA256SUMS" } ?: return null
      val page = o.s("html_url")?.takeIf { it.startsWith("https://github.com/") } ?: return null
      return AppRelease(version, page, o.s("body").orEmpty(), apk, sums)
    }

    /** The SHA-256 SHA256SUMS gives [name], lowercase hex; null when it isn't listed. */
    fun checksum(sums: String, name: String): String? = sums.lineSequence().mapNotNull { line ->
      val parts = line.trim().split(Regex("\\s+"), limit = 2)
      if (parts.size == 2 && parts[1].removePrefix("*") == name && parts[0].matches(Regex("^[0-9a-fA-F]{64}$"))) parts[0].lowercase() else null
    }.firstOrNull()
  }
}
