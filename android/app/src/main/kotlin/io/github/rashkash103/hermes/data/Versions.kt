package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonObject

/** What's running, for Settings' About: this app, the bridge, and Hermes. Null is not known (yet). */
data class Versions(val app: String, val bridge: String? = null, val hermes: String? = null) {
  companion object {
    const val ABOUT_METHOD = "plugin.hermes-android.about"

    /** Hermes' version from the plugin's answer; null when it says "unknown" or nothing. */
    fun hermesOf(result: JsonObject?): String? = result?.string("hermes")?.takeIf { it.isNotBlank() && it != "unknown" }
  }
}
